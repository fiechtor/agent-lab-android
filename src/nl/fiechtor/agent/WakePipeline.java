package nl.fiechtor.agent;

import com.k2fsa.sherpa.onnx.*;
import java.io.File;
import java.io.IOException;
import java.util.*;

// Wires the real local models together: KWS, optional VAD, personalisation/template
// fallback, speaker policy and one-breath hand-over. No Service or Activity dependencies;
// the microphone and WAV files are both just WakeAudioSources.
final class WakePipeline {
    interface LockedState { boolean isLocked(); }

    static final class Result {
        WakeStore.WakeWord word;
        String command;
        SpeakerFacts.Fact speaker = SpeakerFacts.Fact.NOT_TRAINED;
        boolean templateFallback;
        Double inferenceMs;
        String handoverPath = "none";
        boolean fallback;
        boolean lockedAtDetection;
        boolean cancelled;
        boolean microphoneFailure;
        boolean healthy;
        boolean resumed;
        String error;

        boolean matched() { return word != null; }
    }

    private static final int SETTLE_MS = 150;
    private static final long RESULT_WAIT_MS = 1500L;
    private static final int TEMPLATE_NONE = -1, TEMPLATE_SPEAKER_REJECTED = -2;

    private final File modelDir;
    private final WakeAudioSource source;
    private final WakeStore store;
    private final List<WakeStore.WakeWord> words;
    private final WakeStore.Settings settings;
    private final Map<String,String> dictionary;
    private final WakeSpeech.Factory speech;
    private final LockedState locked;
    private final boolean resumed;
    private final String language;
    private volatile boolean cancelled;

    private final Object speechLock = new Object();
    private String speechResult, speechPartial, speechError;
    private boolean speechEnded;

    WakePipeline(File modelDir, WakeAudioSource source, WakeStore store,
            List<WakeStore.WakeWord> words, WakeStore.Settings settings,
            Map<String,String> dictionary, WakeSpeech.Factory speech,
            LockedState locked, boolean resumed, String language) {
        this.modelDir = modelDir;
        this.source = source;
        this.store = store;
        this.words = new ArrayList<>();
        if (words != null) for (WakeStore.WakeWord w : words) if (w != null) this.words.add(w.copy());
        this.settings = settings == null ? new WakeStore.Settings() : settings.copy();
        this.dictionary = dictionary;
        this.speech = speech;
        this.locked = locked;
        this.resumed = resumed;
        this.language = language == null || language.isEmpty() ? Voice.DEFAULT_LANGUAGE : language;
    }

    void cancel() {
        cancelled = true;
        synchronized (speechLock) { speechLock.notifyAll(); }
        try { source.cancel(); } catch (RuntimeException ignored) {}
    }

    private static long nowMs() { return System.nanoTime() / 1000000L; }

    private static String message(Throwable e, String fallback) {
        return e == null || e.getMessage() == null ? fallback : e.getMessage();
    }

    static int routeIndex(String key) {
        try {
            String[] parts = key.split("_");
            if (parts.length == 3 && "ROUTE".equals(parts[0])) return Integer.parseInt(parts[1]);
        } catch (RuntimeException ignored) {}
        return -1;
    }

    static int aliasIndex(String key) {
        try {
            String[] parts = key.split("_");
            if (parts.length == 3 && "ROUTE".equals(parts[0]) && parts[2].startsWith("A"))
                return Integer.parseInt(parts[2].substring(1));
        } catch (RuntimeException ignored) {}
        return 0;
    }

    private static short[] historySnapshot(short[] ring, int pos, long total) {
        int size = (int) Math.min(total, ring.length);
        short[] out = new short[size];
        int start = (pos - size + ring.length) % ring.length;
        for (int i = 0; i < size; i++) out[i] = ring[(start + i) % ring.length];
        return out;
    }

    private String aliasFor(WakeStore.WakeWord word, String key) {
        try {
            List<String> expanded = KeywordPhrases.expand(word.phrase, word.variants, word.aliases);
            int index = aliasIndex(key);
            return index >= 0 && index < expanded.size() ? expanded.get(index) : word.phrase;
        } catch (RuntimeException e) {
            return word.phrase;
        }
    }

    private float keywordThreshold(WakeStore.WakeWord word, boolean personalized) {
        return personalized ? WakeStore.PERSONAL_CANDIDATE_THRESHOLD : KwsFactory.threshold(settings.sensitivity);
    }

    private void recordMatch(WakeStore.WakeWord word, String key, Double timing, boolean testMatch,
            boolean templateFallback, boolean personalized) {
        float threshold = keywordThreshold(word, personalized);
        String detail = ScoreText.match(testMatch, templateFallback, threshold, personalized);
        store.addDiagnostic("match", detail, word.phrase, aliasFor(word, key), timing, testMatch);
    }

    private boolean verifyCandidate(WakeStore.WakeWord word, short[] recent) {
        WakeStore.Personalization profile = store.personalization(word.id);
        if (profile == null || !profile.eligible()) return true;
        long start = System.nanoTime();
        try {
            WakeTemplate template = WakeTemplate.fromPcm(recent);
            WakeVerifier.Decision decision = WakeVerifier.verify(template, profile.positives, profile.negatives, profile.threshold);
            if (!decision.accepted) {
                // A one-breath command can begin before the KWS emits its phrase result, so the
                // history includes the command too. Try each speech segment with the same 80 ms
                // boundary padding used when templates are recorded.
                List<SpeakerSegments.Segment> segments = SpeakerSegments.segments(recent);
                for (SpeakerSegments.Segment segment : segments) {
                    try {
                        WakeTemplate candidate = WakeTemplate.fromPcm(paddedSegment(recent, segment.start, segment.end));
                        WakeVerifier.Decision segmentDecision = WakeVerifier.verify(candidate,
                            profile.positives, profile.negatives, profile.threshold);
                        if (segmentDecision.accepted) {
                            double ms = (System.nanoTime() - start) / 1000000.0;
                            store.addDiagnostic("personalization",
                                ScoreText.decision(segmentDecision) + " · " + String.format(Locale.US, "%.1f", ms) + " ms",
                                word.phrase, null, null);
                            return true;
                        }
                    } catch (IllegalArgumentException ignored) {}
                }
            }
            double ms = (System.nanoTime() - start) / 1000000.0;
            store.addDiagnostic("personalization",
                ScoreText.decision(decision) + " · " + String.format(Locale.US, "%.1f", ms) + " ms",
                word.phrase, null, null);
            return decision.accepted;
        } catch (IllegalArgumentException e) {
            double ms = (System.nanoTime() - start) / 1000000.0;
            store.addDiagnostic("personalization",
                "Rejected · " + e.getMessage() + " · " + String.format(Locale.US, "%.1f", ms) + " ms",
                word.phrase, null, null);
            return false;
        }
    }

    private static short[] paddedSegment(short[] pcm, int start, int end) {
        int len = Math.max(0, end - start), pad = 1280;
        short[] segment = new short[len + pad * 2];
        if (len > 0) System.arraycopy(pcm, start, segment, pad, len);
        return segment;
    }

    private boolean verifySpeakerAudio(SpeakerVerifier verifier, short[] pcm, String phrase) {
        List<SpeakerSegments.Segment> segments = SpeakerSegments.segments(pcm);
        if (segments.isEmpty()) {
            store.addDiagnostic("speaker", "Rejected · no usable speech segment", phrase, null, null);
            return false;
        }
        boolean all = true;
        for (SpeakerSegments.Segment segment : segments) {
            SpeakerVerifier.Result result = verifier.verify(paddedSegment(pcm, segment.start, segment.end));
            store.addDiagnostic("speaker", ScoreText.speaker(result.accepted, result.reason,
                result.similarity, result.threshold, result.speechMs), phrase, null, null);
            if (!result.accepted) all = false;
        }
        return all;
    }

    private boolean verifySpeaker(WakeStore.WakeWord word, short[] recent, SpeakerVerifier verifier) {
        if (word == null) return true;
        if (!word.ownerOnly()) return true;
        if (verifier == null) {
            store.addDiagnostic("speaker", "Rejected · owner profile or speaker model unavailable", word.phrase, null, null);
            return false;
        }
        return verifySpeakerAudio(verifier, recent, word.phrase);
    }

    private int templateCandidate(short[] recent, SpeakerVerifier verifier) {
        WakeTemplate candidate;
        try { candidate = WakeTemplate.fromPcm(recent); }
        catch (IllegalArgumentException e) { return TEMPLATE_NONE; }
        int best = -1;
        float bestRatio = Float.MAX_VALUE;
        WakeVerifier.Decision bestDecision = null;
        for (int i = 0; i < words.size(); i++) {
            WakeStore.WakeWord word = words.get(i);
            if (!word.personal || !store.personalizationEligible(word.id)) continue;
            WakeStore.Personalization profile = store.personalization(word.id);
            if (profile == null) continue;
            WakeVerifier.Decision decision = WakeVerifier.verify(candidate, profile.positives, profile.negatives, profile.threshold);
            if (!decision.accepted) continue;
            float ratio = decision.positiveDistance / Math.max(0.05f, profile.threshold);
            if (ratio < bestRatio) {
                bestRatio = ratio;
                best = i;
                bestDecision = decision;
            }
        }
        if (best < 0 || bestDecision == null) return TEMPLATE_NONE;
        WakeStore.WakeWord word = words.get(best);
        if (!verifySpeaker(word, recent, verifier)) return TEMPLATE_SPEAKER_REJECTED;
        store.addDiagnostic("personalization",
            ScoreText.templateFallback(bestDecision.positiveDistance, bestDecision.threshold),
            word.phrase, null, null);
        return best;
    }

    private SpeakerFacts.Fact commandFact(boolean hasProfile, SpeakerProfile profile, boolean profileReady,
            boolean modelAvailable, SpeakerVerifier verifier, short[] wakeAudio, boolean wakeVerified,
            long boundaryAbs, boolean lockedAtDetection, short[] commandAudio) {
        if (!hasProfile) return SpeakerFacts.Fact.NOT_TRAINED;
        if (SpeakerFacts.unknownBoundaryRejectsLocked(hasProfile, lockedAtDetection, boundaryAbs))
            return SpeakerFacts.Fact.MISMATCH;
        if (profile == null || !profileReady || !modelAvailable || verifier == null) return SpeakerFacts.Fact.MISMATCH;
        // Once voice training exists, a locked command must match on every wake word: the
        // wake-side snapshot includes pre-roll and the wake phrase as well as the command.
        if (!wakeVerified && wakeAudio != null && wakeAudio.length > 0
                && !verifySpeakerAudio(verifier, wakeAudio, null)) return SpeakerFacts.Fact.MISMATCH;
        if (!SpeakerSegments.enoughCommandSpeech(commandAudio)) {
            store.addDiagnostic("speaker", "Rejected · insufficient command speech", null, null, null);
            return SpeakerFacts.Fact.MISMATCH;
        }
        try {
            SpeakerVerifier.Result whole = verifier.verify(commandAudio);
            store.addDiagnostic("speaker", ScoreText.speaker(whole.accepted, whole.reason,
                whole.similarity, whole.threshold, whole.speechMs), null, null, null);
            if (!whole.accepted) return SpeakerFacts.Fact.MISMATCH;
            if (!verifySpeakerAudio(verifier, commandAudio, null)) return SpeakerFacts.Fact.MISMATCH;
            return SpeakerFacts.Fact.MATCH;
        } catch (Throwable e) {
            return SpeakerFacts.Fact.MISMATCH;
        }
    }

    private static boolean frameSpeech(Vad vad, float[] frame) {
        if (vad != null) {
            try { return vad.compute(frame) >= 0.5f; }
            catch (Exception | LinkageError ignored) {}
        }
        double sum = 0;
        for (float v : frame) sum += (double) v * v;
        return Math.sqrt(sum / frame.length) >= 0.008f;
    }

    private static void append(short[] target, int length, short[] source, int count) {
        int copy = Math.min(count, target.length - length);
        if (copy > 0) System.arraycopy(source, 0, target, length, copy);
    }

    Result run() {
        Result result = new Result();
        result.resumed = resumed;
        KeywordSpotter kws = null;
        OnlineStream stream = null;
        Vad vad = null;
        SpeakerVerifier verifier = null;
        SpeakerProfile speakerProfile = null;
        boolean hasProfile = false, profileReady = false, modelAvailable = false;
        boolean healthy = false;
        WakeSpeech.Session session = null;
        try {
            if (cancelled) { result.cancelled = true; return result; }
            if (words.isEmpty()) { result.error = "Add at least one wake word."; return result; }
            String keywords;
            try { keywords = store.keywords(words, dictionary); }
            catch (IllegalArgumentException e) { result.error = e.getMessage(); return result; }

            hasProfile = store.hasSpeakerProfile();
            speakerProfile = store.speakerProfile();
            profileReady = speakerProfile != null && speakerProfile.ready();
            if (profileReady) {
                try {
                    verifier = SpeakerVerifier.create(modelDir, speakerProfile);
                    modelAvailable = true;
                } catch (Throwable e) {
                    store.addDiagnostic("speaker", "Speaker model unavailable; command facts fail closed", null, null, null);
                }
            } else if (hasProfile) {
                store.addDiagnostic("speaker", "Speaker profile incomplete or unreadable; command facts fail closed", null, null, null);
            }

            boolean hasFallback = false;
            for (WakeStore.WakeWord word : words) if (word.personal && store.personalizationEligible(word.id)) { hasFallback = true; break; }

            try {
                kws = KwsFactory.create(modelDir, keywords, settings.sensitivity);
                stream = kws.createStream("");
            } catch (Throwable e) {
                result.error = message(e, "Could not start keyword engine");
                return result;
            }
            if (settings.vad) {
                try { vad = KwsFactory.createVad(modelDir); }
                catch (Exception | LinkageError e) {
                    store.addDiagnostic("error", "VAD initialization failed; using continuous recognition", null, null, null);
                }
            }

            SpeechGate gate = new SpeechGate();
            FallbackGate segmentGate = new FallbackGate();
            short[] pcm = new short[SpeechGate.FRAME];
            float[] frame = new float[SpeechGate.FRAME];
            int filled = 0;
            AudioHistory history = new AudioHistory(AudioFeatures.SAMPLE_RATE * 5 / 2);
            long audioSamples = 0, streamStartAbs = -1, streamFedSamples = 0, kwsResetFedSamples = 0;
            long started = nowMs();
            long lastKwsAccept = -1;
            WakeStore.WakeWord matchedWord = null;
            String matchedKey = null;
            Double matchMs = null;
            long matchBoundaryAbs = -1, matchStartAbs = -1;
            short[] matchedWakeAudio = null;
            boolean matchedWakeSpeakerVerified = false;
            boolean templateFallback = false;

            while (!cancelled && matchedWord == null) {
                int n;
                try {
                    n = source.read(pcm, 0, pcm.length);
                } catch (IOException e) {
                    if (cancelled) break;
                    result.microphoneFailure = source.microphone();
                    result.error = message(e, "Audio read error");
                    break;
                }
                if (n < 0) break;
                if (n == 0) continue;
                if (!healthy && MicrophoneRetryPolicy.healthy(nowMs() - started, 0)) healthy = true;
                int consumed = 0;
                for (int i = 0; i < n && !cancelled && matchedWord == null; i++) {
                    short raw = pcm[i];
                    consumed = i + 1;
                    history.append(raw);
                    audioSamples++;
                    frame[filled++] = raw / 32768f;
                    if (filled < frame.length) continue;
                    filled = 0;
                    if (!healthy && MicrophoneRetryPolicy.healthy(nowMs() - started, frame.length)) healthy = true;
                    SpeechGate.Result batch;
                    if (vad == null) batch = new SpeechGate.Result(Collections.singletonList(frame), false);
                    else {
                        try { batch = gate.accept(frame, vad.compute(frame) >= 0.5f); }
                        catch (Exception | LinkageError e) {
                            try { vad.release(); } catch (Throwable ignored) {}
                            vad = null;
                            try { kws.reset(stream); kwsResetFedSamples = streamFedSamples; } catch (RuntimeException ignored) {}
                            store.addDiagnostic("error", "VAD failed; using continuous recognition", null, null, null);
                            batch = new SpeechGate.Result(Collections.singletonList(frame), false);
                        }
                    }
                    if (!batch.frames.isEmpty() && streamStartAbs < 0)
                        streamStartAbs = audioSamples - (long) batch.frames.size() * SpeechGate.FRAME;
                    for (float[] samples : batch.frames) {
                        if (cancelled || matchedWord != null) break;
                        streamFedSamples += samples.length;
                        long fedEndAbs = streamStartAbs + streamFedSamples;
                        stream.acceptWaveform(samples, AudioFeatures.SAMPLE_RATE);
                        while (!cancelled && kws.isReady(stream)) {
                            long t = nowMs();
                            kws.decode(stream);
                            KeywordSpotterResult spot = kws.getResult(stream);
                            String key = spot.getKeyword();
                            double elapsed = nowMs() - t;
                            if (key == null || key.isEmpty()) continue;
                            long boundaryAbs = SpeakerSegments.keywordEndSample(fedEndAbs,
                                streamFedSamples, kwsResetFedSamples, SpeakerSegments.lastTimestamp(spot.getTimestamps()));
                            long startAbs = SpeakerSegments.keywordStartSample(fedEndAbs,
                                streamFedSamples, kwsResetFedSamples, SpeakerSegments.firstTimestamp(spot.getTimestamps()));
                            if (startAbs >= 0 && boundaryAbs >= 0 && startAbs > boundaryAbs) startAbs = -1;
                            int keyRoute = routeIndex(key);
                            WakeStore.WakeWord keyWord = keyRoute >= 0 && keyRoute < words.size() ? words.get(keyRoute) : null;
                            boolean personal = keyWord != null && keyWord.personal && store.personalizationEligible(keyWord.id);
                            boolean needAudio = personal || keyWord != null;
                            short[] recent = needAudio ? history.snapshot() : null;
                            long wakeBoundary = recent != null && boundaryAbs >= 0
                                ? SpeakerSegments.wakeEndSample(recent, audioSamples, boundaryAbs) : boundaryAbs;
                            short[] wakeAudio = recent == null ? null
                                : SpeakerSegments.wakeAudio(recent, audioSamples, boundaryAbs);
                            if (personal && !verifyCandidate(keyWord, wakeAudio)) {
                                if (keyWord.ownerOnly()) {
                                    segmentGate.speakerRejected();
                                    history.clear();
                                }
                                kws.reset(stream); kwsResetFedSamples = streamFedSamples;
                                break;
                            }
                            if (!verifySpeaker(keyWord, wakeAudio, verifier)) {
                                segmentGate.speakerRejected();
                                history.clear();
                                kws.reset(stream); kwsResetFedSamples = streamFedSamples;
                                break;
                            }
                            if (settings.testMode) {
                                lastKwsAccept = nowMs();
                                if (keyWord != null) recordMatch(keyWord, key, elapsed, true, false, personal);
                                kws.reset(stream); kwsResetFedSamples = streamFedSamples;
                                segmentGate.reset();
                                break;
                            }
                            if (keyWord != null) {
                                matchedWord = keyWord;
                                matchedKey = key;
                                matchMs = elapsed;
                                matchBoundaryAbs = wakeBoundary;
                                matchStartAbs = startAbs;
                                matchedWakeAudio = wakeAudio;
                                matchedWakeSpeakerVerified = keyWord.ownerOnly() && profileReady && verifier != null;
                                templateFallback = false;
                                break;
                            }
                            kws.reset(stream); kwsResetFedSamples = streamFedSamples;
                            break;
                        }
                        if (matchedWord != null) break;
                    }
                    if (matchedWord != null) break;
                    boolean segmentEnded = segmentGate.accept(frame);
                    boolean allowFallback = hasFallback && (lastKwsAccept < 0 || nowMs() - lastKwsAccept > 1000);
                    if (segmentEnded && allowFallback) {
                        short[] recent = history.snapshot();
                        int templateRoute = templateCandidate(recent, verifier);
                        if (templateRoute == TEMPLATE_SPEAKER_REJECTED) {
                            history.clear();
                        } else if (templateRoute >= 0) {
                            WakeStore.WakeWord word = words.get(templateRoute);
                            String templateKey = "ROUTE_" + templateRoute + "_A0";
                            if (settings.testMode) {
                                // recordMatch uses the configured threshold and marks this as a test match.
                                recordMatch(word, templateKey, null, true, true, word.personal);
                            } else {
                                matchedWord = word;
                                matchedKey = templateKey;
                                matchMs = null;
                                matchBoundaryAbs = -1;
                                matchStartAbs = -1;
                                matchedWakeAudio = null;
                                matchedWakeSpeakerVerified = false;
                                templateFallback = true;
                            }
                        }
                    }
                    if (batch.reset && matchedWord == null) { kws.reset(stream); kwsResetFedSamples = streamFedSamples; }
                }
                if (matchedWord != null && consumed < n) {
                    history.append(pcm, consumed, n - consumed);
                    audioSamples += n - consumed;
                }
            }
            result.healthy = healthy;
            if (cancelled) { result.cancelled = true; return result; }
            if (result.error != null) return result;
            if (matchedWord == null) return result;

            boolean personalized = matchedWord.personal && store.personalizationEligible(matchedWord.id);
            recordMatch(matchedWord, matchedKey, matchMs, false, templateFallback, personalized);
            result.word = matchedWord;
            result.inferenceMs = matchMs;
            result.templateFallback = templateFallback;
            boolean lockedAtDetection = locked == null || locked.isLocked();
            result.lockedAtDetection = lockedAtDetection;

            if (speech == null || !speech.available()) {
                result.handoverPath = "fallback";
                result.fallback = true;
                result.speaker = commandFact(hasProfile, speakerProfile, profileReady, modelAvailable, verifier, matchedWakeAudio, matchedWakeSpeakerVerified, matchBoundaryAbs, lockedAtDetection, new short[0]);
                store.addDiagnostic("handover", "Fallback · " + (speech == null ? "speech recognition unavailable" : speech.unavailableReason()),
                    matchedWord.phrase, null, null);
                return result;
            }

            synchronized (speechLock) {
                speechResult = null; speechPartial = null; speechError = null; speechEnded = false;
            }
            final Object speechDone = speechLock;
            try {
                session = speech.start(language, new WakeSpeech.Listener() {
                    public void onPartial(String text) {
                        synchronized (speechDone) { speechPartial = text == null ? "" : text; speechDone.notifyAll(); }
                    }
                    public void onResult(String text) {
                        synchronized (speechDone) { speechResult = text == null ? "" : text; speechDone.notifyAll(); }
                    }
                    public void onError(int code, String text) {
                        synchronized (speechDone) { speechError = text == null ? ("Speech error " + code) : text; speechDone.notifyAll(); }
                    }
                    public void onEndOfSpeech() {
                        synchronized (speechDone) { speechEnded = true; speechDone.notifyAll(); }
                    }
                });
            } catch (RuntimeException e) {
                session = null;
            }
            if (session == null) {
                result.handoverPath = "fallback";
                result.fallback = true;
                result.speaker = commandFact(hasProfile, speakerProfile, profileReady, modelAvailable, verifier, matchedWakeAudio, matchedWakeSpeakerVerified, matchBoundaryAbs, lockedAtDetection, new short[0]);
                store.addDiagnostic("handover", "Fallback · speech injection could not start", matchedWord.phrase, null, null);
                return result;
            }

            short[] buffered = history.snapshot();
            int commandStart = SpeakerSegments.commandStart(buffered, audioSamples, matchBoundaryAbs);
            int recognizerStart = SpeakerSegments.commandStart(buffered, audioSamples, matchStartAbs);
            short[] commandAudio = new short[AudioFeatures.SAMPLE_RATE * (WakeHandover.HARD_CAP_MS + 2500) / 1000];
            int initialLen = Math.max(0, Math.min(buffered.length - commandStart, commandAudio.length));
            if (initialLen > 0) System.arraycopy(buffered, commandStart, commandAudio, 0, initialLen);
            int commandLen = initialLen;
            final boolean recognizerTrimmed = matchStartAbs >= 0;
            // Feed only from the wake-phrase start, never earlier unrelated history. The fed
            // prefix belongs to matchWakeAudio (or commandAudio when the boundary is unknown).
            session.feed(buffered, recognizerStart, buffered.length - recognizerStart);

            long startedHandover = nowMs();
            WakeHandover.Endpoint endpoint = new WakeHandover.Endpoint(startedHandover);
            short[] live = new short[SpeechGate.FRAME];
            float[] hframe = new float[SpeechGate.FRAME];
            int hfill = 0;
            String command = null;
            boolean resultSeen = false, sessionFinished = false, fallback = false;
            boolean handoverReadFailed = false;
            int endState = 0;

            while (!cancelled) {
                synchronized (speechLock) {
                    if (speechError != null && speechResult == null) { fallback = true; break; }
                    if (speechResult != null && !resultSeen) {
                        resultSeen = true;
                        String candidate = WakeHandover.stripWakePhrase(speechResult, matchedWord, recognizerTrimmed);
                        if (candidate != null) { command = candidate; break; }
                    }
                    if (speechEnded && !sessionFinished) {
                        session.finish();
                        sessionFinished = true;
                    }
                }
                int n;
                try { n = source.read(live, 0, live.length); }
                catch (IOException e) {
                    if (cancelled) break;
                    result.microphoneFailure = source.microphone();
                    result.error = message(e, "Audio read error");
                    if (WakeFallbackPolicy.onHandoverReadError(matchedWord != null, cancelled)
                            == WakeFallbackPolicy.HandoverFailure.FALLBACK) handoverReadFailed = true;
                    break;
                }
                if (n < 0) {
                    if (!sessionFinished) { session.finish(); sessionFinished = true; }
                    break;
                }
                if (n == 0) continue;
                int feed = SpeakerSegments.captureFeed(n, commandAudio.length, commandLen);
                if (feed > 0) {
                    session.feed(live, 0, feed);
                    append(commandAudio, commandLen, live, feed);
                    commandLen += feed;
                }
                if (feed < n) {
                    if (!sessionFinished) { session.finish(); sessionFinished = true; }
                    if (endState == 0) endState = 3;
                    break;
                }
                long now = nowMs();
                for (int i = 0; i < feed; i++) {
                    hframe[hfill++] = live[i] / 32768f;
                    if (hfill < hframe.length) continue;
                    hfill = 0;
                    boolean speechFrame = now - startedHandover >= SETTLE_MS && frameSpeech(vad, hframe);
                    int state = endpoint.update(speechFrame, now);
                    if (state != 0) { endState = state; break; }
                }
                if (endState != 0) {
                    if (!sessionFinished) { session.finish(); sessionFinished = true; }
                    break;
                }
                if (resultSeen) {
                    synchronized (speechLock) {
                        if (speechError != null && speechResult == null) { fallback = true; break; }
                    }
                    if (now - startedHandover >= WakeHandover.IDLE_WAIT_MS) { endState = 2; break; }
                }
            }

            if (cancelled) {
                session.cancel();
                result.cancelled = true;
                return result;
            }
            if (handoverReadFailed) {
                session.cancel();
                result.handoverPath = "fallback";
                result.fallback = true;
                result.speaker = commandFact(hasProfile, speakerProfile, profileReady, modelAvailable, verifier, matchedWakeAudio, matchedWakeSpeakerVerified, matchBoundaryAbs, lockedAtDetection,
                    Arrays.copyOf(commandAudio, Math.max(0, Math.min(commandLen, commandAudio.length))));
                store.addDiagnostic("handover", "Fallback · microphone error during hand-over: " + result.error,
                    matchedWord.phrase, null, null);
                return result;
            }
            if (result.error != null) {
                session.cancel();
                return result;
            }
            if (fallback) {
                session.cancel();
                result.handoverPath = "fallback";
                result.fallback = true;
                result.speaker = commandFact(hasProfile, speakerProfile, profileReady, modelAvailable, verifier, matchedWakeAudio, matchedWakeSpeakerVerified, matchBoundaryAbs, lockedAtDetection, new short[0]);
                synchronized (speechLock) {
                    store.addDiagnostic("handover", "Fallback · recognizer error: " + (speechError == null ? "unavailable" : speechError),
                        matchedWord.phrase, null, null);
                }
                return result;
            }
            if (command == null) {
                long waitUntil = nowMs() + RESULT_WAIT_MS;
                synchronized (speechLock) {
                    while (!cancelled && speechResult == null && speechError == null && nowMs() < waitUntil) {
                        try { speechLock.wait(Math.min(50L, Math.max(1L, waitUntil - nowMs()))); }
                        catch (InterruptedException e) { break; }
                    }
                }
            }
            if (cancelled) {
                session.cancel();
                result.cancelled = true;
                return result;
            }
            if (command == null) {
                synchronized (speechLock) {
                    if (speechResult != null) command = WakeHandover.stripWakePhrase(speechResult, matchedWord, recognizerTrimmed);
                    else if (speechPartial != null) command = WakeHandover.stripWakePhrase(speechPartial, matchedWord, recognizerTrimmed);
                }
            }

            // If no command came out, keep listening on the same stream for a few seconds before falling back.
            if (command == null && nowMs() - startedHandover < WakeHandover.IDLE_WAIT_MS) {
                long until = startedHandover + WakeHandover.IDLE_WAIT_MS;
                while (!cancelled && nowMs() < until) {
                    int n;
                    try { n = source.read(live, 0, live.length); }
                    catch (IOException e) {
                        if (cancelled) break;
                        result.microphoneFailure = source.microphone();
                        result.error = message(e, "Audio read error");
                        if (WakeFallbackPolicy.onHandoverReadError(matchedWord != null, cancelled)
                                == WakeFallbackPolicy.HandoverFailure.FALLBACK) handoverReadFailed = true;
                        break;
                    }
                    if (n < 0) break;
                    if (n <= 0) continue;
                    int feed = SpeakerSegments.captureFeed(n, commandAudio.length, commandLen);
                    if (feed > 0) {
                        session.feed(live, 0, feed);
                        append(commandAudio, commandLen, live, feed);
                        commandLen += feed;
                    }
                    synchronized (speechLock) {
                        if (speechResult != null) {
                            String candidate = WakeHandover.stripWakePhrase(speechResult, matchedWord, recognizerTrimmed);
                            if (candidate != null) { command = candidate; break; }
                        }
                    }
                    if (feed < n) break;
                }
            }
            session.cancel();
            if (cancelled) { result.cancelled = true; return result; }

            short[] captured = Arrays.copyOf(commandAudio, Math.max(0, Math.min(commandLen, commandAudio.length)));
            if (handoverReadFailed) {
                result.handoverPath = "fallback";
                result.fallback = true;
                result.speaker = commandFact(hasProfile, speakerProfile, profileReady, modelAvailable, verifier, matchedWakeAudio, matchedWakeSpeakerVerified, matchBoundaryAbs, lockedAtDetection, captured);
                store.addDiagnostic("handover", "Fallback · microphone error during hand-over: " + result.error,
                    matchedWord.phrase, null, null);
                return result;
            }
            result.command = command;
            result.speaker = commandFact(hasProfile, speakerProfile, profileReady, modelAvailable, verifier, matchedWakeAudio, matchedWakeSpeakerVerified, matchBoundaryAbs, lockedAtDetection, captured);
            if (command != null) result.handoverPath = "injected";
            else if (endState == 2) result.handoverPath = "injected-idle";
            else if (endState != 0) result.handoverPath = "injected-" + WakeHandover.Endpoint.name(endState);
            else result.handoverPath = "injected-no-command";
            store.addDiagnostic("handover", "Injected audio · " + (command == null ? "no command" : "command")
                + (endState == 0 ? "" : " · " + WakeHandover.Endpoint.name(endState)),
                matchedWord.phrase, null, null);
            return result;
        } catch (Throwable e) {
            result.error = message(e, e.getClass().getSimpleName());
            if (session != null) { try { session.cancel(); } catch (Throwable ignored) {} }
            return result;
        } finally {
            if (session != null) { try { session.cancel(); } catch (Throwable ignored) {} }
            if (vad != null) { try { vad.release(); } catch (Throwable ignored) {} }
            if (stream != null) { try { stream.release(); } catch (Throwable ignored) {} }
            if (kws != null) { try { kws.release(); } catch (Throwable ignored) {} }
            if (verifier != null) { try { verifier.release(); } catch (Throwable ignored) {} }
            try { source.close(); } catch (RuntimeException ignored) {}
        }
    }
}
