package nl.fiechtor.agent;

// PROTOTYPE (issue #14). Calls droid-mcp's file tools in-process for the Pi bridge extension.
import android.content.Context;
import android.util.Log;
import io.droidmcp.core.*;
import io.droidmcp.files.FilesTools;
import java.util.*;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.jvm.functions.Function2;
import kotlinx.coroutines.BuildersKt;
import kotlinx.coroutines.CoroutineScope;
import org.json.*;

final class DroidTools {
    private final DroidMcp mcp;
    private final Set<String> readOnly=new HashSet<>();
    DroidTools(Context c) {
        List<McpTool> tools=FilesTools.INSTANCE.all(c,true);
        for(McpTool t:tools) if(t.getAnnotations().getReadOnlyHint()) readOnly.add(t.getName());
        mcp=DroidMcp.Companion.builder().addTools(tools).build();
    }
    String list() { String s=mcp.listToolsJson(); Log.i("AgentProbe","tools "+s); return s; }
    String call(String name,String args) throws Exception {
        Log.i("AgentProbe","call "+name+" "+args+" readOnly="+readOnly);
        if(!readOnly.contains(name)) return "refused: prototype only runs read-only tools";
        Map<String,Object> map=new HashMap<>();
        JSONObject j=new JSONObject(args);
        for(Iterator<String> i=j.keys();i.hasNext();){String k=i.next();map.put(k,j.get(k));}
        Function2<CoroutineScope,Continuation<? super ToolResult>,Object> block=(scope,cont)->mcp.callTool(name,map,cont);
        ToolResult r=(ToolResult)BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE,block);
        String out=r.isSuccess()?String.valueOf(JSONObject.wrap(r.getData())):"error: "+r.getErrorMessage();
        Log.i("AgentProbe","result success="+r.isSuccess()+" "+(out.length()>600?out.substring(0,600):out));
        return out;
    }
}
