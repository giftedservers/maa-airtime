# MAA Airtime SMS Agent

Android companion app for reporting Safaricom airtime receipt details to the MAA INVEST receipt API.

## Current app build

- Version: 1.1.1 (version code 8)
- Android: min SDK 26; compile and target SDK 36
- Java: 17
- Gradle: 8.13
- Package: `ke.co.maainvest.airtimesmsagent`

## How it works

1. The handset receives an SMS notification in its selected default SMS application.
2. The user has explicitly enabled Android Notification Access for MAA Airtime.
3. The app examines notifications from the default SMS app only and attempts to parse an incoming Safaricom airtime receipt.
4. Parsed receipt fields are written to an encrypted local queue using an Android Keystore AES-GCM key.
5. The app submits the receipt details to the fixed MAA INVEST HTTPS endpoint.
6. The MAA INVEST backend validates the device token and independently verifies/matches the receipt before making any payout decision. The app sends an unverified label so a receipt report cannot pass the current backend's Safaricom-sender-label check for automatic payout.

The phone is a receipt-reporting agent. It is **not** a payout authority and must never decide that a customer is entitled to M-Pesa based solely on notification text. When Safaricom's SMS contains no explicit carrier reference, the parser creates a local `SMS-...` synthetic identifier from a hash of the notification content, timestamp, and notification key. That value is a local duplicate-protection ID, not a carrier transaction reference; the backend must not treat it as proof of a transfer.

## Data and permissions

The app requests Internet access and boot-completed delivery for retry scheduling. It does not request `READ_SMS`, `RECEIVE_SMS`, contacts, call-log, location, or storage permissions.

Android Notification Access is a sensitive, user-granted capability: while enabled, Android can expose notification content to the listener. The app filters notifications to the selected default SMS application. Raw SMS text is handled in memory for parsing and is not written to preferences or included in API requests. The notification title is only a local filter and is never forwarded as a verified sender identity.

Only these values are sent to the server:
- explicit labelled receipt/reference code, or a `LOCAL-...` duplicate-protection ID where the SMS has no labelled reference
- the fixed `UNVERIFIED_DEVICE_REPORT` label (never the contact name or displayed sender title)
- sender phone number, when present in the notification
- amount in whole Kenyan shillings
- received timestamp

The API device token and pending queue are encrypted with an AES-GCM key held by Android Keystore. Android backup is disabled. Plaintext UI status is limited to operational state and is cleared once on upgrade to remove sensitive entries written by older versions.

A visible notification sender label is only a local filtering clue. It is not cryptographic proof that a message originated from Safaricom. Server-side validation is mandatory.

## Server endpoint and request contract

The app accepts only this exact endpoint:

`https://maainvest.co.ke/api/airtime_swap/sms_receipt.php`

The endpoint is compiled into the app and displayed read-only. HTTPS connections do not follow redirects, so the bearer device token is not forwarded to a redirected host.

The client sends a JSON POST with an Authorization bearer token and the fields listed above. It expects a 2xx JSON response containing either `ok: true` or `duplicate: true` before removing a receipt from its local queue. Non-2xx responses, malformed JSON, and unaccepted responses remain queued for retry.

**Backend requirements before production payouts:**
- validate and revoke per-device tokens; do not share one token across phones
- validate payload types, amount bounds, timestamp format, and receipt identifier
- match receipt data against an authoritative Safaricom or approved provider record where available
- use a database uniqueness constraint/idempotency key on the receipt code
- make receipt acceptance and payout state transitions transactional
- never pay twice when the same receipt is submitted again
- authenticate provider callbacks and verify their signatures
- log administrative overrides and payout decisions on the server
- return `duplicate: true` only for a previously accepted receipt, not for an arbitrary repeated request

The Android repository does not contain the deployed PHP receipt endpoint. Confirm its implementation in the MAA INVEST backend repository before enabling real payouts.

## Setup on the receiving handset

1. Install the QA APK from the GitHub Actions artifact for a pull request or build workflow.
2. Set the SMS application you intend to use as the Android **default SMS app**.
3. Keep SMS notifications enabled and message previews visible on this dedicated receiving handset.
4. Open MAA Airtime and enable its Notification Access permission in Android Settings.
5. Obtain a per-device token from the MAA INVEST administrator and enter it in the app. The API endpoint is fixed; do not change it.
6. Send a small test Sambaza receipt and confirm the app reports the receipt as queued/sent and the backend records the matching event.

Notification Access is a broad user-granted permission. Use a dedicated receiving handset and disclose the purpose of the permission to its user.

## Build locally

Install Android SDK Platform 36 and Java 17, then use the checked-in Gradle launcher script:

```bash
./gradlew testDebugUnitTest assembleDebug assembleRelease
```

The Gradle 8.13 binary distribution SHA-256 is pinned in `gradle/wrapper/gradle-wrapper.properties` and verified by both checked-in launcher scripts before execution. The scripts do not fall back to an arbitrary system Gradle installation.

- `assembleDebug` produces a QA APK.
- `assembleRelease` verifies the minified/shrunk release build. Without signing environment variables it produces an unsigned release APK.

## CI and security scanning

- `.github/workflows/main.yml` runs unit tests, builds debug and minified release variants, and uploads the debug QA APK.
- `.github/workflows/codeql.yml` runs CodeQL for Kotlin/Java on pushes, pull requests, and weekly.
- `.github/dependabot.yml` checks Gradle and GitHub Actions dependencies weekly.
- GitHub Actions are pinned to full commit SHAs rather than moving version tags.

## Production signing

The signed APK and Play upload AAB job runs only after a push to `main`, and only in the `maa-airtime-production` GitHub Environment.

Before storing signing secrets, configure that environment with required reviewers and restrict who can deploy to it. Add these **environment secrets**:

- `MAA_AIRTIME_KEYSTORE_BASE64` — base64-encoded existing release/upload keystore
- `MAA_AIRTIME_KEYSTORE_PASSWORD`
- `MAA_AIRTIME_KEY_ALIAS`
- `MAA_AIRTIME_KEY_PASSWORD`

Use the same signing key required to update the currently distributed Android application. Never commit the keystore or passwords. If no signing secrets are present, the workflow skips signing rather than producing a falsely labelled production artifact.

A QA/debug APK is not a production release and may not be installable as an update to an app signed with a different key.

## Version history

- 1.1.1 — default-SMS-app-only notification filter, pinned build actions, release shrink check, optional protected signing, wrapper checksum, and setup/backend documentation.
- 1.1.0 — fixed production endpoint, validated device token, safe queue acknowledgements, privacy cleanup, CodeQL and Dependabot.
