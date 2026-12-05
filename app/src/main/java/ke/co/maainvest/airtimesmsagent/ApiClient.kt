package ke.co.maainvest.airtimesmsagent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import javax.net.ssl.HttpsURLConnection
import java.net.URL
import java.net.URI

object ApiClient {
    const val DEFAULT_ENDPOINT = "https://maainvest.co.ke/api/airtime_swap/sms_receipt.php"
    private const val TOKEN_KEY = "device_token"
    private const val ENDPOINT_KEY = "endpoint"

    fun endpoint(context: Context): String = SecureStore.get(context, ENDPOINT_KEY, DEFAULT_ENDPOINT)
    fun token(context: Context): String = SecureStore.get(context, TOKEN_KEY, "")

    fun saveConfig(context: Context, endpoint: String, token: String) {
        val normalized = endpoint.trim()
        require(normalized.startsWith("https://", ignoreCase = true)) { "Endpoint must use HTTPS." }
        val parsed = URI(normalized)
        require(parsed.scheme.equals("https", true) && !parsed.host.isNullOrBlank() && parsed.userInfo == null) {
            "Enter a valid HTTPS endpoint."
        }
        require(token.trim().length >= 40) { "Paste the device token created in MAA INVEST admin." }
        SecureStore.put(context, ENDPOINT_KEY, normalized)
        SecureStore.put(context, TOKEN_KEY, token.trim())
    }

    /** Returns true when remaining reports should be retried by JobScheduler. */
    fun flushPending(context: Context): Boolean {
        val endpoint = endpoint(context)
        val token = token(context)
        if (token.length < 40 || !endpoint.startsWith("https://", true)) {
            SecureStore.putPlain(context, "last_sync", "Not configured: save the MAA endpoint and device token in the app")
            return false
        }

        val original = ReceiptQueue.snapshot(context)
        if (original.length() == 0) {
            SecureStore.putPlain(context, "last_sync", "No pending receipt reports")
            return false
        }

        val keep = JSONArray()
        var sent = 0
        var failed = 0
        var lastIssue = ""
        SecureStore.putPlain(context, "last_sync", "Connecting to MAA INVEST; sending ${original.length()} receipt report(s)…")
        for (i in 0 until original.length()) {
            val item = original.optJSONObject(i) ?: continue
            try {
                val response = post(endpoint, token, item)
                val ok = response.optBoolean("ok", false)
                val duplicate = response.optBoolean("duplicate", false)
                if (ok || duplicate) {
                    sent++
                    val matchStatus = response.optString("match_status", "reported")
                    SecureStore.putPlain(context, "last_sync", "MAA INVEST accepted ${item.optString("receipt_code")} ($matchStatus)")
                } else {
                    keep.put(item)
                    failed++
                    lastIssue = response.optString("error").ifBlank { "Server returned ok=false without an error message" }
                }
            } catch (e: Exception) {
                keep.put(item)
                failed++
                lastIssue = (e.message ?: e.javaClass.simpleName).take(140)
            }
        }
        ReceiptQueue.replace(context, keep)
        if (failed == 0) {
            SecureStore.putPlain(context, "last_sync", "MAA INVEST accepted $sent receipt report(s)")
        } else {
            SecureStore.putPlain(
                context,
                "last_sync",
                "Sent $sent; $failed still queued. Last server/network issue: ${lastIssue.ifBlank { "unknown error" }}"
            )
        }
        return failed > 0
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
            if (status !in 200..299) throw IllegalStateException("MAA API HTTP $status: ${body.take(180)}")
            return JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }
}
