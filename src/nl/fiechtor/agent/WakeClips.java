package nl.fiechtor.agent;

import java.io.*;
import java.util.*;

// Recordings the owner collects to improve waking. Off by default. Listening audio is only
// held in memory (Recent); a clip is written when a wake word matched or the owner reports a
// missed one, or, with Save all speech on, for each stretch of speech (Segmenter). A clip's time, origin and label are its file name. Pure Java.
final class WakeClips {
    static final int MAX_CLIPS = 500, SECONDS = 10, RATE = AudioFeatures.SAMPLE_RATE;
    static final String WOKE = "woke", MISSED = "missed", HEARD = "heard";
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

    boolean savesAllSpeech() { return new File(dir, "all-speech").isFile(); }

    void setSavesAllSpeech(boolean on) throws IOException {
        File flag = new File(dir, "all-speech");
        if (!on) { flag.delete(); return; }
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create the clip folder");
        if (!flag.isFile() && !flag.createNewFile()) throw new IOException("Cannot turn on saving");
    }

    // Too little speech, too quiet or clipped audio teaches nothing.
    static boolean usable(short[] pcm, int voicedMs) {
        if (pcm == null || voicedMs < 300) return false;
        int peak = 0, clipped = 0;
        for (short s : pcm) {
            int level = Math.abs((int) s);
            if (level > peak) peak = level;
            if (level >= 32000) clipped++;
        }
        return peak >= 328 && clipped <= Math.max(20, pcm.length / 100);
    }

    short[] read(Clip clip) throws IOException {
        synchronized (LOCK) {
            long bytes = clip.file.length() - 44;
            if (bytes < 0 || bytes > 4L * RATE * SECONDS) throw new IOException("Not a saved clip");
            short[] pcm = new short[(int) (bytes / 2)];
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(clip.file)))) {
                in.readFully(new byte[44]);
                for (int i = 0; i < pcm.length; i++) pcm[i] = Short.reverseBytes(in.readShort());
            }
            return pcm;
        }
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

    // Unlabelled overheard speech goes first, then other unlabelled clips, oldest first;
    // labelled ones are the owner's work.
    private void trim() {
        List<Clip> clips = list();
        int extra = clips.size() - MAX_CLIPS;
        for (int pass = 0; pass < 3; pass++)
            for (int i = clips.size() - 1; i > 0 && extra > 0; i--) {
                Clip clip = clips.get(i);
                if (pass < 2 && !UNLABELLED.equals(clip.label)) continue;
                if (pass == 0 && !HEARD.equals(clip.origin)) continue;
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

    // Cuts a stream into one clip per stretch of speech, at most eight seconds long.
    static final class Segmenter {
        interface Detector { boolean speech(float[] frame); }
        interface Out { void clip(short[] pcm); }
        static final int MAX_FRAMES = 8 * RATE / SpeechTake.FRAME;
        private final Detector detector;
        private final Out out;
        private final float[] frame = new float[SpeechTake.FRAME];
        private short[] current = new short[SpeechTake.FRAME];
        private final ArrayList<short[]> frames = new ArrayList<>();
        private SpeechTake take;
        private int filled, quiet;

        Segmenter(Detector detector, Out out) { this.detector = detector; this.out = out; }

        void accept(short[] pcm, int offset, int count) {
            for (int i = offset; i < offset + count; i++) {
                current[filled] = pcm[i];
                frame[filled] = pcm[i] / 32768f;
                if (++filled < current.length) continue;
                filled = 0;
                frame(current, detector.speech(frame));
                current = new short[SpeechTake.FRAME];
            }
        }

        private void frame(short[] samples, boolean speech) {
            frames.add(samples);
            quiet = speech ? 0 : quiet + 1;
            if (take == null) {
                if (!speech) {
                    // A little audio from before the speech starts is kept.
                    if (frames.size() > SpeechTake.LEAD_FRAMES) frames.remove(0);
                    return;
                }
                take = new SpeechTake();
                for (int i = 1; i < frames.size(); i++) take.accept(false);
            }
            boolean ended = take.accept(speech);
            if (ended || frames.size() >= MAX_FRAMES) finish();
            else if (!take.heard() && quiet >= SpeechTake.END_SILENCE_FRAMES) reset();
        }

        private void finish() {
            short[] all = new short[frames.size() * SpeechTake.FRAME];
            for (int i = 0; i < frames.size(); i++)
                System.arraycopy(frames.get(i), 0, all, i * SpeechTake.FRAME, SpeechTake.FRAME);
            int[] bounds = take.bounds(all.length);
            if (bounds != null) {
                short[] clip = Arrays.copyOfRange(all, bounds[0], bounds[1]);
                if (usable(clip, take.voicedMs())) out.clip(clip);
            }
            reset();
        }

        private void reset() { take = null; frames.clear(); quiet = 0; }
    }

    // Passes a source through and remembers what was read.
    static final class Tee implements WakeAudioSource {
        private final WakeAudioSource source;
        private final Recent recent;
        private final Segmenter segmenter;
        Tee(WakeAudioSource source, Recent recent) { this(source, recent, null); }
        Tee(WakeAudioSource source, Recent recent, Segmenter segmenter) {
            this.source = source; this.recent = recent; this.segmenter = segmenter;
        }
        @Override public int read(short[] pcm, int offset, int count) throws IOException {
            int n = source.read(pcm, offset, count);
            if (n > 0) {
                recent.append(pcm, offset, n);
                if (segmenter != null) segmenter.accept(pcm, offset, n);
            }
            return n;
        }
        @Override public boolean microphone() { return source.microphone(); }
        @Override public void cancel() { source.cancel(); }
        @Override public void close() { source.close(); }
    }
}
