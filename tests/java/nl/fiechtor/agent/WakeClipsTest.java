package nl.fiechtor.agent;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

public class WakeClipsTest {
    static int checks;
    static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("clips").toFile();
        WakeClips clips = new WakeClips(root);
        check(!clips.enabled() && clips.save(new short[10], WakeClips.WOKE, 1) == null, "off by default");
        check(clips.list().isEmpty(), "nothing is written while off");
        clips.setEnabled(true);
        check(clips.save(new short[0], WakeClips.WOKE, 1) == null, "empty audio is not saved");

        File first = clips.save(new short[]{1, -2, 3}, WakeClips.WOKE, 1);
        check(first.length() == 44 + 6, "wav size");
        short[] back = WavAudioSourceReader.read(first);
        check(back.length == 3 && back[1] == -2, "the wav reads back");

        clips.save(new short[]{4}, WakeClips.MISSED, 2);
        List<WakeClips.Clip> list = clips.list();
        check(list.size() == 2 && list.get(0).time == 2 && list.get(0).origin.equals(WakeClips.MISSED), "newest first");
        check(clips.label(list.get(1), WakeClips.ME), "labelled");
        check(clips.list().get(1).label.equals(WakeClips.ME), "the label persists");

        for (int i = 0; i < WakeClips.MAX_CLIPS; i++) clips.save(new short[]{5}, WakeClips.WOKE, 10 + i);
        list = clips.list();
        check(list.size() == WakeClips.MAX_CLIPS, "capped");
        check(list.get(list.size() - 1).label.equals(WakeClips.ME), "labelled clips outlive unlabelled ones");

        check(clips.addLabel("  TV\t", false, 9000) == null, "own label added");
        check(clips.addLabel("tv", true, 9001) != null && clips.addLabel(" ", true, 9002) != null, "duplicate and blank refused");
        check(clips.labels().size() == 4 && !clips.labels().get(3).wake && clips.labelText("c9000").equals("TV"), "label kept");
        clips.label(clips.list().get(0), "c9000");
        check(clips.list().get(0).label.equals("c9000"), "a clip takes it");
        clips.removeLabel("c9000");
        check(clips.list().get(0).label.equals(WakeClips.UNLABELLED) && clips.labels().size() == 3, "removing unlabels its clips");

        File out = new File(root, "export");
        check(clips.export(out) == WakeClips.MAX_CLIPS && out.list().length == WakeClips.MAX_CLIPS + 1, "exported with the label names");
        clips.delete(clips.list().get(0));
        check(clips.list().size() == WakeClips.MAX_CLIPS - 1, "deleted one");
        clips.deleteAll();
        check(clips.list().isEmpty() && clips.enabled(), "deleting clips keeps the setting");
        clips.setEnabled(false);
        check(!clips.enabled(), "turned off");

        WakeClips.Recent recent = new WakeClips.Recent();
        WakeClips.Tee tee = new WakeClips.Tee(new WakeAudioSource() {
            public int read(short[] pcm, int offset, int count) { pcm[offset] = 7; return 1; }
            public void close() {}
        }, recent);
        tee.read(new short[4], 2, 2);
        check(recent.snapshot().length == 1 && recent.snapshot()[0] == 7, "what is read is remembered");
        recent.append(new short[WakeClips.RATE * WakeClips.SECONDS + 5], 0, WakeClips.RATE * WakeClips.SECONDS + 5);
        check(recent.snapshot().length == WakeClips.RATE * WakeClips.SECONDS, "memory is bounded");
        System.out.println("WakeClipsTest: " + checks + " checks passed.");
    }
}

// Reads the plain PCM WAV written above.
final class WavAudioSourceReader {
    static short[] read(File file) throws Exception {
        WavAudioSource source = new WavAudioSource(file);
        short[] buffer = new short[64];
        int total = 0, n;
        while (total < buffer.length && (n = source.read(buffer, total, buffer.length - total)) >= 0) total += n;
        source.close();
        return java.util.Arrays.copyOf(buffer, total);
    }
}
