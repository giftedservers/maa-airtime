package ke.co.maainvest.airtimesmsagent

import android.app.Notification
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Uses Android Notification Access instead of requesting READ_SMS/RECEIVE_SMS.
 * It sees newly posted SMS notifications only; it does not scan the handset inbox.
 */
class AirtimeNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        SecureStore.putPlain(applicationContext, "listener_state", "Connected — waiting for Safaricom airtime SMS notifications")
        if (ReceiptQueue.count(applicationContext) > 0) ReceiptSyncJobService.schedule(applicationContext)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        SecureStore.putPlain(applicationContext, "listener_state", "Disconnected — re-enable notification access if this continues")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!isSmsApplication(sbn.packageName)) return
        val notification = sbn.notification ?: return
        val extras = notification.extras ?: Bundle.EMPTY
        val titleFallback = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val textCandidates = extractMessages(extras)
        if (textCandidates.isEmpty()) return

        for ((title, body, timestamp) in textCandidates) {
            val parsed = ReceiptParser.parse(
                senderTitle = title.ifBlank { titleFallback },
                messageBody = body,
                timestampMillis = timestamp.takeIf { it > 0 } ?: sbn.postTime,
                sourceKey = sbn.key
            ) ?: continue

            val added = ReceiptQueue.enqueue(applicationContext, parsed)
            if (added) {
                SecureStore.putPlain(applicationContext, "last_local_event", "Airtime receipt detected: KES ${parsed.amount}, ${parsed.receiptCode}. Reporting to MAA INVEST.")
                ReceiptSyncJobService.schedule(applicationContext)
            }
        }
    }

    private fun isSmsApplication(packageName: String): Boolean {
        val pkg = packageName.lowercase()
        return pkg in setOf(
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "com.android.messaging",
            "com.android.mms",
            "com.coloros.messaging",
            "com.miui.mms",
            "com.oneplus.mms"
        ) || pkg.contains("messaging") || pkg.endsWith(".mms")
    }

    private fun extractMessages(extras: Bundle): List<Triple<String, String, Long>> {
        val result = mutableListOf<Triple<String, String, Long>>()
        val bundles = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (bundles != null) {
            for (parcelable in bundles) {
                val message = parcelable as? Bundle ?: continue
                val body = message.getCharSequence("text")?.toString().orEmpty()
                if (body.isBlank()) continue
                val sender = message.getCharSequence("sender")?.toString().orEmpty()
                val timestamp = message.getLong("time", 0L)
                result += Triple(sender, body, timestamp)
            }
        }

        if (result.isEmpty()) {
            val body = sequenceOf(
                extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
                extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ).filterNotNull().firstOrNull { it.isNotBlank() }.orEmpty()
            if (body.isNotBlank()) result += Triple("", body, 0L)
        }
        return result
    }
}
