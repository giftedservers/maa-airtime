package ke.co.maainvest.airtimesmsagent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object ReceiptQueue {
    private const val QUEUE_KEY = "pending_receipt_reports"
    private const val LOCK = "maa-receipt-queue-lock"

    @Synchronized
    fun enqueue(context: Context, receipt: AirtimeReceipt): Boolean {
        synchronized(LOCK) {
            val queue = read(context)
            for (i in 0 until queue.length()) {
                if (queue.optJSONObject(i)?.optString("receipt_code") == receipt.receiptCode) return false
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
            SecureStore.putPlain(context, "last_local_event", "Detected airtime receipt ${receipt.receiptCode}; queued for secure reporting")
            return true
        }
    }

    @Synchronized
    fun count(context: Context): Int = synchronized(LOCK) { read(context).length() }

    @Synchronized
    fun snapshot(context: Context): JSONArray = synchronized(LOCK) { read(context) }

    @Synchronized
    fun replace(context: Context, queue: JSONArray) {
        synchronized(LOCK) { SecureStore.put(context, QUEUE_KEY, queue.toString()) }
    }

    private fun read(context: Context): JSONArray {
        val raw = SecureStore.get(context, QUEUE_KEY, "[]")
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }
}
