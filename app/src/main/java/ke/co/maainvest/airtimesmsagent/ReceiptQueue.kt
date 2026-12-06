package ke.co.maainvest.airtimesmsagent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal fun shouldRetainReceipt(receiptCode: String, acknowledgedCodes: Set<String>): Boolean =
    receiptCode.isBlank() || receiptCode !in acknowledgedCodes

object ReceiptQueue {
    private const val QUEUE_KEY = "pending_receipt_reports"
    private val lock = Any()

    @Synchronized
    fun enqueue(context: Context, receipt: AirtimeReceipt): Boolean = synchronized(lock) {
        val queue = read(context)
        for (i in 0 until queue.length()) {
            if (queue.optJSONObject(i)?.optString("receipt_code") == receipt.receiptCode) return@synchronized false
        }
        val item = JSONObject()
            .put("receipt_code", receipt.receiptCode)
            .put("sender_label", receipt.senderLabel)
            .put("sender_phone", receipt.senderPhone ?: JSONObject.NULL)
            .put("amount", receipt.amount)
            .put("received_at", receipt.receivedAt)
            .put("confidence_note", receipt.confidenceNote)
        queue.put(item)
        SecureStore.put(context, QUEUE_KEY, queue.toString())
        SecureStore.putPlain(context, "last_local_event", "A Safaricom airtime receipt was detected and queued for secure reporting.")
        true
    }

    @Synchronized
    fun count(context: Context): Int = synchronized(lock) { read(context).length() }

    @Synchronized
    fun snapshot(context: Context): JSONArray = synchronized(lock) { read(context) }

    /**
     * Acknowledge stable receipt IDs against the latest persisted queue.
     * New receipts added during a sync are retained.
     */
    @Synchronized
    fun acknowledge(context: Context, acknowledgedCodes: Set<String>) = synchronized(lock) {
        if (acknowledgedCodes.isEmpty()) return@synchronized

        val current = read(context)
        val retained = JSONArray()
        for (i in 0 until current.length()) {
            val item = current.optJSONObject(i) ?: continue
            val code = item.optString("receipt_code")
            if (shouldRetainReceipt(code, acknowledgedCodes)) retained.put(item)
        }
        SecureStore.put(context, QUEUE_KEY, retained.toString())
    }

    private fun read(context: Context): JSONArray {
        val raw = SecureStore.get(context, QUEUE_KEY, "[]")
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }
}
