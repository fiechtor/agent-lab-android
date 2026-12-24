package nl.fiechtor.agent;

import android.content.ComponentName;
import android.content.Context;
import io.droidmcp.core.DroidMcp;
import io.droidmcp.core.McpTool;
import io.droidmcp.core.ToolResult;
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
import io.droidmcp.files.BrowseFilesTool;
import io.droidmcp.files.CreateDirectoryTool;
import io.droidmcp.files.DeleteFileTool;
import io.droidmcp.files.MoveFileTool;
import io.droidmcp.files.ReadFileTool;
import io.droidmcp.files.SearchFilesTool;
import io.droidmcp.files.WriteFileTool;
import io.droidmcp.notification.McpNotificationListenerServiceBase;
import io.droidmcp.notification.NotificationListenerHolder;
import io.droidmcp.notificationsreply.DismissNotificationTool;
import io.droidmcp.notificationsreply.InvokeNotificationActionTool;
import io.droidmcp.notificationsreply.ListNotificationsTool;
import io.droidmcp.notificationsreply.ListRepliableNotificationsTool;
import io.droidmcp.notificationsreply.ReplyToNotificationTool;
import io.droidmcp.sms.ReadMessagesTool;
import io.droidmcp.sms.SearchMessagesTool;
import io.droidmcp.sms.SendMessageTool;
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
            NotificationListenerHolder.INSTANCE.set(new ComponentName(app, PhoneNotificationService.class));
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
                new ReadMessagesTool(app), new SearchMessagesTool(app), new SendMessageTool(app)));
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
            String description = tool.optString("description");
            // The descriptions name each other, and warn about limits that All files access lifts.
            for (PhoneTools.Tool t : PhoneTools.CATALOG)
                description = description.replaceAll("\\b" + t.name.substring(PhoneTools.PREFIX.length()) + "\\b", t.name);
            description = description.replaceAll("\\s*(On )?Android 11\\+[^.]*\\.", "");
            out.put(new JSONObject().put("name", name).put("description", description).put("parameters", schema));
        }
        return out.toString();
    }

    // Blocks; call off the UI thread. A failed call throws with droid-mcp's message.
    static String call(Context app, String name, Map<String,Object> args) throws Exception {
        final DroidMcp tools = mcp(app);
        final String droidName = name.substring(PhoneTools.PREFIX.length());
        Function2<CoroutineScope,Continuation<? super ToolResult>,Object> block =
            (scope, continuation) -> tools.callTool(droidName, args, continuation);
        ToolResult result = (ToolResult) BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, block);
        if (!result.isSuccess()) throw new Exception(result.getErrorMessage());
        return String.valueOf(JSONObject.wrap(result.getData()));
    }

    // Android binds this when the owner grants notification access. Only the methods inherited
    // from droid-mcp's base are needed: it keeps the notification store the reply tools read.
    public static final class PhoneNotificationService extends McpNotificationListenerServiceBase {}
}
