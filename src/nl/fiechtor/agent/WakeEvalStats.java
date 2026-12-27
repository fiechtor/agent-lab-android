package nl.fiechtor.agent;

import java.util.*;

// Evaluation aggregates ported from the router: TP/FP/FN/TN for baseline, personalised and
// template-only paths, split by same/other speaker, with average verification latencies.
final class WakeEvalStats {
    static final class Counts {
        int tp, fp, tn, fn;

        void add(boolean actual, boolean predicted) {
            if (actual && predicted) tp++;
            else if (actual) fn++;
            else if (predicted) fp++;
            else tn++;
        }

        void reset() { tp = fp = tn = fn = 0; }

        void copyFrom(Counts other) {
            tp = other.tp; fp = other.fp; tn = other.tn; fn = other.fn;
        }

        Map<String,Object> json() {
            LinkedHashMap<String,Object> map = new LinkedHashMap<>();
            map.put("tp", tp); map.put("fp", fp); map.put("fn", fn); map.put("tn", tn);
            return map;
        }
    }

    final Counts baseSelf = new Counts(), persSelf = new Counts(), tplSelf = new Counts();
    final Counts baseOther = new Counts(), persOther = new Counts(), tplOther = new Counts();
    int samplesSelf, samplesOther, verifyCount, templateCount;
    long verifyNanos, templateNanos;

    void reset() {
        baseSelf.reset(); persSelf.reset(); tplSelf.reset();
        baseOther.reset(); persOther.reset(); tplOther.reset();
        samplesSelf = samplesOther = verifyCount = templateCount = 0;
        verifyNanos = templateNanos = 0;
    }

    void record(boolean actual, boolean baseline, boolean personalized, boolean templateOnly,
            String speaker, double verifyMs, double templateMs) {
        boolean other = "other".equalsIgnoreCase(speaker);
        if (other) {
            baseOther.add(actual, baseline);
            persOther.add(actual, personalized);
            tplOther.add(actual, templateOnly);
            samplesOther++;
        } else {
            baseSelf.add(actual, baseline);
            persSelf.add(actual, personalized);
            tplSelf.add(actual, templateOnly);
            samplesSelf++;
        }
        if (verifyMs >= 0) { verifyNanos += Math.round(verifyMs * 1000000.0); verifyCount++; }
        if (templateMs >= 0) { templateNanos += Math.round(templateMs * 1000000.0); templateCount++; }
    }

    double avgVerifyMs() { return verifyCount == 0 ? 0.0 : (verifyNanos / 1000000.0) / verifyCount; }
    double avgTemplateMs() { return templateCount == 0 ? 0.0 : (templateNanos / 1000000.0) / templateCount; }

    WakeEvalStats copy() {
        WakeEvalStats out = new WakeEvalStats();
        out.baseSelf.copyFrom(baseSelf); out.persSelf.copyFrom(persSelf); out.tplSelf.copyFrom(tplSelf);
        out.baseOther.copyFrom(baseOther); out.persOther.copyFrom(persOther); out.tplOther.copyFrom(tplOther);
        out.samplesSelf = samplesSelf; out.samplesOther = samplesOther;
        out.verifyCount = verifyCount; out.templateCount = templateCount;
        out.verifyNanos = verifyNanos; out.templateNanos = templateNanos;
        return out;
    }

    String json() {
        LinkedHashMap<String,Object> out = new LinkedHashMap<>();
        out.put("samplesSelf", samplesSelf);
        out.put("samplesOther", samplesOther);
        out.put("avgVerifyMs", avgVerifyMs());
        out.put("avgTemplateMs", avgTemplateMs());
        out.put("self", pathJson(baseSelf, persSelf, tplSelf));
        out.put("other", pathJson(baseOther, persOther, tplOther));
        return Grants.canonical(out);
    }

    private static Map<String,Object> pathJson(Counts baseline, Counts personalized, Counts templateOnly) {
        LinkedHashMap<String,Object> out = new LinkedHashMap<>();
        out.put("baseline", baseline.json());
        out.put("personalized", personalized.json());
        out.put("templateOnly", templateOnly.json());
        return out;
    }
}
