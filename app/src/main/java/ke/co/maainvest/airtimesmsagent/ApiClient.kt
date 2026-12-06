package ke.co.maainvest.airtimesmsagent

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection

object ApiClient {
    const val DEFAULT_ENDPOINT = "https://maainvest.co.ke/api/airtime_swap/sms_receipt.php"
    internal const val UNVERIFIED_SERVER_LABEL = "UNVERIFIED_DEVICE_REPORT"
    private const val TOKEN_KEY = "device_token"
    private const val ENDPOINT_KEY = "endpoint"
    private const val OFFICIAL_HOST = "maainvest.co.ke"
    private const val OFFICIAL_PATH = "/api/airtime_swap/sms_receipt.php"
    private const val MAX_RESPONSE_BYTES = 8192

    private class ApiHttpException(val statusCode: Int) : IOException("HTTP $statusCode")

    /** Ignore old non-MAA endpoints saved by earlier app versions. */
    fun endpoint(context: Context): String {
        val stored = SecureStore.get(context, ENDPOINT_KEY, DEFAULT_ENDPOINT)
        return if (isTrustedEndpoint(stored)) stored else DEFAULT_ENDPOINT
    }

    fun token(context: Context): String = SecureStore.get(context, TOKEN_KEY, "")

    /** Matches the server's bin2hex(random_bytes(32)) token format exactly. */
    internal fun isValidDeviceToken(value: String): Boolean =
        Regex("^[a-f0-9]{64}$").matches(value)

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
            "Enter the 64-character device token created in MAA INVEST admin."
        }
        SecureStore.put(context, ENDPOINT_KEY, normalized)
        SecureStore.put(context, TOKEN_KEY, cleanToken)
    }

    /**
     * Serialize sync attempts in this process. Acknowledged receipts are removed
     * from the CURRENT queue by ID, never by replacing it with an old snapshot.
     *
     * The notification sender title is user/device-controlled, not a carrier
     * signature. Every API payload therefore carries a fixed UNVERIFIED label.
     * The server must make the payout decision from its order-matching rules:
     * clear, unique phone/amount/receiving-line matches are automatic; exceptions
     * such as mismatches or uncertain outcomes are routed to admin review.
     */
    @Synchronized
    fun flushPending(context: Context): Boolean {
        val endpoint = endpoint(context)
        val token = token(context)

        if (!isTrustedEndpoint(endpoint)) {
            SecureStore.putPlain(context, "last_sync", "Sync blocked: the configured endpoint is not trusted.")
            return false
        }
        if (!isValidDeviceToken(token)) {
            SecureStore.putPlain(context, "last_sync", "Not configured: save the valid 64-character MAA INVEST device token.")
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
        var retryableFailure = false
        var authorizationRejected = false

        SecureStore.putPlain(context, "last_sync", "Connecting securely; sending ${original.length()} unverified report(s)…")

        for (i in 0 until original.length()) {
            val item = original.optJSONObject(i)
            if (item == null) {
                lastIssue = "A queued report could not be read."
                continue
            }

            val receiptCode = item.optString("receipt_code").trim()
            if (receiptCode.isBlank()) {
                lastIssue = "A queued report is missing its local reference."
                continue
            }

            try {
                val response = post(endpoint, token, item)
                if (response.optBoolean("ok", false) || response.optBoolean("duplicate", false)) {
                    acknowledgedCodes += receiptCode
                    accepted++
                } else {
                    lastIssue = "MAA INVEST did not acknowledge one or more reports."
                    retryableFailure = true
                }
            } catch (e: ApiHttpException) {
                when {
                    e.statusCode == 401 || e.statusCode == 403 -> {
                        lastIssue = "MAA INVEST rejected the device token. Ask the administrator to revoke and issue a new device token."
                        authorizationRejected = true
                        break
                    }
                    e.statusCode == 408 || e.statusCode == 425 || e.statusCode == 429 || e.statusCode >= 500 -> {
                        lastIssue = "MAA INVEST is temporarily unavailable; reports remain encrypted for retry."
                        retryableFailure = true
                    }
                    else -> {
                        lastIssue = "MAA INVEST rejected a report (HTTP ${e.statusCode}). It remains queued for review."
                    }
                }
            } catch (e: Exception) {
                lastIssue = when (e) {
                    is java.net.SocketTimeoutException -> "The server connection timed out; reports remain queued."
                    is IOException -> "A network error occurred; reports remain queued."
                    else -> "The server response could not be processed; reports remain queued."
                }
                retryableFailure = true
            }
        }

        // New receipts and failed reports survive because this prunes the live queue.
        ReceiptQueue.acknowledge(context, acknowledgedCodes)

        val remaining = ReceiptQueue.count(context)
        if (remaining == 0) {
            SecureStore.putPlain(context, "last_sync", "MAA INVEST received $accepted unverified report(s) for its verification workflow.")
        } else {
            val detail = if (lastIssue.isBlank()) "Some reports remain queued." else lastIssue
            SecureStore.putPlain(
                context,
                "last_sync",
                "Accepted $accepted report(s); $remaining remain queued. $detail"
            )
        }

        // Do not hammer the API with invalid credentials or permanently rejected
        // payloads. Retry only transient network/provider failures automatically.
        return remaining > 0 && retryableFailure && !authorizationRejected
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
                // This phone cannot cryptographically authenticate an SMS sender.
                // Do not forward a contact name/"Safaricom" title as proof.
                .put("sender_label", UNVERIFIED_SERVER_LABEL)
                .put("sender_phone", item.opt("sender_phone") ?: JSONObject.NULL)
                .put("amount", item.getInt("amount"))
                .put("received_at", item.getString("received_at"))

            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val status = connection.responseCode
            if (status !in 200..299) {
                runCatching { connection.errorStream?.close() }
                throw ApiHttpException(status)
            }

            val body = readBounded(connection.inputStream, MAX_RESPONSE_BYTES)
            return JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): String {
        stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > maxBytes) {
                    throw IOException("Server response exceeded the allowed size.")
                }
                output.write(buffer, 0, count)
            }
            return output.toString(Charsets.UTF_8.name())
        }
    }
}
