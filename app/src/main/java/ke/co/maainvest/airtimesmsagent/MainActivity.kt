package ke.co.maainvest.airtimesmsagent

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Build
import android.provider.Settings
import android.net.Uri
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var endpointInput: EditText
    private lateinit var tokenInput: EditText
    private lateinit var sampleInput: EditText
    private lateinit var statusText: TextView
    private lateinit var listenerText: TextView
    private lateinit var queueText: TextView
    private lateinit var lastNotificationText: TextView
    private lateinit var lastEventText: TextView
    private lateinit var lastSyncText: TextView
    private lateinit var parserText: TextView
    private lateinit var syncButton: Button
    private var syncInProgress = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecureStore.clearLegacySensitiveStatus(this)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        syncPendingReportsAutomatically()
    }

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(247, 249, 252))
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(22), dp(20), dp(28))
        }
        scroll.addView(root)

        root.addView(text("MAA INVEST", 13, Color.rgb(8, 127, 91), true))
        root.addView(text("Airtime SMS Agent", 27, Color.rgb(24, 36, 52), true).apply {
            setPadding(0, dp(4), 0, dp(4))
        })
        root.addView(text("Safaricom airtime receipt reporting", 14, Color.rgb(92, 105, 122), false))
        root.addView(spacer(16))

        val notice = card()
        notice.addView(text("Automatic matching and M-Pesa payouts", 16, Color.rgb(24, 36, 52), true))
        notice.addView(text(
            "This handset securely reports detected airtime receipt details to MAA INVEST, even when this screen is closed. Keep notification access enabled and do not Force stop the app. On phones with aggressive battery controls, allow unrestricted background battery use or Auto-start. Clear, unique matches are paid automatically through M-Pesa; only mismatches, duplicates, or uncertain results go to administrator review. The app never sends M-Pesa itself.",
            14, Color.rgb(70, 83, 100), false
        ))
        root.addView(notice)
        root.addView(spacer(14))

        val config = card()
        config.addView(sectionTitle("1. Server connection"))
        config.addView(label("Official MAA INVEST API endpoint (fixed)"))
        endpointInput = editField(ApiClient.endpoint(this), "https://maainvest.co.ke/api/airtime_swap/sms_receipt.php").apply {
            isFocusable = false
            isFocusableInTouchMode = false
            isClickable = false
        }
        config.addView(endpointInput)
        config.addView(label("Device token (created by Super Admin)"))
        tokenInput = editField(ApiClient.token(this), "Paste the one-time device token").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        config.addView(tokenInput)
        config.addView(button("Save secure connection") {
            try {
                ApiClient.saveConfig(this, endpointInput.text.toString(), tokenInput.text.toString())
                Toast.makeText(this, "Connection settings saved securely", Toast.LENGTH_LONG).show()
                refreshStatus()
                syncPendingReportsAutomatically()
            } catch (e: Exception) {
                Toast.makeText(this, e.message ?: "Check the endpoint and device token", Toast.LENGTH_LONG).show()
            }
        })
        root.addView(config)
        root.addView(spacer(14))

        val access = card()
        access.addView(sectionTitle("2. Allow SMS notification access"))
        access.addView(text(
            "Keep your normal messaging app selected as Android's default SMS app. MAA Airtime processes visible notifications from that app even when its screen is closed; it does not scan your inbox or request broad SMS-reading permissions. Keep SMS notifications and message previews enabled. Do not use Android Force stop. On phones with aggressive battery management, allow MAA Airtime unrestricted background battery use or Auto-start. On Android 13 and newer, a manually installed APK may need restricted settings allowed before notification access can be enabled.",
            14, Color.rgb(70, 83, 100), false
        ))
        listenerText = text("Checking notification access…", 14, Color.rgb(92, 105, 122), true)
        access.addView(listenerText)
        access.addView(button("Open Android notification access settings") {
            openNotificationAccessSettings()
        })
        access.addView(button("Fix “App was denied access” / restricted settings") {
            showNotificationAccessHelp()
        })
        root.addView(access)
        root.addView(spacer(14))

        val sync = card()
        sync.addView(sectionTitle("3. Reporting status"))
        statusText = text("", 14, Color.rgb(70, 83, 100), false)
        queueText = text("", 14, Color.rgb(8, 127, 91), true)
        lastNotificationText = text("", 13, Color.rgb(92, 105, 122), false)
        lastEventText = text("", 13, Color.rgb(92, 105, 122), false)
        lastSyncText = text("", 13, Color.rgb(92, 105, 122), false)
        sync.addView(statusText)
        sync.addView(queueText)
        sync.addView(lastNotificationText)
        sync.addView(lastEventText)
        sync.addView(lastSyncText)
        syncButton = button("Sync pending reports now") {
            syncPendingReportsNow()
        }
        sync.addView(syncButton)
        root.addView(sync)
        root.addView(spacer(14))

        val test = card()
        test.addView(sectionTitle("4. Test a Safaricom SMS format"))
        test.addView(text(
            "Paste a redacted Safaricom airtime-received SMS here to test recognition locally. This test never uploads the text. A Safaricom-looking title is only a local filter; all server reports are explicitly marked unverified.",
            14, Color.rgb(70, 83, 100), false
        ))
        sampleInput = editField("", "Paste sample SMS (remove real phone numbers if sharing)").apply {
            minLines = 3
            maxLines = 6
            gravity = android.view.Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        test.addView(sampleInput)
        parserText = text("", 13, Color.rgb(92, 105, 122), false)
        test.addView(parserText)
        test.addView(button("Test message locally") {
            val parsed = ReceiptParser.parse("Safaricom", sampleInput.text.toString(), System.currentTimeMillis(), "local-test")
            parserText.text = if (parsed == null) {
                "Not recognised. The message must explicitly confirm that airtime was received and include a whole-shilling amount."
            } else {
                "Recognised locally: KES ${parsed.amount}\nSender: ${parsed.senderPhone ?: "not found in message"}\nReceipt: ${parsed.receiptCode}\n${parsed.confidenceNote}\nNot sent to MAA INVEST."
            }
        })
        root.addView(test)
        root.addView(spacer(10))
        root.addView(text(
            "Privacy: only receipt code, amount, sender number (when present) and received time are sent over HTTPS. No message body, OTP, PIN or inbox data is transmitted.",
            12, Color.rgb(110, 120, 135), false
        ))

        setContentView(scroll)
    }

    /**
     * Retry reports left in the encrypted queue whenever the app is opened or
     * returned to the foreground. Detection already triggers an immediate sync;
     * this foreground retry recovers reports left behind by a previous network
     * outage or rejected/missing configuration without requiring a manual tap.
     */
    private fun syncPendingReportsAutomatically() {
        if (syncInProgress) return
        val queued = runCatching { ReceiptQueue.count(this) }.getOrDefault(0)
        val tokenValid = ApiClient.isValidDeviceToken(ApiClient.token(this))
        if (!shouldAutoSyncPendingReports(queued, tokenValid)) {
            if (queued > 0 && !tokenValid) {
                SecureStore.putPlain(
                    this,
                    "last_sync",
                    "Detected $queued report(s), but they cannot be sent yet. Save the active MAA INVEST device token, then reopen the app."
                )
                refreshStatus()
            }
            return
        }

        syncInProgress = true
        if (::syncButton.isInitialized) {
            syncButton.isEnabled = false
            syncButton.text = "Automatically sending $queued report(s)…"
        }
        Thread({
            var retry = false
            try {
                retry = ApiClient.flushPending(applicationContext)
            } catch (_: Exception) {
                SecureStore.putPlain(
                    applicationContext,
                    "last_sync",
                    "Automatic sync failed. Reports remain encrypted on this phone for retry."
                )
                retry = true
            }
            if (retry && ReceiptQueue.count(applicationContext) > 0) {
                ReceiptSyncJobService.schedule(applicationContext)
            }
            runOnUiThread {
                syncInProgress = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (::syncButton.isInitialized) {
                    syncButton.isEnabled = true
                    syncButton.text = "Sync pending reports now"
                }
                refreshStatus()
            }
        }, "maa-auto-foreground-sync").start()
    }

    /**
     * Run manual sync immediately on a worker thread. Previously this button only
     * queued JobScheduler work, which could look like a crash or do nothing on some
     * handset/ROM combinations. The queue is retained for retry when the server is
     * unavailable or rejects a report.
     */
    private fun syncPendingReportsNow() {
        if (syncInProgress) {
            Toast.makeText(this, "A sync is already running", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            if (!ApiClient.isValidDeviceToken(ApiClient.token(this))) {
                val message = "Not connected: save the MAA INVEST endpoint and device token first."
                statusText.text = message
                lastSyncText.text = "Last server update: $message"
                SecureStore.putPlain(this, "last_sync", message)
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                return
            }

            val queued = ReceiptQueue.count(this)
            if (queued <= 0) {
                val message = "Nothing to send yet: no airtime receipt has been detected and queued. Sync only sends reports already detected by the SMS listener. Send a new test Sambaza to this phone, then check the Last SMS notification and Last local event lines above."
                SecureStore.putPlain(this, "last_sync", message)
                lastSyncText.text = "Last server update: $message"
                statusText.text = "Connection settings saved; waiting for a detected airtime receipt."
                Toast.makeText(this, "No receipt is queued yet. Check the detection status above.", Toast.LENGTH_LONG).show()
                return
            }

            syncInProgress = true
            syncButton.isEnabled = false
            syncButton.text = "Syncing ${queued} report(s)…"
            statusText.text = "Server connection: syncing ${queued} pending report(s)…"

            Thread({
                try {
                    ApiClient.flushPending(applicationContext)
                } catch (e: Exception) {
                    runCatching {
                        val message = "Sync failed. Reports remain encrypted on this phone and can be retried."
                        SecureStore.putPlain(applicationContext, "last_sync", message)
                    }
                }

                runOnUiThread {
                    syncInProgress = false
                    if (isFinishing || isDestroyed) return@runOnUiThread

                    syncButton.isEnabled = true
                    syncButton.text = "Sync pending reports now"
                    refreshStatus()

                    val remaining = runCatching { ReceiptQueue.count(this) }.getOrDefault(0)
                    if (remaining > 0) {
                        // Retry in the background when connectivity returns.
                        ReceiptSyncJobService.schedule(applicationContext)
                    }
                    val result = SecureStore.getPlain(
                        this,
                        "last_sync",
                        "Sync finished"
                    )
                    Toast.makeText(this, result, Toast.LENGTH_LONG).show()
                }
            }, "maa-manual-receipt-sync").start()
        } catch (e: Exception) {
            syncInProgress = false
            if (::syncButton.isInitialized) {
                syncButton.isEnabled = true
                syncButton.text = "Sync pending reports now"
            }
            val message = "Unable to start sync. Please try again."
            runCatching { SecureStore.putPlain(this, "last_sync", message) }
            refreshStatus()
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshStatus() {
        if (!::statusText.isInitialized) return
        val enabled = isNotificationAccessEnabled()
        val serviceState = SecureStore.getPlain(this, "listener_state", "Listener has not connected since app install")
        listenerText.text = if (enabled) {
            "Notification access: ENABLED\n$serviceState"
        } else {
            "Notification access: NOT ENABLED\nIf Android says access was denied or the switch is greyed out, use the restricted-settings help below."
        }
        listenerText.setTextColor(if (enabled) Color.rgb(8, 127, 91) else Color.rgb(174, 91, 15))
        val configured = ApiClient.isValidDeviceToken(ApiClient.token(this))
        statusText.text = "Connection settings: ${if (configured) "saved (endpoint and token present)" else "not configured"}"
        queueText.text = "Reports waiting to send: ${runCatching { ReceiptQueue.count(this) }.getOrDefault(0)}"
        lastNotificationText.text = "Last SMS notification: " + SecureStore.getPlain(this, "last_sms_notification", "No SMS notification seen yet")
        lastEventText.text = SecureStore.getPlain(this, "last_local_event", "No airtime receipt detected yet")
        lastSyncText.text = "Last server update: " + SecureStore.getPlain(this, "last_sync", "No report sent yet")
    }

    private fun openNotificationAccessSettings() {
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (_: Exception) {
            Toast.makeText(this, "Open Settings → Apps → Special app access → Notification access", Toast.LENGTH_LONG).show()
        }
    }

    private fun openThisAppSettings() {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Open Android Settings → Apps → MAA Airtime SMS Agent", Toast.LENGTH_LONG).show()
        }
    }

    private fun showNotificationAccessHelp() {
        val message = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            "Android can block notification access for apps installed from downloaded APK files. To allow it:\n\n" +
                "1. Tap “Open app info” below.\n" +
                "2. On the app info screen, tap the three-dot menu (⋮).\n" +
                "3. Choose “Allow restricted settings” and confirm with your PIN or fingerprint.\n" +
                "4. Return to MAA Airtime and tap “Open notification access settings”.\n" +
                "5. Select MAA INVEST Airtime Receipt Listener and turn on access.\n\n" +
                "If “Allow restricted settings” is not shown, first open Notification access and tap the disabled MAA Airtime switch once to display Android’s warning. Then return to app info and check the three-dot menu again."
        } else {
            "Enable MAA INVEST Airtime Receipt Listener under Android Settings → Apps → Special app access → Notification access. Return to this app afterward; its status refreshes automatically."
        }

        AlertDialog.Builder(this)
            .setTitle("Enable airtime notification detection")
            .setMessage(message)
            .setPositiveButton("Open app info") { _, _ -> openThisAppSettings() }
            .setNeutralButton("Open notification access") { _, _ -> openNotificationAccessSettings() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun isNotificationAccessEnabled(): Boolean {
        val component = ComponentName(this, AirtimeNotificationListener::class.java)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                getSystemService(NotificationManager::class.java)
                    ?.isNotificationListenerAccessGranted(component) == true
            } else {
                val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
                isNotificationListenerListed(enabled, component.flattenToString())
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = rounded(Color.WHITE, dp(14), Color.rgb(230, 234, 240))
        elevation = dp(1).toFloat()
    }

    private fun sectionTitle(value: String) = text(value, 17, Color.rgb(24, 36, 52), true).apply {
        setPadding(0, 0, 0, dp(10))
    }

    private fun label(value: String) = text(value, 13, Color.rgb(70, 83, 100), true).apply {
        setPadding(0, dp(8), 0, dp(5))
    }

    private fun editField(value: String, hintText: String): EditText = EditText(this).apply {
        setText(value)
        hint = hintText
        textSize = 14f
        setSingleLine(false)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = rounded(Color.rgb(248, 250, 252), dp(10), Color.rgb(220, 226, 234))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) }
    }

    private fun button(value: String, action: () -> Unit): Button = Button(this).apply {
        text = value
        isAllCaps = false
        textSize = 14f
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) }
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean): TextView = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(0, dp(3), 0, dp(3))
    }

    private fun spacer(height: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(height))
    }

    private fun rounded(color: Int, radius: Int, stroke: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
        setStroke(dp(1), stroke)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
