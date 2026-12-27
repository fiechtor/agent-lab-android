package nl.fiechtor.agent;

import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor;
import java.io.File;

// Candidate-only owner verification. Short excerpts fail closed with a reason.
final class SpeakerVerifier {
    static final int MIN_SPEECH_MS = SpeakerFacts.MIN_SPEECH_MS;

    static final class Result {
        final boolean accepted;
        final float similarity;
        final int speechMs;
        final float threshold;
        final String reason;
        Result(boolean accepted, float similarity, int speechMs, float threshold, String reason) {
            this.accepted = accepted; this.similarity = similarity; this.speechMs = speechMs;
            this.threshold = threshold; this.reason = reason;
        }
    }

    private final SpeakerEmbeddingExtractor extractor;
    private final SpeakerProfile profile;

    private SpeakerVerifier(SpeakerEmbeddingExtractor extractor, SpeakerProfile profile) {
        this.extractor = extractor; this.profile = profile;
    }

    static SpeakerVerifier create(File dir, SpeakerProfile profile) throws Exception {
        if (profile == null || !profile.ready()) throw new IllegalArgumentException("Speaker profile incomplete");
        SpeakerEmbeddingExtractor extractor = SpeakerModel.create(dir);
        if (extractor.dim() != profile.dim) {
            extractor.release();
            throw new IllegalArgumentException("Speaker profile dimension mismatch");
        }
        return new SpeakerVerifier(extractor, profile);
    }

    Result verify(short[] pcm) {
        int speechMs = AudioFeatures.activeDurationMs(pcm);
        if (speechMs <= 0) return new Result(false, Float.NaN, 0, profile.threshold, "no speech in candidate");
        if (speechMs < MIN_SPEECH_MS)
            return new Result(false, Float.NaN, speechMs, profile.threshold,
                "insufficient speech (" + speechMs + " ms < " + MIN_SPEECH_MS + " ms)");
        try {
            float[] embedding = SpeakerModel.embed(extractor, pcm);
            if (embedding == null || embedding.length != profile.dim)
                return new Result(false, Float.NaN, speechMs, profile.threshold, "embedding unavailable");
            float similarity = profile.similarityTo(embedding);
            if (!Float.isFinite(similarity))
                return new Result(false, Float.NaN, speechMs, profile.threshold, "similarity unavailable");
            boolean accepted = similarity >= profile.threshold;
            return new Result(accepted, similarity, speechMs, profile.threshold,
                accepted ? "matched" : "similarity below threshold");
        } catch (Throwable e) {
            return new Result(false, Float.NaN, speechMs, profile.threshold, "speaker extraction failed");
        }
    }

    void release() {
        try { extractor.release(); } catch (Throwable ignored) {}
    }
}
