package com.carlauncher;

import android.service.notification.NotificationListenerService;

/**
 * Empty listener. Its only job is to grant MediaSessionManager access to active media sessions.
 * Notification contents are never read, stored, or sent anywhere.
 */
public final class MediaListenerService extends NotificationListenerService {
}
