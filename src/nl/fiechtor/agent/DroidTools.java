package nl.fiechtor.agent;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.database.Cursor;
import android.os.Build;
import android.os.Bundle;
import android.provider.CalendarContract;
import android.provider.ContactsContract;
import android.service.notification.StatusBarNotification;
import io.droidmcp.alarms.CreateAlarmTool;
import io.droidmcp.alarms.CreateReminderTool;
import io.droidmcp.alarms.CreateTimerTool;
import io.droidmcp.alarms.GetNextAlarmTool;
import io.droidmcp.apps.LaunchAppTool;
import io.droidmcp.calendar.CreateEventTool;
import io.droidmcp.calendar.DeleteEventTool;
import io.droidmcp.calendar.ListCalendarsTool;
import io.droidmcp.calendar.ReadCalendarTool;
import io.droidmcp.calendar.SearchEventsTool;
import io.droidmcp.calendar.UpdateEventTool;
import io.droidmcp.contacts.CreateContactTool;
import io.droidmcp.contacts.DeleteContactTool;
import io.droidmcp.contacts.ListContactsTool;
import io.droidmcp.contacts.ReadContactTool;
import io.droidmcp.contacts.SearchContactsTool;
import io.droidmcp.contacts.UpdateContactTool;
import io.droidmcp.core.DroidMcp;
import io.droidmcp.core.McpTool;
import io.droidmcp.core.ToolResult;
import io.droidmcp.core.support.AppLabels;
import io.droidmcp.dnd.GetDndStatusTool;
import io.droidmcp.dnd.SetDndModeTool;
import io.droidmcp.files.BrowseFilesTool;
import io.droidmcp.files.CreateDirectoryTool;
import io.droidmcp.files.DeleteFileTool;
import io.droidmcp.files.MoveFileTool;
import io.droidmcp.files.ReadFileTool;
import io.droidmcp.files.SearchFilesTool;
import io.droidmcp.files.WriteFileTool;
import io.droidmcp.flashlight.SetFlashlightBrightnessTool;
import io.droidmcp.flashlight.ToggleFlashlightTool;
import io.droidmcp.intent.OpenDeepLinkTool;
import io.droidmcp.intent.SendIntentTool;
import io.droidmcp.intent.ShareContentTool;
import io.droidmcp.location.GetCurrentLocationTool;
import io.droidmcp.location.GetLocationAddressTool;
import io.droidmcp.notification.McpNotificationListenerServiceBase;
import io.droidmcp.notification.NotificationListenerHolder;
import io.droidmcp.notification.NotificationStore;
import io.droidmcp.notification.RepliableNotification;
import io.droidmcp.notificationsreply.DismissNotificationTool;
import io.droidmcp.notificationsreply.InvokeNotificationActionTool;
import io.droidmcp.notificationsreply.ListNotificationsTool;
import io.droidmcp.notificationsreply.ListRepliableNotificationsTool;
import io.droidmcp.notificationsreply.NotificationsReplyTools;
import io.droidmcp.notificationsreply.ReplyToNotificationTool;
import io.droidmcp.playback.GetNowPlayingTool;
import io.droidmcp.playback.MediaControlTool;
import io.droidmcp.settings.GetSettingsTool;
import io.droidmcp.settings.SetBrightnessTool;
import io.droidmcp.settings.SetVolumeTool;
import io.droidmcp.sms.ReadMessagesTool;
import io.droidmcp.sms.SearchMessagesTool;
import io.droidmcp.sms.SendMessageTool;
import io.droidmcp.web.FetchWebpageTool;
import io.droidmcp.web.WebSearchTool;
import java.util.*;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.jvm.functions.Function2;
import kotlinx.coroutines.BuildersKt;
import kotlinx.coroutines.CoroutineScope;
import org.json.*;

// The only class that touches droid-mcp. Tools are made one by one: a module's all() leaves write
// tools out when the permission is missing, and core's composite tools must not slip in.
// Only tools in PhoneTools.CATALOG are registered.
public final class DroidTools {
    private static DroidMcp mcp;

    private static synchronized DroidMcp mcp(Context app) {
        if (mcp == null) {
            NotificationListenerHolder.INSTANCE.set(new ComponentName(app, PhoneListenerService.class));
            ArrayList<McpTool> tools = new ArrayList<>(Arrays.<McpTool>asList(
                new BrowseFilesTool(app), new SearchFilesTool(app), new ReadFileTool(app),
                new WriteFileTool(), new CreateDirectoryTool(), new MoveFileTool(), new DeleteFileTool(),
                new ListNotificationsTool(app), new ListRepliableNotificationsTool(app),
                new ReplyToNotificationTool(app), new DismissNotificationTool(app),
                new InvokeNotificationActionTool(app),
                new ListCalendarsTool(app), new ReadCalendarTool(app), new SearchEventsTool(app),
                new CreateEventTool(app), new UpdateEventTool(app), new DeleteEventTool(app),
                new ListContactsTool(app), new SearchContactsTool(app), new ReadContactTool(app),
                new CreateContactTool(app), new UpdateContactTool(app), new DeleteContactTool(app),
                new ReadMessagesTool(app), new SearchMessagesTool(app), new SendMessageTool(app),
                new CreateAlarmTool(app), new CreateTimerTool(app), new CreateReminderTool(app), new GetNextAlarmTool(app),
                new GetCurrentLocationTool(app), new GetLocationAddressTool(app),
                new LaunchAppTool(app), new OpenDeepLinkTool(app), new ShareContentTool(app), new SendIntentTool(app),
                new GetNowPlayingTool(app), new MediaControlTool(app),
                new GetSettingsTool(app), new SetVolumeTool(app), new SetBrightnessTool(app),
                new GetDndStatusTool(app), new SetDndModeTool(app),
                new ToggleFlashlightTool(app), new SetFlashlightBrightnessTool(app),
                new WebSearchTool(), new FetchWebpageTool()));
            tools.removeIf(t -> PhoneTools.tool(PhoneTools.PREFIX + t.getName()) == null);
            mcp = DroidMcp.Companion.builder().addTools(tools).build();
        }
        return mcp;
    }

    // What the bridge extension registers: the granted phone tools with droid-mcp's schemas.
    static String definitions(Context app, List<String> granted) throws JSONException {
        String json = mcp(app).listToolsJson().trim();
        JSONArray all = json.startsWith("[") ? new JSONArray(json) : new JSONObject(json).getJSONArray("tools");
        JSONArray out = new JSONArray();
        for (int i = 0; i < all.length(); i++) {
            JSONObject tool = all.getJSONObject(i);
            String name = PhoneTools.PREFIX + tool.getString("name");
            if (!granted.contains(name)) continue;
            JSONObject schema = tool.has("parameters") ? tool.getJSONObject("parameters") : tool.getJSONObject("inputSchema");
            // phone_web_search runs WebSearch; droid-mcp only supplies its arguments.
            String description = name.equals(PhoneTools.PREFIX + "web_search") ? WebSearch.DESCRIPTION
                : PhoneTools.rewriteDescription(tool.optString("description"));
            rewriteDescriptions(schema);
            out.put(new JSONObject().put("name", name).put("description", description).put("parameters", schema));
        }
        return out.toString();
    }

    // Parameter descriptions can name sibling droid-mcp tools too; rewrite every description in
    // the generated JSON schema.
    private static void rewriteDescriptions(Object node) throws JSONException {
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            ArrayList<String> keys = new ArrayList<>();
            Iterator<String> it = obj.keys();
            while (it.hasNext()) keys.add(it.next());
            for (String k : keys) {
                Object v = obj.opt(k);
                if (v instanceof String && "description".equals(k)) obj.put(k, PhoneTools.rewriteDescription((String) v));
                else if (v instanceof JSONObject || v instanceof JSONArray) rewriteDescriptions(v);
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                Object v = arr.opt(i);
                if (v instanceof JSONObject || v instanceof JSONArray) rewriteDescriptions(v);
            }
        }
    }

    // Blocks; call off the UI thread. A failed call throws with droid-mcp's message.
    static String call(Context app, String name, Map<String,Object> args) throws Exception {
        if ((PhoneTools.PREFIX + "invoke_notification_action").equals(name))
            return invokeAction(app, args == null ? Collections.<String,Object>emptyMap() : args);
        if ((PhoneTools.PREFIX + "web_search").equals(name)) return String.valueOf(JSONObject.wrap(WebSearch.search(args)));
        final DroidMcp tools = mcp(app);
        final String droidName = name.substring(PhoneTools.PREFIX.length());
        Function2<CoroutineScope,Continuation<? super ToolResult>,Object> block =
            (scope, continuation) -> tools.callTool(droidName, args, continuation);
        ToolResult result = (ToolResult) BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, block);
        if (!result.isSuccess()) throw new Exception(result.getErrorMessage());
        return String.valueOf(JSONObject.wrap(result.getData()));
    }

    // The notification tool's button press runs here instead of droid-mcp's own call so an
    // activity PendingIntent is allowed to start from the background on Android 14+.
    private static String invokeAction(Context app, Map<String,Object> args) throws Exception {
        Object rawKey = args.get("key");
        String key = rawKey == null ? null : String.valueOf(rawKey);
        if (key == null || key.trim().isEmpty()) throw new Exception("key is required");
        Object rawIndex = args.get("action_index");
        if (!(rawIndex instanceof Number)) throw new Exception("provide exactly one of action_label or action_index");
        int index = ((Number) rawIndex).intValue();
        StatusBarNotification sbn = NotificationStore.INSTANCE.findByKey(key);
        if (sbn == null) throw new Exception("No active notification found for key '" + key + "'.");
        if (sbn.getPackageName().equals(app.getPackageName()))
            throw new Exception("Notifications from this app can't be acted on.");
        Notification n = sbn.getNotification();
        Notification.Action[] actions = n == null ? null : n.actions;
        if (actions == null || actions.length == 0) throw new Exception("notification has no actions");
        if (index < 0 || index >= actions.length)
            throw new Exception("index " + index + " out of range (0.." + (actions.length - 1) + ")");
        Notification.Action action = actions[index];
        String actionLabel = action.title == null ? null : action.title.toString();
        PendingIntent pending = action.actionIntent;
        if (pending == null)
            throw new Exception("action '" + (actionLabel == null ? String.valueOf(index) : actionLabel) + "' has no PendingIntent");
        if (pending.isActivity() && !inForeground())
            throw new Exception("This notification button opens a screen, and Android blocks that while Agent Lab is in the background. Open Agent Lab and try again.");
        Bundle options = null;
        if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions opts = ActivityOptions.makeBasic();
            opts.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            options = opts.toBundle();
        }
        try {
            pending.send(app, 0, null, null, null, null, options);
        } catch (PendingIntent.CanceledException e) {
            throw new Exception("PendingIntent.send failed: " + (e.getMessage() == null ? "canceled" : e.getMessage()));
        }
        JSONObject result = new JSONObject();
        result.put("success", true);
        result.put("key", key);
        result.put("action_label", actionLabel);
        result.put("package_name", sbn.getPackageName());
        return result.toString();
    }

    private static boolean inForeground() {
        ActivityManager.RunningAppProcessInfo info = new ActivityManager.RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(info);
        return info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
    }

    // Reads the target of a phone tool that acts on one notification, event or contact, off the
    // UI thread. The notification store is droid-mcp's; calendar and contacts use Android providers.
    static PhoneTargets.Source source(final Context app) {
        final AppLabels labels = new AppLabels(app.getPackageManager());
        return new PhoneTargets.Source() {
            @Override public String notificationProblem() {
                try {
                    if (NotificationListenerHolder.INSTANCE.getComponentName() == null)
                        return "NotificationListenerService not configured. The host app must call NotificationListenerHolder.set() with its listener ComponentName.";
                    if (!NotificationsReplyTools.INSTANCE.isNotificationListenerEnabled(app))
                        return "Notification listener access not granted. Enable it in Settings > Apps > Special access > Notification access.";
                    if (!McpNotificationListenerServiceBase.Companion.isConnected())
                        return "Notification listener is not connected yet. Android binds it shortly after access is granted or the app restarts; try again in a moment.";
                } catch (Throwable e) {
                    return "The notification listener could not be checked.";
                }
                return null;
            }
            @Override public PhoneTargets.Notification notification(String key) {
                StatusBarNotification sbn = NotificationStore.INSTANCE.findByKey(key);
                if (sbn == null) return null;
                Notification n = sbn.getNotification();
                String title = null, text = null, bigText = null;
                ApplicationInfo appInfo = null;
                if (n != null && n.extras != null) {
                    Bundle extras = n.extras;
                    CharSequence t = extras.getCharSequence(Notification.EXTRA_TITLE);
                    if (t != null) title = t.toString();
                    CharSequence x = extras.getCharSequence(Notification.EXTRA_TEXT);
                    if (x != null) text = x.toString();
                    CharSequence b = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
                    if (b != null) bigText = b.toString();
                    appInfo = extraAppInfo(extras);
                }
                String appLabel = labels.labelFor(sbn.getPackageName(), appInfo);
                RepliableNotification repliable = NotificationStore.INSTANCE.findRepliable(key);
                String replyLabel = null, replyHint = null;
                if (repliable != null && repliable.getReplyAction() != null) {
                    replyLabel = repliable.getReplyAction().getLabel();
                    replyHint = repliable.getReplyAction().getHintLabel();
                }
                ArrayList<PhoneTargets.Action> actions = new ArrayList<>();
                Notification.Action[] rawActions = n == null ? null : n.actions;
                if (rawActions != null) for (Notification.Action a : rawActions) {
                    String actionTitle = a.title == null ? null : a.title.toString();
                    actions.add(new PhoneTargets.Action(actionTitle, a.actionIntent != null));
                }
                boolean own = sbn.getPackageName().equals(app.getPackageName());
                return new PhoneTargets.Notification(key, sbn.getPackageName(), appLabel, title, text, bigText,
                    sbn.getPostTime(), own, repliable != null, replyLabel, replyHint, actions);
            }
            @Override public PhoneTargets.Event event(long id) {
                String[] projection = {
                    CalendarContract.Events._ID, CalendarContract.Events.TITLE,
                    CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND, CalendarContract.Events.ALL_DAY,
                    CalendarContract.Events.RRULE, CalendarContract.Events.RDATE, CalendarContract.Events.CALENDAR_ACCESS_LEVEL,
                    CalendarContract.Events.DURATION
                };
                String selection = CalendarContract.Events._ID + " = ? AND " + CalendarContract.Events.DELETED + " != 1";
                try (Cursor c = app.getContentResolver().query(CalendarContract.Events.CONTENT_URI,
                        projection, selection, new String[]{String.valueOf(id)}, null)) {
                    if (c == null || !c.moveToFirst()) return null;
                    long start = c.getLong(2);
                    Long end = c.isNull(3) ? null : c.getLong(3);
                    boolean allDay = c.getInt(4) == 1;
                    boolean recurring = !isEmpty(c.getString(5)) || !isEmpty(c.getString(6));
                    return new PhoneTargets.Event(c.getLong(0), c.getString(1), start, end, allDay, recurring, c.getInt(7), c.getString(8));
                } catch (Exception e) {
                    return null;
                }
            }
            @Override public PhoneTargets.Contact contact(long id) {
                String[] projection = {
                    ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                    ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP
                };
                try (Cursor c = app.getContentResolver().query(ContactsContract.Contacts.CONTENT_URI,
                        projection, ContactsContract.Contacts._ID + " = ?", new String[]{String.valueOf(id)}, null)) {
                    if (c == null || !c.moveToFirst()) return null;
                    long updated = c.isNull(2) ? 0L : c.getLong(2);
                    return new PhoneTargets.Contact(c.getLong(0), c.getString(1), updated);
                } catch (Exception e) {
                    return null;
                }
            }
        };
    }

    private static boolean isEmpty(String value) { return value == null || value.isEmpty(); }

    private static ApplicationInfo extraAppInfo(Bundle extras) {
        try {
            if (Build.VERSION.SDK_INT >= 34) return extras.getParcelable("android.appInfo", ApplicationInfo.class);
            @SuppressWarnings("deprecation")
            ApplicationInfo info = extras.getParcelable("android.appInfo");
            return info;
        } catch (Throwable e) {
            return null;
        }
    }
}
