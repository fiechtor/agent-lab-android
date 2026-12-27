package nl.fiechtor.agent;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.res.AssetManager;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

// Copies the wake engine models from APK assets into files. The package update time and
// version are part of each copied file's mark, so an app update with a changed model
// always replaces the old copy.
final class ModelFiles {
    static final String[] MODELS = {
        "decoder-epoch-13-avg-2-chunk-16-left-64.onnx",
        "encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx",
        "joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx",
        "tokens.txt", "silero_vad.onnx", "speaker_embedding.onnx"
    };
    private static final String STAMP = ".stamp";

    private ModelFiles() {}

    static File dir(Context context) throws IOException {
        File dir = new File(context.getApplicationContext().getFilesDir(), "models");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create model directory");
        return dir;
    }

    private static String packageKey(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return info.getLongVersionCode() + ":" + info.lastUpdateTime;
        } catch (Exception e) {
            return "0:0";
        }
    }

    private static LinkedHashMap<String,String> readStamp(File file) {
        LinkedHashMap<String,String> map = new LinkedHashMap<>();
        if (!file.isFile()) return map;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                map.put(line.substring(0, tab), line.substring(tab + 1));
            }
        } catch (IOException ignored) {}
        return map;
    }

    private static void writeStamp(File file, Map<String,String> marks) {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            for (Map.Entry<String,String> e : marks.entrySet()) w.write(e.getKey() + "\t" + e.getValue() + "\n");
        } catch (IOException e) {
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(file)) {
            file.delete();
            tmp.renameTo(file);
        }
    }

    static synchronized File copy(Context context, String name) throws IOException {
        File dir = dir(context);
        File out = new File(dir, name);
        File stampFile = new File(dir, STAMP);
        String pkg = packageKey(context);
        Map<String,String> marks = readStamp(stampFile);
        String mark = marks.get(name);
        if (mark != null && mark.startsWith(pkg + ":") && out.isFile() && out.length() > 0) return out;
        AssetManager assets = context.getAssets();
        File tmp = new File(dir, name + ".tmp");
        long length = 0;
        try (InputStream in = assets.open("model/" + name); OutputStream os = new FileOutputStream(tmp)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) > 0) {
                os.write(buffer, 0, n);
                length += n;
            }
        } catch (IOException e) {
            tmp.delete();
            throw new IOException("Cannot install model " + name + ": " + e.getMessage());
        }
        if (length <= 0) {
            tmp.delete();
            throw new IOException("Empty model " + name);
        }
        if (!tmp.renameTo(out)) {
            out.delete();
            if (!tmp.renameTo(out)) {
                tmp.delete();
                throw new IOException("Cannot replace model " + name);
            }
        }
        marks.put(name, pkg + ":" + length);
        writeStamp(stampFile, marks);
        return out;
    }

    static void ensure(Context context) throws IOException {
        dir(context);
        for (String name : MODELS) copy(context, name);
    }

    static Map<String,String> dictionary(Context context) throws IOException {
        Map<String,String> map = new HashMap<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(context.getAssets().open("model/en.phone"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                int space = line.indexOf(' ');
                if (space > 0) map.putIfAbsent(line.substring(0, space), line.substring(space + 1).trim());
            }
        }
        map.put("NABU", "N AA1 B UW0");
        map.put("ANDRO", "AE1 N D R OW0");
        map.put("CHATGPT", "CH AE1 T JH IY1 P IY1 T IY1");
        map.put("OK", "OW2 K EY1");
        map.put("UH", "AH1");
        map.put("UM", "AH1 M");
        return map;
    }
}
