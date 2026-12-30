package com.pinvoice.wear

import android.content.Context
import com.google.android.gms.wearable.Wearable
import com.pinvoice.shared.WearProtocol
import kotlinx.coroutines.tasks.await
import java.io.File

enum class RelayOutcome {
    SENT_TO_PHONE,
    NO_PHONE_CONNECTED,
    DISCARDED_EMPTY,
}

/**
 * Cliente leve de relay Bluetooth (Wearable Data Layer):
 * Envia o .m4a diretamente ao app PinVoice no celular pareado, sem exigir
 * login, senha, token ou chaves de API no relógio.
 */
class WatchPhoneRelayClient(private val context: Context) {

    suspend fun sendAudioToPhone(audioFile: File): RelayOutcome {
        purgeExpiredCacheFiles()

        if (!audioFile.exists() || audioFile.length() < WearAudioRecorder.MIN_AUDIO_BYTES) {
            audioFile.delete()
            return RelayOutcome.DISCARDED_EMPTY
        }

        val nodes = Wearable.getNodeClient(context).connectedNodes.await()
        val targetNode = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
            ?: return RelayOutcome.NO_PHONE_CONNECTED

        val channelClient = Wearable.getChannelClient(context)
        val channelPath = "${WearProtocol.AUDIO_CHANNEL_PATH}/${audioFile.name}"
        val channel = channelClient.openChannel(targetNode.id, channelPath).await()

        try {
            val out = channelClient.getOutputStream(channel).await()
            out.use { output ->
                audioFile.inputStream().use { input ->
                    input.copyTo(output, bufferSize = 8192)
                }
                output.flush()
            }
        } finally {
            runCatching { channelClient.close(channel).await() }
        }

        // O arquivo local é apagado de forma redundante quando o celular confirma via
        // /pinvoice/ack_received ou /pinvoice/purge_audio (WatchPurgeReceiverService).
        return RelayOutcome.SENT_TO_PHONE
    }

    private fun purgeExpiredCacheFiles() {
        val cutoffMs = System.currentTimeMillis() - MAX_CACHE_AGE_MS
        context.cacheDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith(WearProtocol.AUDIO_FILE_PREFIX) && it.lastModified() < cutoffMs }
            ?.forEach { it.delete() }
    }

    companion object {
        private const val MAX_CACHE_AGE_MS = 24L * 60L * 60L * 1000L
    }
}
