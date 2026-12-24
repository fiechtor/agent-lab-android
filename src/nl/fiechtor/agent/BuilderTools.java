package nl.fiechtor.agent;

import java.io.File;
import java.io.IOException;
import java.util.*;

// Pure-Java parsing for the Builder's own tool calls and the response sent back over the
// extension UI channel. File staging and Store commits happen around this in SessionRuntime.
final class BuilderTools {
    static final class Request {
        final String tool, reason;
        final File folder;
        final List<?> changes;

        Request(String tool, String reason, File folder, List<?> changes) {
            this.tool = tool; this.reason = reason; this.folder = folder; this.changes = changes;
        }
    }

    private BuilderTools() {}

    static Request parse(String payloadText, String workspace, String home) throws IOException {
        Map<String,Object> payload = Json.object(payloadText == null ? "" : payloadText);
        if (payload == null) throw new IOException("The Builder request was invalid.");
        Object rawTool = payload.get("tool");
        String tool = rawTool instanceof String ? (String) rawTool : "";
        Object rawParams = payload.get("params");
        Map<String,Object> params = rawParams instanceof Map ? cast(rawParams) : new LinkedHashMap<String,Object>();
        if (Builder.SUBMIT_SKILL.equals(tool)) {
            Object rawPath = params.get("path");
            if (!(rawPath instanceof String)) throw new IOException("Name a folder in your workspace that contains SKILL.md.");
            Object rawReason = params.get("reason");
            String reason = Builder.reason(rawReason instanceof String ? (String) rawReason : "");
            File folder = Builder.skillFolder(workspace, home, (String) rawPath);
            return new Request(tool, reason, folder, null);
        }
        if (Builder.PROPOSE_CHANGES.equals(tool)) {
            Object rawReason = params.get("reason");
            String reason = Builder.reason(rawReason instanceof String ? (String) rawReason : "");
            Object rawChanges = params.get("changes");
            if (!(rawChanges instanceof List)) throw new IOException("A proposal needs a \"changes\" array.");
            return new Request(tool, reason, null, (List<?>) rawChanges);
        }
        if (Builder.TEST_EXTENSION.equals(tool)) {
            Object rawPath = params.get("path");
            if (!(rawPath instanceof String))
                throw new IOException("Name a folder in your workspace that contains manifest.json and index.js.");
            File folder = Builder.extensionFolder(workspace, home, (String) rawPath);
            return new Request(tool, "", folder, null);
        }
        if (Builder.SUBMIT_EXTENSION.equals(tool)) {
            Object rawPath = params.get("path");
            if (!(rawPath instanceof String))
                throw new IOException("Name a folder in your workspace that contains manifest.json and index.js.");
            Object rawReason = params.get("reason");
            String reason = Builder.reason(rawReason instanceof String ? (String) rawReason : "");
            File folder = Builder.extensionFolder(workspace, home, (String) rawPath);
            return new Request(tool, reason, folder, null);
        }
        throw new IOException("Unknown Builder tool: " + tool);
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> cast(Object value) {
        return (Map<String,Object>) value;
    }

    static String ok(String text) { return response(true, text); }
    static String error(String text) { return response(false, text == null ? "The Builder tool failed." : text); }

    private static String response(boolean ok, String text) {
        StringBuilder b = new StringBuilder();
        b.append("{\"ok\":").append(ok).append(",\"text\":");
        Grants.quote(b, text == null ? "" : text);
        b.append('}');
        return b.toString();
    }
}
