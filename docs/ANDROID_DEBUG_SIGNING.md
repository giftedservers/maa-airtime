# Persistent Android QA APK signing

GitHub Actions must use the same private signing identity for every debug APK so Android can update the installed package without treating every release as a new sideloaded app.

## Required repository secrets

In **Settings → Secrets and variables → Actions**, add:

- `MAA_AIRTIME_DEBUG_KEYSTORE_BASE64`: the one-line Base64 contents of the QA-only JKS file supplied privately to the repository owner.
- `MAA_AIRTIME_DEBUG_KEYSTORE_PASSWORD`: the JKS store password. The key password is the same.

The alias is fixed as `maa-airtime-debug`.

Do not commit the keystore, its password, or its Base64 representation. Do not reuse this QA key for production signing.

## Until the secrets are added

Unit tests and build checks still run, but the workflow deliberately does not publish a debug APK. This prevents another temporary runner-generated signing key from being distributed.

## One-time transition

The existing v1.1.5 debug APK was signed with a temporary certificate which cannot be recovered from the APK. It cannot be updated in place with the persistent QA key. Moving to persistent signing therefore requires one final uninstall/reinstall, followed by one manual Android Restricted Settings approval for notification access. After that, future debug APKs signed with the persistent key can update in place without resetting that approval.

Before uninstalling, confirm the receipt queue is empty and keep the device token available so it can be entered again. The production application uses a separate package identity and a separate release signing key.
