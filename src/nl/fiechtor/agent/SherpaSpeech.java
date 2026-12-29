package nl.fiechtor.agent;

import android.os.Build;
import com.k2fsa.sherpa.onnx.*;
import java.io.File;

// Shared sherpa-onnx streaming recognition setup for voice turns and fed-audio hand-overs.
final class SherpaSpeech {
    private SherpaSpeech() {}

    static boolean supported() {
        String[] abis = Build.SUPPORTED_ABIS;
        if (abis == null) return false;
        for (String abi : abis) if ("arm64-v8a".equals(abi)) return true;
        return false;
    }

    static OnlineRecognizer create(File dir) {
        OnlineTransducerModelConfig transducer = new OnlineTransducerModelConfig();
        transducer.setEncoder(new File(dir, "encoder.onnx").getAbsolutePath());
        transducer.setDecoder(new File(dir, "decoder.onnx").getAbsolutePath());
        transducer.setJoiner(new File(dir, "joiner.onnx").getAbsolutePath());
        OnlineModelConfig model = new OnlineModelConfig();
        model.setTransducer(transducer);
        model.setTokens(new File(dir, "tokens.txt").getAbsolutePath());
        model.setNumThreads(1);
        model.setProvider("cpu");
        // Kroko-ASR models are zipformer2 (their metadata is "streaming zipformer2r").
        model.setModelType("zipformer2");
        FeatureConfig features = new FeatureConfig();
        features.setSampleRate(AudioFeatures.SAMPLE_RATE);
        features.setFeatureDim(80);
        EndpointConfig endpoint = new EndpointConfig();
        // Wait for first speech like Android does, end an utterance soon after a pause, and
        // cap one utterance so a monologue still returns a result.
        endpoint.setRule1(new EndpointRule(false, 5.0f, 0.0f));
        endpoint.setRule2(new EndpointRule(true, 1.2f, 0.0f));
        endpoint.setRule3(new EndpointRule(false, 0.0f, 20.0f));
        OnlineRecognizerConfig config = new OnlineRecognizerConfig();
        config.setFeatConfig(features);
        config.setModelConfig(model);
        config.setEndpointConfig(endpoint);
        config.setEnableEndpoint(true);
        config.setDecodingMethod("greedy_search");
        return new OnlineRecognizer(null, config);
    }

    static String feed(OnlineRecognizer recognizer, OnlineStream stream, short[] pcm, int offset, int count) {
        float[] samples = new float[count];
        for (int i = 0; i < count; i++) samples[i] = pcm[offset + i] / 32768f;
        stream.acceptWaveform(samples, AudioFeatures.SAMPLE_RATE);
        while (recognizer.isReady(stream)) recognizer.decode(stream);
        return text(recognizer, stream);
    }

    // Feed enough trailing silence for the model's last full chunk to decode the final words.
    // Kroko's encoder has a 141-frame (1.41 s) chunk, larger than the 0.66-0.8 s padding in the
    // generic sherpa-onnx examples, so use 1.6 s.
    static final int TAIL_PADDING_MS = 1600;

    static String finish(OnlineRecognizer recognizer, OnlineStream stream) {
        float[] padding = new float[AudioFeatures.SAMPLE_RATE * TAIL_PADDING_MS / 1000];
        stream.acceptWaveform(padding, AudioFeatures.SAMPLE_RATE);
        while (recognizer.isReady(stream)) recognizer.decode(stream);
        stream.inputFinished();
        while (recognizer.isReady(stream)) recognizer.decode(stream);
        return text(recognizer, stream);
    }

    private static String text(OnlineRecognizer recognizer, OnlineStream stream) {
        String result = recognizer.getResult(stream).getText();
        return result == null ? "" : result.trim();
    }
}
