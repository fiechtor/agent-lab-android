package nl.fiechtor.agent;

import java.io.*;
import java.util.*;

// Recordings the owner collects to improve waking. Off by default. Listening audio is only
// held in memory (Recent); a clip is written when a wake word matched or the owner reports a
// missed one. A clip's time, origin and label are its file name. Pure Java.
final class WakeClips {
    static final int MAX_CLIPS = 200, SECONDS = 10, RATE = AudioFeatures.SAMPLE_RATE;
    static final String WOKE = "woke", MISSED = "missed";
    static final String UNLABELLED = "new", ME = "me", OTHER = "other", NO = "no";
    private static final Object LOCK = new Object();
    private final File dir;

    WakeClips(File filesDir) { dir = new File(filesDir, "wake-clips"); }

    static final class Clip {
        final File file;
        final long time;
        final String origin, label;
        Clip(File file, long time, String origin, String label) {
            this.file = file; this.time = time; this.origin = origin; this.label = label;
        }
    }

    boolean enabled() { return new File(dir, "enabled").isFile(); }

    void setEnabled(boolean on) throws IOException {
        File flag = new File(dir, "enabled");
        if (!on) { flag.delete(); return; }
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create the clip folder");
        if (!flag.isFile() && !flag.createNewFile()) throw new IOException("Cannot turn on saving");
    }

    // What a clip can be labelled as; wake tells training whether the wake word is in it.
    static final class Label {
        final String id, name;
        final boolean wake;
        Label(String id, String name, boolean wake) { this.id = id; this.name = name; this.wake = wake; }
    }

    // The built-in labels, then the owner's own.
    List<Label> labels() {
        ArrayList<Label> out = new ArrayList<>();
        out.add(new Label(ME, "Me saying it", true));
        out.add(new Label(OTHER, "Someone else saying it", true));
        out.add(new Label(NO, "Not the wake word", false));
        out.addAll(custom());
        return out;
    }

    List<Label> custom() {
        ArrayList<Label> out = new ArrayList<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(new File(dir, "labels")), "UTF-8"))) {
            for (String line; (line = in.readLine()) != null; ) {
                String[] parts = line.split("\t");
                if (parts.length == 3) out.add(new Label(parts[0], parts[2], "yes".equals(parts[1])));
            }
        } catch (IOException ignored) {}
        return out;
    }

    // Returns why the label cannot be added, or null once it is.
    String addLabel(String name, boolean wake, long time) throws IOException {
        String clean = name == null ? "" : name.replaceAll("\\s+", " ").trim();
        if (clean.isEmpty()) return "Give the label a name.";
        if (clean.length() > 40) return "Keep the name under 40 characters.";
        synchronized (LOCK) {
            for (Label label : labels()) if (label.name.equalsIgnoreCase(clean)) return "That label already exists.";
            List<Label> all = custom();
            all.add(new Label("c" + time, clean, wake));
            writeLabels(new File(dir, "labels"), all);
            return null;
        }
    }

    // Clips with a removed label count as unlabelled again.
    void removeLabel(String id) throws IOException {
        synchronized (LOCK) {
            List<Label> kept = new ArrayList<>();
            for (Label label : custom()) if (!label.id.equals(id)) kept.add(label);
            writeLabels(new File(dir, "labels"), kept);
            for (Clip clip : list()) if (clip.label.equals(id)) label(clip, UNLABELLED);
        }
    }

    private void writeLabels(File file, List<Label> labels) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create the clip folder");
        try (Writer out = new OutputStreamWriter(new FileOutputStream(file), "UTF-8")) {
            for (Label label : labels) out.write(label.id + "\t" + (label.wake ? "yes" : "no") + "\t" + label.name + "\n");
        }
    }

    String labelText(String id) {
        for (Label label : labels()) if (label.id.equals(id)) return label.name;
        return "Not labelled";
    }

    // Newest first.
    List<Clip> list() {
        ArrayList<Clip> out = new ArrayList<>();
        File[] files = dir.listFiles();
        if (files == null) return out;
        for (File file : files) {
            String name = file.getName();
            if (!name.endsWith(".wav")) continue;
            String[] parts = name.substring(0, name.length() - 4).split("-");
            if (parts.length != 3) continue;
            try { out.add(new Clip(file, Long.parseLong(parts[0]), parts[1], parts[2])); }
            catch (NumberFormatException ignored) {}
        }
        Collections.sort(out, (a, b) -> Long.compare(b.time, a.time));
        return out;
    }

    // Saves nothing and returns null when saving is off or there is no audio.
    File save(short[] pcm, String origin, long time) throws IOException {
        synchronized (LOCK) {
            if (!enabled() || pcm == null || pcm.length == 0) return null;
            File out = new File(dir, time + "-" + origin + "-" + UNLABELLED + ".wav");
            File tmp = new File(dir, out.getName() + ".tmp");
            try (OutputStream stream = new BufferedOutputStream(new FileOutputStream(tmp))) { writeWav(stream, pcm); }
            if (!tmp.renameTo(out)) { tmp.delete(); throw new IOException("Cannot save the clip"); }
            trim();
            return out;
        }
    }

    // The oldest unlabelled clips go first; labelled ones are the owner's work.
    private void trim() {
        List<Clip> clips = list();
        int extra = clips.size() - MAX_CLIPS;
        for (int pass = 0; pass < 2; pass++)
            for (int i = clips.size() - 1; i > 0 && extra > 0; i--) {
                Clip clip = clips.get(i);
                if (pass == 0 && !UNLABELLED.equals(clip.label)) continue;
                if (clip.file.delete()) extra--;
            }
    }

    boolean label(Clip clip, String label) {
        synchronized (LOCK) {
            return clip.file.renameTo(new File(dir, clip.time + "-" + clip.origin + "-" + label + ".wav"));
        }
    }

    boolean delete(Clip clip) { synchronized (LOCK) { return clip.file.delete(); } }

    void deleteAll() { synchronized (LOCK) { for (Clip clip : list()) clip.file.delete(); } }

    int export(File to) throws IOException {
        synchronized (LOCK) {
            if (!to.isDirectory() && !to.mkdirs()) throw new IOException("Cannot create " + to);
            int count = 0;
            for (Clip clip : list()) {
                try (InputStream in = new FileInputStream(clip.file);
                        OutputStream out = new FileOutputStream(new File(to, clip.file.getName()))) {
                    byte[] buffer = new byte[65536];
                    for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
                }
                count++;
            }
            // What each label in the file names stands for.
            writeLabels(new File(to, "labels.tsv"), labels());
            return count;
        }
    }

    static void writeWav(OutputStream out, short[] pcm) throws IOException {
        int data = pcm.length * 2;
        DataOutputStream o = new DataOutputStream(out);
        o.writeBytes("RIFF"); o.writeInt(Integer.reverseBytes(36 + data)); o.writeBytes("WAVEfmt ");
        o.writeInt(Integer.reverseBytes(16));
        o.writeShort(Short.reverseBytes((short) 1)); o.writeShort(Short.reverseBytes((short) 1));
        o.writeInt(Integer.reverseBytes(RATE)); o.writeInt(Integer.reverseBytes(RATE * 2));
        o.writeShort(Short.reverseBytes((short) 2)); o.writeShort(Short.reverseBytes((short) 16));
        o.writeBytes("data"); o.writeInt(Integer.reverseBytes(data));
        for (short s : pcm) o.writeShort(Short.reverseBytes(s));
        o.flush();
    }

    // The last seconds of listening audio, in memory only.
    static final class Recent {
        private final AudioHistory history = new AudioHistory(RATE * SECONDS);
        synchronized void append(short[] pcm, int offset, int count) { history.append(pcm, offset, count); }
        synchronized short[] snapshot() { return history.snapshot(); }
        synchronized void clear() { history.clear(); }
    }

    // Passes a source through and remembers what was read.
    static final class Tee implements WakeAudioSource {
        private final WakeAudioSource source;
        private final Recent recent;
        Tee(WakeAudioSource source, Recent recent) { this.source = source; this.recent = recent; }
        @Override public int read(short[] pcm, int offset, int count) throws IOException {
            int n = source.read(pcm, offset, count);
            if (n > 0) recent.append(pcm, offset, n);
            return n;
        }
        @Override public boolean microphone() { return source.microphone(); }
        @Override public void cancel() { source.cancel(); }
        @Override public void close() { source.close(); }
    }
}
