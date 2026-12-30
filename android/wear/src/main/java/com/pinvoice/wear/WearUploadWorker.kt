package com.pinvoice.wear

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Fila offline do relógio (Bluetooth relay):
 * Se o celular não estiver conectado no momento da gravação, reenvia
 * automaticamente quando reconectar. Descarta arquivos órfãos com mais de 24h.
 */
class WearUploadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val filePath = inputData.getString(KEY_FILE_PATH) ?: return Result.failure()
        val file = File(filePath)
        if (!file.exists() || file.length() < WearAudioRecorder.MIN_AUDIO_BYTES) {
            file.delete()
            return Result.success()
        }

        val ageMs = System.currentTimeMillis() - file.lastModified()
        if (ageMs > MAX_QUEUE_AGE_MS) {
            file.delete()
            return Result.success()
        }

        return try {
            when (WatchPhoneRelayClient(applicationContext).sendAudioToPhone(file)) {
                RelayOutcome.SENT_TO_PHONE, RelayOutcome.DISCARDED_EMPTY -> Result.success()
                RelayOutcome.NO_PHONE_CONNECTED -> {
                    if (runAttemptCount >= MAX_RETRY_ATTEMPTS) Result.failure() else Result.retry()
                }
            }
        } catch (_: Exception) {
            if (runAttemptCount >= MAX_RETRY_ATTEMPTS) {
                Result.failure()
            } else {
                Result.retry()
            }
        }
    }

    companion object {
        const val KEY_FILE_PATH = "file_path"
        private const val MAX_RETRY_ATTEMPTS = 24
        private const val MAX_QUEUE_AGE_MS = 24L * 60L * 60L * 1000L

        fun enqueue(context: Context, file: File) {
            val request = OneTimeWorkRequestBuilder<WearUploadWorker>()
                .setInitialDelay(15, TimeUnit.SECONDS)
                .setInputData(workDataOf(KEY_FILE_PATH to file.absolutePath))
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                "wear_relay_${file.name}",
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }
}
