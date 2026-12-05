package ke.co.maainvest.airtimesmsagent

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Parsed fields only. The original SMS text is deliberately never persisted or uploaded. */
data class AirtimeReceipt(
    val receiptCode: String,
    val senderPhone: String?,
    val amount: Int,
    val receivedAt: String,
    val confidenceNote: String,
    val senderLabel: String
)

object ReceiptParser {
    private val amountPatterns = listOf(
        Regex("""(?i)\b(?:KShs?|KES)\.?\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)"""),
        Regex("""(?i)\b([0-9][0-9,]*(?:\.[0-9]{1,2})?)\s*(?:KShs?|KES)\.?\b""")
    )
    private val phoneFromPattern = Regex(
        """(?i)\b(?:from|sent\s+by|sender)\s*[:\-]?\s*((?:\+?254|0)[17][0-9]{8})\b"""
    )
    private val phoneLeadingPattern = Regex(
        """(?i)^\s*((?:\+?254|0)[17][0-9]{8})\s+(?:has\s+)?(?:sent|transferred)\b"""
    )
    // Safaricom Sambaza receipt format: "The subscriber 702055144 transferred ..."
    // The subscriber is normally shown without the leading 0 or +254 country code.
    private val subscriberTransferredPattern = Regex(
        """(?i)\bsubscriber\s+((?:\+?254|0)?[17][0-9]{8})\s+transferred\b"""
    )
    private val labeledReceiptPattern = Regex(
        """(?i)\b(?:receipt|reference|transaction(?:\s*(?:id|code|ref))?|ref(?:erence)?)\s*(?:number|no\.?|code|id)?\s*[:#\-]?\s*([A-Z0-9]{5,20})\b"""
    )
    private val genericReceiptPattern = Regex("""(?i)\b(?=[A-Z0-9]{8,16}\b)(?=[A-Z0-9]*[A-Z])(?=[A-Z0-9]*[0-9])[A-Z0-9]+\b""")
    private val phonePattern = Regex("""(?:\+?254|0)[17][0-9]{8}""")
    private val safaricomLabelPattern = Regex("""(?i)\bsafaricom\b""")
    private val positivePatterns = listOf(
        Regex("""(?i)\byou\s+have\s+(?:successfully\s+)?received\b"""),
        Regex("""(?i)\breceived\s+(?:the\s+)?airtime\b"""),
        Regex("""(?i)\bairtime\s+(?:has\s+been\s+)?received\b"""),
        Regex("""(?i)\bhas\s+sent\s+you\b"""),
        Regex("""(?i)\bhave\s+been\s+sent\s+to\s+you\b"""),
        Regex("""(?i)\bsent\s+you\b"""),
        Regex("""(?i)\bcredited\s+with\b"""),
        Regex("""(?i)\bsubscriber\s+(?:\+?254|0)?[17][0-9]{8}\s+transferred\b""")
    )
    private val negativePatterns = listOf(
        Regex("""(?i)\byou\s+have\s+sent\b"""),
        Regex("""(?i)\byou\s+sent\b"""),
        Regex("""(?i)\brequest(?:ed)?\s+to\s+send\b"""),
        Regex("""(?i)\btransfer\s+(?:failed|unsuccessful|pending)\b"""),
        Regex("""(?i)\b(?:failed|unsuccessful)\b""")
    )

    fun parse(
        senderTitle: String,
        messageBody: String,
        timestampMillis: Long,
        sourceKey: String = ""
    ): AirtimeReceipt? {
        val senderLabel = senderTitle.trim().replace(Regex("""\s+"""), " ").take(80)
        // Automatic payouts only trust a receipt whose SMS notification identifies
        // the sender as Safaricom. Other airtime-looking messages are not uploaded.
        if (!safaricomLabelPattern.containsMatchIn(senderLabel)) return null

        val text = "$senderLabel\n$messageBody".trim()
        if (text.isBlank()) return null
        if (!Regex("""(?i)\b(?:airtime|sambaza)\b""").containsMatchIn(text)) return null
        if (negativePatterns.any { it.containsMatchIn(text) }) return null
        if (positivePatterns.none { it.containsMatchIn(text) }) return null

        val amountToken = amountPatterns.firstNotNullOfOrNull { it.find(text)?.groupValues?.getOrNull(1) }
            ?: return null
        val amountValue = amountToken.replace(",", "").toBigDecimalOrNull() ?: return null
        if (amountValue <= java.math.BigDecimal.ZERO || amountValue.stripTrailingZeros().scale() > 0) return null
        if (amountValue > java.math.BigDecimal("1000000")) return null
        val amount = amountValue.toInt()

        val senderPhone = (phoneFromPattern.find(text)?.groupValues?.getOrNull(1)
            ?: phoneLeadingPattern.find(messageBody)?.groupValues?.getOrNull(1)
            ?: subscriberTransferredPattern.find(messageBody)?.groupValues?.getOrNull(1))?.let(::normalizeKenyanPhone)
        val labeledCode = labeledReceiptPattern.find(text)?.groupValues?.getOrNull(1)
        val genericCode = genericReceiptPattern.findAll(text)
            .map { it.value }
            .firstOrNull { candidate -> !phonePattern.containsMatchIn(candidate) && candidate.toLongOrNull() == null }
        val rawCode = (labeledCode ?: genericCode)?.uppercase()
        val receivedAt = try {
            DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                Instant.ofEpochMilli(timestampMillis).atZone(ZoneId.systemDefault())
            )
        } catch (_: Exception) {
            DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.now().atZone(ZoneId.systemDefault()))
        }

        // Where an SMS has no explicit reference, create a deterministic local id from
        // its content and received time. The full message is not sent to MAA INVEST.
        val code = rawCode ?: syntheticReceiptCode(text, timestampMillis, sourceKey)
        val note = if (rawCode != null) "Receipt number detected" else "No explicit receipt number; generated local duplicate-protection ID"
        return AirtimeReceipt(code, senderPhone, amount, receivedAt, note, senderLabel)
    }

    private fun normalizeKenyanPhone(raw: String): String? {
        val digits = raw.filter(Char::isDigit)
        val local = when {
            digits.startsWith("254") -> digits.drop(3)
            digits.startsWith("0") -> digits.drop(1)
            else -> digits
        }
        if (!Regex("^[17][0-9]{8}$").matches(local)) return null
        return "+254$local"
    }

    private fun syntheticReceiptCode(text: String, timestamp: Long, sourceKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((text.trim() + "|" + timestamp + "|" + sourceKey).toByteArray(Charsets.UTF_8))
        val hex = digest.take(10).joinToString("") { "%02X".format(it) }
        return "SMS-$hex"
    }
}
