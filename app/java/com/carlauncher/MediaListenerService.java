package com.carlauncher;

import android.service.notification.NotificationListenerService;

/**
 * Required by {@link android.media.session.MediaSessionManager#getActiveSessions} so we can
 * display live song / YouTube / podcast titles on the home media card.
 */
public class MediaListenerService extends NotificationListenerService {
}
