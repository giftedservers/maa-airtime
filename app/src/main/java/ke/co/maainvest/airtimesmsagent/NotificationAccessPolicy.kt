package ke.co.maainvest.airtimesmsagent

/** True only when Android's enabled-listener setting contains this exact component. */
internal fun isNotificationListenerListed(enabledListeners: String?, componentName: String): Boolean =
    !enabledListeners.isNullOrBlank() &&
        !componentName.isBlank() &&
        enabledListeners.split(":").any { it.equals(componentName, ignoreCase = true) }

/** Only attempt automatic foreground sync when there is queued work and a valid device token. */
internal fun shouldAutoSyncPendingReports(pendingCount: Int, deviceTokenValid: Boolean): Boolean =
    pendingCount > 0 && deviceTokenValid
