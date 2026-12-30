package com.pinvoice.wear

import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import com.pinvoice.shared.WearProtocol
import java.io.File

/**
 * Escuta confirmações vindas do celular (/pinvoice/ack_received e /pinvoice/purge_audio)
 * e apaga imediatamente o arquivo .m4a correspondente no cache do relógio.
 */
class WatchPurgeReceiverService : WearableListenerService() {

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != WearProtocol.ACK_RECEIVED_MESSAGE_PATH &&
            event.path != WearProtocol.PURGE_AUDIO_MESSAGE_PATH
        ) {
            return
        }

        val rawName = event.data.toString(Charsets.UTF_8).trim()
        val safeName = rawName.substringAfterLast('/').substringAfterLast('\\')
        if (safeName.isBlank() || !safeName.startsWith(WearProtocol.AUDIO_FILE_PREFIX)) return

        val target = File(cacheDir, safeName)
        if (target.exists() && target.canonicalPath.startsWith(cacheDir.canonicalPath)) {
            target.delete()
        }
    }
}
