package com.pinvoice.wear

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File

/**
 * Fallback offline do relógio: se o médico gravar sem sinal no setor,
 * assim que o relógio reconectar (Wi-Fi ou internet do celular), envia direto
 * para Gemini -> Supabase e apaga o .m4a local.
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

        // Descarta áudios órfãos com mais de 24h para nunca ressurgirem como "pacientes fantasmas"
        val ageMs = System.currentTimeMillis() - file.lastModified()
        if (ageMs > MAX_QUEUE_AGE_MS) {
            file.delete()
            return Result.success()
        }

        return try {
            DirectCloudClient().processAndPublish(file)
            Result.success()
        } catch (_: Exception) {
            if (runAttemptCount >= MAX_RETRY_ATTEMPTS) {
                file.delete()
                Result.failure()
            } else {
                Result.retry()
            }
        }
    }

    companion object {
        const val KEY_FILE_PATH = "file_path"
        private const val MAX_RETRY_ATTEMPTS = 3
        private const val MAX_QUEUE_AGE_MS = 24L * 60L * 60L * 1000L

        fun enqueue(context: Context, file: File) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<WearUploadWorker>()
                .setConstraints(constraints)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setInputData(workDataOf(KEY_FILE_PATH to file.absolutePath))
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                "wear_upload_${file.name}",
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }
}
