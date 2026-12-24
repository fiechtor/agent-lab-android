package nl.fiechtor.agent;

import android.content.ComponentName;
import android.content.Context;
import io.droidmcp.alarms.CreateAlarmTool;
import io.droidmcp.alarms.CreateReminderTool;
import io.droidmcp.alarms.CreateTimerTool;
import io.droidmcp.alarms.GetNextAlarmTool;
import io.droidmcp.apps.LaunchAppTool;
import io.droidmcp.core.DroidMcp;
import io.droidmcp.core.McpTool;
import io.droidmcp.core.ToolResult;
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
import io.droidmcp.notification.NotificationListenerHolder;
import io.droidmcp.playback.GetNowPlayingTool;
import io.droidmcp.playback.MediaControlTool;
import io.droidmcp.settings.GetSettingsTool;
import io.droidmcp.settings.SetBrightnessTool;
import io.droidmcp.settings.SetVolumeTool;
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
final class DroidTools {
    private static DroidMcp mcp;

    private static synchronized DroidMcp mcp(Context app) {
        if (mcp == null) {
            NotificationListenerHolder.INSTANCE.set(new ComponentName(app, PhoneListenerService.class));
            ArrayList<McpTool> tools = new ArrayList<>(Arrays.<McpTool>asList(
                new BrowseFilesTool(app), new SearchFilesTool(app), new ReadFileTool(app),
                new WriteFileTool(), new CreateDirectoryTool(), new MoveFileTool(), new DeleteFileTool(),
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
}
