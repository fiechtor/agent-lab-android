package nl.fiechtor.agent;

import com.k2fsa.sherpa.onnx.*;
import java.io.File;

// Wrapper around sherpa-onnx's offline speaker embedding extractor.
final class SpeakerModel {
    private SpeakerModel() {}

    static SpeakerEmbeddingExtractor create(File dir) throws Exception {
        File model = new File(dir, "speaker_embedding.onnx");
        SpeakerEmbeddingExtractorConfig config = new SpeakerEmbeddingExtractorConfig(model.getAbsolutePath(), 1, false, "cpu");
        SpeakerEmbeddingExtractor extractor = new SpeakerEmbeddingExtractor(null, config);
        if (extractor.dim() <= 0) {
            extractor.release();
            throw new IllegalStateException("Invalid speaker embedding model");
        }
        return extractor;
    }

    static float[] embed(SpeakerEmbeddingExtractor extractor, short[] pcm) {
        if (extractor == null || pcm == null) return null;
        int[] bounds = AudioFeatures.activeBounds(pcm);
        if (bounds == null) return null;
        int start = bounds[0], end = bounds[1], len = end - start;
        if (len <= 0) return null;
        float[] samples = new float[len];
        for (int i = 0; i < len; i++) samples[i] = pcm[start + i] / 32768f;
        OnlineStream stream = extractor.createStream();
        try {
            stream.acceptWaveform(samples, AudioFeatures.SAMPLE_RATE);
            stream.inputFinished();
            if (!extractor.isReady(stream)) return null;
            float[] embedding = extractor.compute(stream);
            if (embedding == null || embedding.length == 0) return null;
            return SpeakerProfile.normalize(embedding);
        } finally {
            stream.release();
        }
    }
}
