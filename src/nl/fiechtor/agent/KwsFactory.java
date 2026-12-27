package nl.fiechtor.agent;

import com.k2fsa.sherpa.onnx.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

// Shared construction of the local sherpa-onnx keyword spotter and Silero VAD from the
// already copied model directory.
final class KwsFactory {
    private KwsFactory() {}

    static float threshold(int sensitivity) {
        return sensitivity == 1 ? 0.15f : sensitivity == 2 ? 0.4f : 0.25f;
    }
    static float score(int sensitivity) {
        return sensitivity == 1 ? 2.0f : sensitivity == 2 ? 1.0f : 1.5f;
    }

    static KeywordSpotter create(File dir, String keywords, int sensitivity) throws Exception {
        File tokens = new File(dir, "tokens.txt");
        // Every spotter gets its own keyword file so evaluation and the wake service cannot race
        // on a shared keywords.txt. The file is unique even if the native constructor keeps it.
        File keyFile = File.createTempFile("keywords-", ".txt", dir);
        try {
            try (FileOutputStream out = new FileOutputStream(keyFile)) {
                out.write(keywords.getBytes(StandardCharsets.UTF_8));
            }
            OnlineModelConfig model = new OnlineModelConfig();
            OnlineTransducerModelConfig transducer = new OnlineTransducerModelConfig();
            transducer.setEncoder(new File(dir, "encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx").getAbsolutePath());
            transducer.setDecoder(new File(dir, "decoder-epoch-13-avg-2-chunk-16-left-64.onnx").getAbsolutePath());
            transducer.setJoiner(new File(dir, "joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx").getAbsolutePath());
            model.setTransducer(transducer);
            model.setTokens(tokens.getAbsolutePath());
            model.setNumThreads(1);
            model.setProvider("cpu");
            KeywordSpotterConfig conf = new KeywordSpotterConfig();
            conf.setModelConfig(model);
            conf.setKeywordsFile(keyFile.getAbsolutePath());
            conf.setKeywordsThreshold(threshold(sensitivity));
            conf.setKeywordsScore(score(sensitivity));
            conf.setNumTrailingBlanks(2);
            return new KeywordSpotter(null, conf);
        } finally {
            if (!keyFile.delete()) keyFile.deleteOnExit();
        }
    }

    static Vad createVad(File dir) throws Exception {
        SileroVadModelConfig silero = new SileroVadModelConfig();
        silero.setModel(new File(dir, "silero_vad.onnx").getAbsolutePath());
        silero.setWindowSize(SpeechGate.FRAME);
        silero.setThreshold(0.5f);
        VadModelConfig config = new VadModelConfig();
        config.setSileroVadModelConfig(silero);
        config.setNumThreads(1);
        config.setSampleRate(AudioFeatures.SAMPLE_RATE);
        config.setProvider("cpu");
        return new Vad(null, config);
    }
}
