package ke.co.maainvest.airtimesmsagent

import android.app.Notification
import android.app.Person
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.provider.Telephony
import java.util.concurrent.atomic.AtomicBoolean

/** True only when the notification package is the handset's selected default SMS app. */
internal fun isDefaultSmsApplication(defaultSmsPackage: String?, candidatePackage: String): Boolean =
    !defaultSmsPackage.isNullOrBlank() &&
        defaultSmsPackage.equals(candidatePackage, ignoreCase = true)

/**
 * Uses Android Notification Access instead of requesting READ_SMS/RECEIVE_SMS.
 * It processes notifications from the selected default SMS app only; it does
 * not scan the handset inbox. The backend must independently validate receipts.
 */
class AirtimeNotificationListener : NotificationListenerService() {
    private val syncRunning = AtomicBoolean(false)
    private val networkCallbackRegistered = AtomicBoolean(false)
    @Volatile private var connectivityManager: ConnectivityManager? = null

    /**
     * Watch the system's default network while notification access is connected.
     * If a queued report was held during an outage, retry as soon as Android
     * reports that the restored connection has validated internet access.
     */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (hasValidatedInternet(network)) syncQueuedReceiptsIfPending()
        }

        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities
        ) {
            if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            ) {
                syncQueuedReceiptsIfPending()
            }
        }
    }
    // Use a single-backslash word boundary in this raw Kotlin regex.
    private val safaricomLabelPattern = Regex("""(?i)\bsafaricom\b""")
    private val airtimeReceiptCluePattern = Regex("""(?i)\b(?:sambaza|subscriber\s+(?:\+?254|0)?[17][0-9]{8}\s+transferred)\b""")

    override fun onListenerConnected() {
        super.onListenerConnected()
        registerNetworkCallback()
        SecureStore.putPlain(applicationContext, "listener_state", "Connected — monitoring Safaricom airtime SMS notifications in the background")
        syncQueuedReceiptsIfPending()
    }

    override fun onListenerDisconnected() {
        unregisterNetworkCallback()
        super.onListenerDisconnected()
        SecureStore.putPlain(applicationContext, "listener_state", "Disconnected — re-enable notification access if this continues")
    }

    override fun onDestroy() {
        unregisterNetworkCallback()
        super.onDestroy()
    }

    private fun registerNetworkCallback() {
        if (!networkCallbackRegistered.compareAndSet(false, true)) return
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (manager == null) {
            networkCallbackRegistered.set(false)
            return
        }
        connectivityManager = manager
        try {
            manager.registerDefaultNetworkCallback(networkCallback)
        } catch (_: Exception) {
            connectivityManager = null
            networkCallbackRegistered.set(false)
            SecureStore.putPlain(
                applicationContext,
                "last_sync",
                "Live network monitoring is unavailable; Android background retry remains enabled."
            )
        }
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered.getAndSet(false)) return
        val manager = connectivityManager
        connectivityManager = null
        runCatching { manager?.unregisterNetworkCallback(networkCallback) }
    }

    private fun hasValidatedInternet(network: Network): Boolean {
        val capabilities = runCatching {
            connectivityManager?.getNetworkCapabilities(network)
        }.getOrNull() ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun syncQueuedReceiptsIfPending() {
        val count = runCatching { ReceiptQueue.count(applicationContext) }.getOrDefault(0)
        if (count > 0) syncQueuedReceipts()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!isSmsApplication(sbn.packageName)) return
        val notification = sbn.notification ?: return
        val extras = notification.extras ?: Bundle.EMPTY
        val titleFallbacks = listOf(
            extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString(),
            extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString(),
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        ).filterNotNull().filter { it.isNotBlank() }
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
            val safaricomTitle = (listOf(title) + titleFallbacks)
                .firstOrNull { safaricomLabelPattern.containsMatchIn(it) }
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
                    "Airtime receipt detected: KES ${parsed.amount}; queued for secure reporting to MAA INVEST."
                )
                syncQueuedReceipts()
            } else {
                SecureStore.putPlain(
                    applicationContext,
                    "last_local_event",
                    "A duplicate receipt was ignored because it was already queued on this handset."
                )
            }
        }

        if (!recognised) {
            val looksLikeAirtime = textCandidates.any { (_, body, _) ->
                airtimeReceiptCluePattern.containsMatchIn(body)
            }
            val safaricomLabelVisible = textCandidates.any { (title, _, _) ->
                (listOf(title) + titleFallbacks).any { safaricomLabelPattern.containsMatchIn(it) }
            }
            val diagnostic = when {
                looksLikeAirtime && !safaricomLabelVisible ->
                    "Airtime-like SMS preview received, but Android did not expose Safaricom as the notification sender. Check the SMS app's sender/title preview. The message was not queued."
                looksLikeAirtime ->
                    "A Safaricom-looking SMS notification was received, but its text did not match a supported incoming airtime receipt. Check the full notification preview."
                else ->
                    "SMS notification received from ${sbn.packageName}, but it was not recognised as an incoming airtime receipt."
            }
            SecureStore.putPlain(applicationContext, "last_local_event", diagnostic)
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
                            val senderValue = parcelable.get("sender")
                            val sender = when (senderValue) {
                                is CharSequence -> senderValue.toString()
                                is Person -> senderValue.name?.toString().orEmpty()
                                else -> ""
                            }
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
        val defaultSmsPackage = runCatching {
            Telephony.Sms.getDefaultSmsPackage(this)
        }.getOrNull()
        return isDefaultSmsApplication(defaultSmsPackage, packageName)
    }

    /** Push immediately on a worker thread; validated network callbacks and JobScheduler retry queued reports. */
    private fun syncQueuedReceipts() {
        if (!syncRunning.compareAndSet(false, true)) return
        Thread({
            val retry = try {
                ApiClient.flushPending(applicationContext)
            } catch (e: Exception) {
                SecureStore.putPlain(
                    applicationContext,
                    "last_sync",
                    "Automatic sync failed. The receipt remains encrypted on this phone for retry."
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
