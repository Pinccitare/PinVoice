package com.pinvoice.app.wear

import android.content.Context
import android.os.PowerManager
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.pinvoice.app.data.AudioPurger
import com.pinvoice.app.data.EvolutionEntity
import com.pinvoice.app.data.PendingAudioEntity
import com.pinvoice.app.data.PinVoiceDatabase
import com.pinvoice.app.network.GeminiApiClient
import com.pinvoice.app.network.SupabaseSyncClient
import com.pinvoice.app.worker.GeminiUploadWorker
import com.pinvoice.shared.WearProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.File
import java.util.UUID

/**
 * Hub Central em 2º plano:
 * Acorda instantaneamente ao receber stream Bluetooth (ChannelClient) do Wear OS,
 * protege o arquivo contra purge durante onResume, segura WakeLock, envia ACK imediato
 * para o relógio liberar a cópia local e processa IMEDIATAMENTE
 * (GeminiApiClient(applicationContext) -> file.delete -> Supabase com JWT autenticado).
 * Só cai para WorkManager se estiver sem rede, sem API Key ou falhar.
 */
class WatchAudioReceiverService : WearableListenerService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        if (!channel.path.startsWith(WearProtocol.AUDIO_CHANNEL_PATH)) return

        val rawName = channel.path.substringAfterLast('/')
            .ifBlank { "${WearProtocol.AUDIO_FILE_PREFIX}${System.currentTimeMillis()}${WearProtocol.AUDIO_FILE_EXT}" }
        val watchFileName = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val targetFile = File(cacheDir, "${WearProtocol.AUDIO_FILE_PREFIX}watch_$watchFileName")
        val prefs = applicationContext.getSharedPreferences("pinvoice_prefs", Context.MODE_PRIVATE)

        fun setWatchStatus(msg: String) {
            prefs.edit()
                .putString("last_worker_status", msg)
                .putLong("last_worker_status_ts", System.currentTimeMillis())
                .apply()
        }

        AudioPurger.markInFlight(targetFile.absolutePath)

        serviceScope.launch {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            val wl = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PinVoice::WatchReceive")
            wl?.acquire(90_000L)
            try {
                setWatchStatus("Recebendo áudio do relógio...")
                val channelClient = Wearable.getChannelClient(applicationContext)
                val receivedOk = runCatching {
                    val inputStream = channelClient.getInputStream(channel).await()
                    inputStream.use { input ->
                        targetFile.outputStream().use { out ->
                            input.copyTo(out, bufferSize = 8192)
                            out.flush()
                        }
                    }
                    true
                }.getOrDefault(false)
                runCatching { channelClient.close(channel).await() }

                if (!receivedOk || !targetFile.exists() || targetFile.length() == 0L) {
                    targetFile.delete()
                    setWatchStatus("Erro ao receber áudio do relógio")
                    return@launch
                }

                // Envia confirmação imediata assim que o celular gravou o .m4a com segurança
                sendWatchMessage(channel.nodeId, WearProtocol.ACK_RECEIVED_MESSAGE_PATH, rawName)

                val apiKey = prefs.getString("gemini_api_key", "")?.trim().orEmpty()
                val preferredModel = prefs.getString("gemini_model", "gemini-3.5-flash-lite")
                    ?: "gemini-3.5-flash-lite"
                val db = PinVoiceDatabase.getInstance(applicationContext)

                // UUID determinístico por nome do arquivo do relógio para evitar duplicatas em retries
                val evolutionId = UUID.nameUUIDFromBytes(rawName.toByteArray(Charsets.UTF_8)).toString()

                if (apiKey.isNotEmpty()) {
                    setWatchStatus("Processando áudio do relógio...")
                    var lastErr = ""
                    val processedDirectly = runCatching {
                        val processed = GeminiApiClient(applicationContext).processAudio(
                            apiKey = apiKey,
                            audioFile = targetFile,
                            model = preferredModel,
                            lockedTemplateId = null,
                        )

                        // Descarta áudios sem substância clínica (evita evoluções vazias/fantasmas)
                        if (processed.renderedText.isBlank()) {
                            targetFile.delete()
                            sendWatchMessage(channel.nodeId, WearProtocol.PURGE_AUDIO_MESSAGE_PATH, rawName)
                            setWatchStatus("Áudio do relógio sem dados clínicos descartado")
                            return@runCatching true
                        }

                        val nowMs = System.currentTimeMillis()
                        db.dao().insertEvolution(
                            EvolutionEntity(
                                id = evolutionId,
                                templateId = processed.template.id,
                                templateName = processed.template.name,
                                selectionMode = processed.selectionMode,
                                patientLabel = processed.patientLabel,
                                renderedText = processed.renderedText,
                                copilotJson = "{}",
                                sourceDevice = "wear",
                                audioPurgedAtEpochMs = nowMs,
                                createdAtEpochMs = nowMs,
                            ),
                        )

                        // Destruição imediata do áudio no celular após HTTP 200
                        targetFile.delete()
                        sendWatchMessage(channel.nodeId, WearProtocol.PURGE_AUDIO_MESSAGE_PATH, rawName)

                        // Envio imediato para o Supabase (usa JWT autenticado se logado) -> PC/Web em tempo real!
                        val synced = runCatching {
                            SupabaseSyncClient(applicationContext).upsertEvolutionText(
                                id = evolutionId,
                                templateId = processed.template.id,
                                templateName = processed.template.name,
                                selectionMode = processed.selectionMode,
                                patientLabel = processed.patientLabel,
                                blocksContent = processed.blocksContent,
                                renderedText = processed.renderedText,
                                sourceDevice = "wear",
                                createdAtEpochMs = nowMs,
                                ttlHours = 24L,
                            )
                        }.getOrDefault(false)

                        setWatchStatus(
                            if (synced) "Evolução do relógio sincronizada!"
                            else "Evolução do relógio salva (toque Sync ↻)",
                        )
                        true
                    }.onFailure { err ->
                        lastErr = (err.message ?: err.javaClass.simpleName).take(100)
                    }.getOrDefault(false)

                    if (processedDirectly) return@launch
                    setWatchStatus("Relógio na fila: $lastErr")
                } else {
                    setWatchStatus("Relógio recebido — configure Gemini API Key")
                }

                // Fallback offline: guarda na fila Room + WorkManager para envio automático ao reconectar
                db.dao().insertPendingAudio(
                    PendingAudioEntity(
                        id = evolutionId,
                        filePath = targetFile.absolutePath,
                        watchFileName = rawName,
                        watchNodeId = channel.nodeId,
                        sourceDevice = "wear",
                        lockedTemplateId = null,
                        createdAtEpochMs = System.currentTimeMillis(),
                    ),
                )
                GeminiUploadWorker.enqueue(applicationContext, evolutionId)
            } finally {
                AudioPurger.clearInFlight(targetFile.absolutePath)
                if (wl?.isHeld == true) runCatching { wl.release() }
            }
        }
    }

    private suspend fun sendWatchMessage(nodeId: String, path: String, fileName: String) {
        runCatching {
            Wearable.getMessageClient(applicationContext)
                .sendMessage(nodeId, path, fileName.toByteArray(Charsets.UTF_8))
                .await()
        }
    }
}
