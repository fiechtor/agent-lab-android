package nl.fiechtor.agent;

import java.io.File;
import java.io.IOException;
import java.util.*;

// The built-in Builder profile and the tools only it holds. Pure Java so the fixed id, its
// default grants and workspace confinement can be tested off the phone.
final class Builder {
    static final String ID = "builder";
    static final String NAME = "Builder";
    static final String DEFAULT_PROMPT = "You are the Builder in Agent Lab. You write skills in your workspace and submit them for the owner's approval; you can also propose changes to profiles. Use submit_skill with a folder in your workspace that contains SKILL.md. Use propose_profile_changes to suggest profile changes. Nothing you submit or propose is applied until the owner approves it; never claim it already is. You have no shell by default. Never expect to see provider keys or MCP tokens.";
    static final String TAG = "agentlab-builder:v1";
    static final String SUBMIT_SKILL = "submit_skill", PROPOSE_CHANGES = "propose_profile_changes";
    static final String[] TOOLS = {SUBMIT_SKILL, PROPOSE_CHANGES};

    private Builder() {}

    static boolean isBuiltin(Store.Profile profile) { return profile != null && ID.equals(profile.id); }
    static boolean isBuiltinId(String id) { return ID.equals(id); }

    static boolean isTool(String name) {
        if (name == null) return false;
        for (String tool : TOOLS) if (tool.equals(name)) return true;
        return false;
    }

    static List<String> tools() { return Arrays.asList(TOOLS); }

    static Store.Profile create(String providerId, String model, String folder) {
        Store.Profile profile = new Store.Profile(ID, NAME, DEFAULT_PROMPT,
            providerId == null ? "" : providerId, model == null ? "" : model, Store.DEFAULT_THINKING, folder);
        for (Map.Entry<String,String> grant : Grants.defaultGrants().entrySet())
            profile.grants.put(grant.getKey(), grant.getValue());
        return profile;
    }

    // The skill folder a Builder tool names must be inside the Builder's own workspace.
    // Resolves paths like the file tools do; returns the canonical folder.
    static File skillFolder(String workspace, String home, String raw) throws IOException {
        if (workspace == null || workspace.isEmpty())
            throw new IOException("The Builder workspace is not ready.");
        if (raw == null || raw.trim().isEmpty())
            throw new IOException("Name a folder in your workspace that contains SKILL.md.");
        String resolved;
        try {
            resolved = Workspace.resolve(raw, workspace, home);
        } catch (RuntimeException e) {
            throw new IOException("That skill folder is not inside your workspace.");
        }
        String root = new File(workspace).getCanonicalPath();
        String candidate = new File(resolved).getCanonicalPath();
        if (!Workspace.within(root, candidate))
            throw new IOException("That skill folder is not inside your workspace.");
        File dir = new File(candidate);
        if (!dir.isDirectory() || java.nio.file.Files.isSymbolicLink(dir.toPath()))
            throw new IOException("There is no folder at " + raw.trim() + " in your workspace.");
        return dir;
    }

    // Reason text comes from a model; keep it bounded and usable on screen.
    static String reason(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) throw new IllegalArgumentException("Give the owner a reason for this Builder request.");
        if (value.length() > 4000) value = value.substring(0, 4000);
        return value;
    }
}
