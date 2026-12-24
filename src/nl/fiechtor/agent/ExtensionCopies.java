package nl.fiechtor.agent;

import java.io.File;
import java.io.IOException;
import java.util.*;

// Pure-Java per-session copies of the picked extension versions. The engine loads these, not
// the store: an approval or removal later does not change what a running session reads.
final class ExtensionCopies {
    static final class Copied {
        final String name;
        final File dir, entry;
        final Extensions.Manifest manifest;
        Copied(String name, File dir, File entry, Extensions.Manifest manifest) {
            this.name = name; this.dir = dir; this.entry = entry; this.manifest = manifest;
        }
    }

    final File dir;
    final ArrayList<Copied> copied = new ArrayList<>();
    final ArrayList<String> notices = new ArrayList<>();

    private ExtensionCopies(File dir) { this.dir = dir; }

    // The decrypted settings live only in this per-session copy tree and are deleted with it.
    File settingsFile() { return new File(dir, ".extension-settings.json"); }

    // Call off the UI thread. An extension that cannot be copied is left out with a notice.
    static ExtensionCopies make(List<ExtensionLibrary.Runtime> sources, File dir) {
        ExtensionCopies out = new ExtensionCopies(dir);
        if (sources == null) return out;
        for (ExtensionLibrary.Runtime source : sources) {
            String name = source.name == null ? "extension" : source.name;
            File to = new File(dir, name);
            try {
                Skills.copyTree(source.sourceDir, to);
                File entry = new File(to, Extensions.ENTRY);
                if (!Skills.isRegularFile(entry))
                    throw new IOException("index.js is missing.");
                Extensions.Manifest manifest = Extensions.inspect(to);
                if (source.digest == null || source.digest.isEmpty()
                        || !source.digest.equals(Extensions.treeDigest(to)))
                    throw new IOException("The copied files did not match the approved version.");
                out.copied.add(new Copied(name, to, entry, manifest));
            } catch (IOException | RuntimeException e) {
                out.notices.add("Extension " + McpServers.clean(name)
                    + " failed to load, so this session starts without it: it could not be copied.");
            }
        }
        return out;
    }

    // {name, entry, tools:[{name, description}]} for AGENTLAB_EXTENSIONS.
    String entriesJson() {
        StringBuilder b = new StringBuilder("[");
        boolean first = true;
        for (Copied c : copied) {
            if (!first) b.append(',');
            first = false;
            b.append("{\"name\":");
            Grants.quote(b, c.name);
            b.append(",\"entry\":");
            Grants.quote(b, c.entry.getAbsolutePath());
            b.append(",\"tools\":[");
            boolean firstTool = true;
            for (Extensions.Tool tool : c.manifest.tools) {
                if (!firstTool) b.append(',');
                firstTool = false;
                b.append("{\"name\":");
                Grants.quote(b, tool.name);
                b.append(",\"description\":");
                Grants.quote(b, tool.description);
                b.append('}');
            }
            b.append("]}");
        }
        return b.append(']').toString();
    }

    void delete() {
        try { Quarantine.deleteTree(dir); } catch (IOException ignored) {}
    }
}
