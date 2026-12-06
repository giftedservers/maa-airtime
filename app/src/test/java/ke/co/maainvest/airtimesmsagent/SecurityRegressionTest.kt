package ke.co.maainvest.airtimesmsagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiClientSecurityTest {
    @Test
    fun acceptsOnlyTheExactServerIssuedDeviceTokenFormat() {
        assertTrue(ApiClient.isValidDeviceToken("a".repeat(64)))
        assertTrue(ApiClient.isValidDeviceToken("0123456789abcdef".repeat(4)))
        assertFalse(ApiClient.isValidDeviceToken("a".repeat(63)))
        assertFalse(ApiClient.isValidDeviceToken("A".repeat(64)))
        assertFalse(ApiClient.isValidDeviceToken("g".repeat(64)))
        assertFalse(ApiClient.isValidDeviceToken("a".repeat(64) + "\n"))
    }

    @Test
    fun outboundSenderLabelNeverClaimsSafaricomAuthentication() {
        assertEquals("UNVERIFIED_DEVICE_REPORT", ApiClient.UNVERIFIED_SERVER_LABEL)
        assertFalse(Regex("(?i)\\bsafaricom\\b").containsMatchIn(ApiClient.UNVERIFIED_SERVER_LABEL))
    }

    @Test
    fun acceptsOnlyTheOfficialReceiptEndpoint() {
        assertTrue(ApiClient.isTrustedEndpoint(ApiClient.DEFAULT_ENDPOINT))
        assertTrue(ApiClient.isTrustedEndpoint("HTTPS://MAAINVEST.CO.KE:443/api/airtime_swap/sms_receipt.php"))
    }

    @Test
    fun rejectsOtherHostsAndEndpointVariants() {
        val rejected = listOf(
            "https://evil.example/api/airtime_swap/sms_receipt.php",
            "https://maainvest.co.ke.evil.example/api/airtime_swap/sms_receipt.php",
            "https://maainvest.co.ke@evil.example/api/airtime_swap/sms_receipt.php",
            "http://maainvest.co.ke/api/airtime_swap/sms_receipt.php",
            "https://maainvest.co.ke:8443/api/airtime_swap/sms_receipt.php",
            "https://maainvest.co.ke/api/airtime_swap/other.php",
            "https://maainvest.co.ke/api/airtime_swap/sms_receipt.php?redirect=evil",
            "https://maainvest.co.ke/api/airtime_swap/sms_receipt.php#fragment"
        )
        rejected.forEach { assertFalse("Should reject: $it", ApiClient.isTrustedEndpoint(it)) }
    }
}

class ReceiptParserSecurityTest {
    @Test
    fun acceptsIncomingSafaricomAirtimeReceiptWithExplicitReference() {
        val receipt = ReceiptParser.parse(
            senderTitle = "Safaricom",
            messageBody = "You have received Ksh 100 airtime from 0712345678. Receipt number QAB12CD34E",
            timestampMillis = 1_780_000_000_000L,
            sourceKey = "test"
        )
        assertNotNull(receipt)
        assertEquals(100, receipt!!.amount)
        assertEquals("+254712345678", receipt.senderPhone)
        assertEquals("QAB12CD34E", receipt.receiptCode)
        assertTrue(receipt.confidenceNote.contains("not independently verified"))
    }

    @Test
    fun outgoingAndUnrelatedMessagesAreRejected() {
        val outgoing = ReceiptParser.parse(
            "Safaricom",
            "You have sent Ksh 100 airtime to 0712345678 successfully",
            1_780_000_000_000L
        )
        val unrelated = ReceiptParser.parse(
            "Safaricom",
            "Your M-Pesa balance is Ksh 100",
            1_780_000_000_000L
        )
        assertNull(outgoing)
        assertNull(unrelated)
    }

    @Test
    fun rejectsMessagesWhoseDisplayedSenderIsNotSafaricom() {
        val receipt = ReceiptParser.parse(
            "Unknown SMS Sender",
            "The subscriber 702055144 transferred 30.00 KSH for you. Sambaza Vibes!",
            1_780_000_000_000L
        )
        assertNull(receipt)
    }

    @Test
    fun rejectsFractionalShillingReceipts() {
        val receipt = ReceiptParser.parse(
            "Safaricom",
            "You have received Ksh 30.50 airtime from 0712345678. Receipt number QAB12CD34E",
            1_780_000_000_000L
        )
        assertNull(receipt)
    }

    @Test
    fun sambazaWithoutCarrierReferenceGetsLocalIdOnly() {
        val receipt = ReceiptParser.parse(
            "Safaricom",
            "The subscriber 702055144 transferred 30.00 KSH for you. Sambaza Vibes!",
            1_780_000_000_000L,
            "test"
        )
        assertNotNull(receipt)
        assertEquals(30, receipt!!.amount)
        assertEquals("+254702055144", receipt.senderPhone)
        assertTrue(receipt.receiptCode.startsWith("LOCAL-"))
        assertTrue(receipt.confidenceNote.contains("duplicate protection"))
    }

    @Test
    fun unlabelledMixedAlphaNumericTextIsNotTreatedAsCarrierReference() {
        val receipt = ReceiptParser.parse(
            "Safaricom",
            "The subscriber 702055144 transferred 30.00 KSH for you. Ref text contains XAB12345678 but no label. Sambaza Vibes!",
            1_780_000_000_000L,
            "test"
        )
        assertNotNull(receipt)
        assertTrue(receipt!!.receiptCode.startsWith("LOCAL-"))
        assertFalse(receipt.receiptCode == "XAB12345678")
    }
}

class NotificationSourcePolicyTest {
    @Test
    fun acceptsOnlyTheSelectedDefaultSmsApplication() {
        assertTrue(isDefaultSmsApplication("com.google.android.apps.messaging", "com.google.android.apps.messaging"))
        assertTrue(isDefaultSmsApplication("com.Samsung.android.messaging", "COM.SAMSUNG.ANDROID.MESSAGING"))
        assertFalse(isDefaultSmsApplication("com.google.android.apps.messaging", "com.samsung.android.messaging"))
        assertFalse(isDefaultSmsApplication(null, "com.google.android.apps.messaging"))
        assertFalse(isDefaultSmsApplication("", "com.google.android.apps.messaging"))
    }
}

class NotificationAccessSettingsTest {
    @Test
    fun detectsOnlyTheExactNotificationListenerComponent() {
        val component = "ke.co.maainvest.airtimesmsagent/.AirtimeNotificationListener"
        assertTrue(isNotificationListenerListed(component, component))
        assertTrue(isNotificationListenerListed("other.pkg/.Listener:$component", component))
        assertFalse(isNotificationListenerListed(null, component))
        assertFalse(isNotificationListenerListed("", component))
        assertFalse(isNotificationListenerListed("other.pkg/.Listener", component))
        assertFalse(isNotificationListenerListed("$component.extra", component))
    }
}

class AutomaticForegroundSyncPolicyTest {
    @Test
    fun retriesQueuedReportsOnlyWhenDeviceTokenIsValid() {
        assertTrue(shouldAutoSyncPendingReports(1, true))
        assertTrue(shouldAutoSyncPendingReports(5, true))
        assertFalse(shouldAutoSyncPendingReports(0, true))
        assertFalse(shouldAutoSyncPendingReports(1, false))
        assertFalse(shouldAutoSyncPendingReports(0, false))
    }
}

class ReceiptQueueAcknowledgementTest {
    @Test
    fun onlyAcknowledgedReceiptCodesAreRemoved() {
        val acknowledged = setOf("RCP-ACCEPTED")
        assertFalse(shouldRetainReceipt("RCP-ACCEPTED", acknowledged))
        assertTrue(shouldRetainReceipt("RCP-FAILED", acknowledged))
        assertTrue(shouldRetainReceipt("RCP-ARRIVED-DURING-SYNC", acknowledged))
        assertTrue(shouldRetainReceipt("", acknowledged))
    }
}
