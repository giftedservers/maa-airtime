package ke.co.maainvest.airtimesmsagent

import android.content.Context
import org.json.JSONObject
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection

object ApiClient {
    const val DEFAULT_ENDPOINT = "https://maainvest.co.ke/api/airtime_swap/sms_receipt.php"
    private const val TOKEN_KEY = "device_token"
    private const val ENDPOINT_KEY = "endpoint"
    private const val OFFICIAL_HOST = "maainvest.co.ke"
    private const val OFFICIAL_PATH = "/api/airtime_swap/sms_receipt.php"

    /** Ignore old non-MAA endpoints saved by earlier app versions. */
    fun endpoint(context: Context): String {
        val stored = SecureStore.get(context, ENDPOINT_KEY, DEFAULT_ENDPOINT)
        return if (isTrustedEndpoint(stored)) stored else DEFAULT_ENDPOINT
    }

    fun token(context: Context): String = SecureStore.get(context, TOKEN_KEY, "")

    internal fun isValidDeviceToken(value: String): Boolean =
        value.length in 40..512 && value.none { it.isWhitespace() || it.isISOControl() }

    /** HTTPS alone is not enough: an external host could harvest the device bearer token. */
    internal fun isTrustedEndpoint(value: String): Boolean = try {
        val uri = URI(value.trim())
        uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals(OFFICIAL_HOST, ignoreCase = true) &&
            (uri.port == -1 || uri.port == 443) &&
            uri.userInfo == null &&
            uri.rawPath == OFFICIAL_PATH &&
            uri.rawQuery == null &&
            uri.rawFragment == null
    } catch (_: Exception) {
        false
    }

    fun saveConfig(context: Context, endpoint: String, token: String) {
        val normalized = endpoint.trim()
        require(isTrustedEndpoint(normalized)) {
            "For security, MAA Airtime can connect only to the official MAA INVEST receipt endpoint."
        }
        val cleanToken = token.trim()
        require(isValidDeviceToken(cleanToken)) {
            "Enter the valid device token created in MAA INVEST admin."
        }
        SecureStore.put(context, ENDPOINT_KEY, normalized)
        SecureStore.put(context, TOKEN_KEY, cleanToken)
    }

    /**
     * Serialize sync attempts in this process. Acknowledged receipts are removed
     * from the CURRENT queue by ID, never by replacing it with an old snapshot.
     */
    @Synchronized
    fun flushPending(context: Context): Boolean {
        val endpoint = endpoint(context)
        val token = token(context)

        // Revalidate persisted settings immediately before opening a socket.
        if (!isTrustedEndpoint(endpoint)) {
            SecureStore.putPlain(context, "last_sync", "Sync blocked: the configured endpoint is not trusted.")
            return false
        }
        if (!isValidDeviceToken(token)) {
            SecureStore.putPlain(context, "last_sync", "Not configured: save the MAA INVEST device token in the app.")
            return false
        }

        val original = ReceiptQueue.snapshot(context)
        if (original.length() == 0) {
            SecureStore.putPlain(context, "last_sync", "No pending receipt reports.")
            return false
        }

        val acknowledgedCodes = linkedSetOf<String>()
        var accepted = 0
        var lastIssue = ""

        SecureStore.putPlain(context, "last_sync", "Connecting securely; sending ${original.length()} receipt report(s)…")

        for (i in 0 until original.length()) {
            val item = original.optJSONObject(i)
            if (item == null) {
                lastIssue = "A queued report could not be read."
                continue
            }

            val receiptCode = item.optString("receipt_code").trim()
            if (receiptCode.isBlank()) {
                lastIssue = "A queued report is missing its receipt reference."
                continue
            }

            try {
                val response = post(endpoint, token, item)
                if (response.optBoolean("ok", false) || response.optBoolean("duplicate", false)) {
                    acknowledgedCodes += receiptCode
                    accepted++
                } else {
                    lastIssue = "The server did not accept one or more receipt reports."
                }
            } catch (e: Exception) {
                lastIssue = when (e) {
                    is java.net.SocketTimeoutException -> "The server connection timed out."
                    is java.io.IOException -> "A network error occurred while sending receipts."
                    else -> "The server response could not be processed."
                }
            }
        }

        // New receipts and failed reports survive because this prunes the live queue.
        ReceiptQueue.acknowledge(context, acknowledgedCodes)

        val remaining = ReceiptQueue.count(context)
        if (remaining == 0) {
            SecureStore.putPlain(context, "last_sync", "MAA INVEST accepted ${accepted} receipt report(s).")
        } else {
            val detail = if (lastIssue.isBlank()) "Some reports remain queued." else lastIssue
            SecureStore.putPlain(
                context,
                "last_sync",
                "Accepted ${accepted} report(s); ${remaining} remain queued for retry. $detail"
            )
        }
        return remaining > 0
    }

    private fun post(endpoint: String, token: String, item: JSONObject): JSONObject {
        val connection = (URL(endpoint).openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 20000
            doOutput = true
            useCaches = false
            instanceFollowRedirects = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $token")
        }
        try {
            val payload = JSONObject()
                .put("receipt_code", item.getString("receipt_code"))
                .put("sender_label", item.optString("sender_label", ""))
                .put("sender_phone", item.opt("sender_phone") ?: JSONObject.NULL)
                .put("amount", item.getInt("amount"))
                .put("received_at", item.getString("received_at"))

            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                // Do not copy response bodies into the UI status store; they may contain PII.
                throw java.io.IOException("HTTP $status")
            }
            return JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }
}
