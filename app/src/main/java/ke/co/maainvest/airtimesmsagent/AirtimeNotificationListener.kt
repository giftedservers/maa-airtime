package ke.co.maainvest.airtimesmsagent

import android.app.Notification
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.provider.Telephony
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Uses Android Notification Access instead of requesting READ_SMS/RECEIVE_SMS.
 * It sees new SMS notifications only; it does not scan the handset inbox.
 */
class AirtimeNotificationListener : NotificationListenerService() {
    private val syncRunning = AtomicBoolean(false)

    override fun onListenerConnected() {
        super.onListenerConnected()
        SecureStore.putPlain(applicationContext, "listener_state", "Connected — waiting for Safaricom airtime SMS notifications")
        if (ReceiptQueue.count(applicationContext) > 0) syncQueuedReceipts()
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
        val textCandidates = extractMessages(extras, notification.tickerText)
        val visibleChars = textCandidates.sumOf { it.second.length }
        SecureStore.putPlain(
            applicationContext,
            "last_sms_notification",
            if (visibleChars > 0) {
                "SMS notification seen from ${sbn.packageName}; visible text: ${visibleChars} characters"
            } else {
                "SMS notification seen from ${sbn.packageName}, but its message preview is hidden or unavailable"
            }
        )

        if (textCandidates.isEmpty()) {
            SecureStore.putPlain(
                applicationContext,
                "last_local_event",
                "SMS notification reached the handset, but Android did not expose its message preview. Enable message-content previews in the SMS app and lock-screen notification settings."
            )
            return
        }

        var recognised = false
        for ((title, body, timestamp) in textCandidates) {
            // Prefer the title that explicitly identifies Safaricom. Some SMS
            // apps expose the sender contact in MessagingStyle and the thread
            // title separately, so inspect both without uploading either body.
            val safaricomTitle = listOf(title, titleFallback)
                .firstOrNull { Regex("""(?i)\\bsafaricom\\b""").containsMatchIn(it) }
                .orEmpty()
            val parsed = ReceiptParser.parse(
                senderTitle = safaricomTitle,
                messageBody = body,
                timestampMillis = timestamp.takeIf { it > 0 } ?: sbn.postTime,
                sourceKey = sbn.key
            ) ?: continue

            recognised = true
            val added = ReceiptQueue.enqueue(applicationContext, parsed)
            if (added) {
                SecureStore.putPlain(
                    applicationContext,
                    "last_local_event",
                    "Airtime receipt detected: KES ${parsed.amount}, sender ${parsed.senderPhone ?: "not found"}, ${parsed.receiptCode}. Sending report to MAA INVEST."
                )
                syncQueuedReceipts()
            } else {
                SecureStore.putPlain(
                    applicationContext,
                    "last_local_event",
                    "Duplicate receipt ${parsed.receiptCode} ignored; it was already queued on this handset."
                )
            }
        }

        if (!recognised) {
            SecureStore.putPlain(
                applicationContext,
                "last_local_event",
                "SMS notification received from ${sbn.packageName}, but it did not match an incoming airtime receipt. Check that the Safaricom message preview is complete."
            )
        }
    }

    /**
     * Some SMS apps publish MessagingStyle.Message objects; others publish Bundle
     * entries. Support both formats, then fall back to the standard notification
     * text fields. The raw message is never written to preferences or uploaded.
     */
    private fun extractMessages(
        extras: Bundle,
        tickerText: CharSequence?
    ): List<Triple<String, String, Long>> {
        val result = mutableListOf<Triple<String, String, Long>>()
        val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (messages != null) {
            for (parcelable in messages) {
                when (parcelable) {
                    is Notification.MessagingStyle.Message -> {
                        val body = parcelable.text?.toString().orEmpty()
                        val sender = parcelable.sender?.toString().orEmpty()
                        if (body.isNotBlank()) {
                            result += Triple(sender, body, parcelable.timestamp)
                        }
                    }
                    is Bundle -> {
                        val body = parcelable.getCharSequence("text")?.toString().orEmpty()
                        if (body.isNotBlank()) {
                            val sender = parcelable.getCharSequence("sender")?.toString().orEmpty()
                            val timestamp = parcelable.getLong("time", 0L)
                            result += Triple(sender, body, timestamp)
                        }
                    }
                }
            }
        }

        if (result.isEmpty()) {
            val fallbacks = listOf(
                extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
                extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
                extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString(),
                tickerText?.toString()
            ).filterNotNull().filter { it.isNotBlank() }.distinct()
            for (body in fallbacks) result += Triple("", body, 0L)
        }
        return result
    }

    private fun isSmsApplication(packageName: String): Boolean {
        val pkg = packageName.lowercase()
        val defaultSmsPackage = runCatching {
            Telephony.Sms.getDefaultSmsPackage(this)?.lowercase()
        }.getOrNull()
        if (!defaultSmsPackage.isNullOrBlank() && pkg == defaultSmsPackage) return true

        return pkg in setOf(
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "com.android.messaging",
            "com.android.mms",
            "com.coloros.messaging",
            "com.miui.mms",
            "com.oneplus.mms",
            "com.transsion.messaging"
        ) || pkg.contains("messaging") || pkg.endsWith(".mms") || pkg.contains("sms")
    }

    /** Push immediately on a worker thread; JobScheduler remains the retry path. */
    private fun syncQueuedReceipts() {
        if (!syncRunning.compareAndSet(false, true)) return
        Thread({
            val retry = try {
                ApiClient.flushPending(applicationContext)
            } catch (e: Exception) {
                SecureStore.putPlain(
                    applicationContext,
                    "last_sync",
                    "Automatic sync failed: ${(e.message ?: e.javaClass.simpleName).take(150)}. Receipt remains queued."
                )
                true
            } finally {
                syncRunning.set(false)
            }
            if (retry && ReceiptQueue.count(applicationContext) > 0) {
                ReceiptSyncJobService.schedule(applicationContext)
            }
        }, "maa-auto-receipt-sync").start()
    }
}
