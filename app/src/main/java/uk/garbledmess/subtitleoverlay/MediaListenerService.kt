package uk.garbledmess.subtitleoverlay

import android.service.notification.NotificationListenerService

/**
 * Intentionally empty. Android only lets an app call
 * MediaSessionManager.getActiveSessions() for other apps' sessions if the caller has an
 * enabled NotificationListenerService. We never read notifications.
 *
 * Enable it from adb with:
 *   cmd notification allow_listener uk.garbledmess.subtitleoverlay/uk.garbledmess.subtitleoverlay.MediaListenerService
 */
class MediaListenerService : NotificationListenerService()
