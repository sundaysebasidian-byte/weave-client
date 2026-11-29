package io.weave.client

internal enum class NotificationPermissionAction { REQUEST, OPEN_APP_SETTINGS, OPEN_CONNECTION_CHANNEL, NONE }

/** Notification consent is optional and never starts or stops a tunnel. */
internal fun notificationPermissionAction(
    runtimePermissionRequired: Boolean,
    runtimePermissionGranted: Boolean,
    appNotificationsEnabled: Boolean,
    connectionChannelBlocked: Boolean,
    requestedBefore: Boolean,
    showRationale: Boolean,
): NotificationPermissionAction = when {
    runtimePermissionRequired && !runtimePermissionGranted && (!requestedBefore || showRationale) ->
        NotificationPermissionAction.REQUEST
    runtimePermissionRequired && !runtimePermissionGranted || !appNotificationsEnabled ->
        NotificationPermissionAction.OPEN_APP_SETTINGS
    connectionChannelBlocked -> NotificationPermissionAction.OPEN_CONNECTION_CHANNEL
    else -> NotificationPermissionAction.NONE
}
