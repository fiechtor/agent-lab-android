package nl.fiechtor.agent;

import android.content.ComponentName;
import android.content.Context;
import io.droidmcp.notification.McpNotificationListenerServiceBase;
import io.droidmcp.notification.NotificationListenerHolder;

// Receives notification-listener access so droid-mcp's media playback tools can read active
// media sessions. The system binds it once the owner enables Notification access.
public final class PhoneListenerService extends McpNotificationListenerServiceBase {
    static void register(Context app) {
        NotificationListenerHolder.INSTANCE.set(new ComponentName(app, PhoneListenerService.class));
    }
}
