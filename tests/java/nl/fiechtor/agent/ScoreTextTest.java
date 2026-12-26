package nl.fiechtor.agent;

public class ScoreTextTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        String accepted = ScoreText.decision(new WakeVerifier.Decision(true, 0.35f, Float.NaN, 0.5f));
        check(accepted.contains("distance 0.35") && accepted.contains("≤ threshold 0.50") && accepted.contains("lower distance is better"), accepted);
        String rejected = ScoreText.decision(new WakeVerifier.Decision(false, 0.85f, Float.NaN, 0.5f));
        check(rejected.contains("distance 0.85") && rejected.contains("> threshold 0.50") && rejected.contains("lower distance is better"), rejected);
        String negative = ScoreText.decision(new WakeVerifier.Decision(false, 0.75f, 0.4f, 0.5f));
        check(negative.contains("negative template closer") && negative.contains("threshold 0.50") && negative.contains("lower distance is better"), negative);
        check(ScoreText.decision(new WakeVerifier.Decision(true, Float.NaN, Float.NaN, 0.5f)).equals("Accepted"), "missing distance accepted");
        check(ScoreText.decision(new WakeVerifier.Decision(false, Float.NaN, Float.NaN, 0.5f)).equals("Rejected"), "missing distance rejected");

        String keyword = ScoreText.match(false, false, 0.25f, false);
        check(keyword.contains("Wake phrase detected") && keyword.contains("keyword score unavailable") && keyword.contains("keyword trigger threshold 0.25") && !keyword.contains("no keyword stage"), keyword);
        String testPersonal = ScoreText.match(true, false, 0.12f, true);
        check(testPersonal.contains("Test match · no app launched") && testPersonal.contains("keyword score unavailable") && testPersonal.contains("keyword trigger threshold 0.12") && testPersonal.contains("per-route personalized"), testPersonal);
        String fallback = ScoreText.match(true, true, 0.25f, false);
        check(fallback.contains("Test match · no app launched") && fallback.contains("template fallback") && fallback.contains("no keyword stage") && !fallback.contains("keyword score unavailable"), fallback);

        String template = ScoreText.templateFallback(0.42f, 0.6f);
        check(template.contains("distance 0.42") && template.contains("≤ threshold 0.60") && template.contains("lower distance is better"), template);
        String speaker = ScoreText.speaker(true, "matched", 0.72f, 0.5f, 1400);
        check(speaker.contains("Owner verified") && speaker.contains("similarity 0.72") && speaker.contains("threshold 0.50") && speaker.contains("higher similarity is better"), speaker);
        String unavailable = ScoreText.speaker(false, "insufficient speech (400 ms < 600 ms)", Float.NaN, 0.5f, 400);
        check(unavailable.contains("similarity unavailable") && unavailable.contains("higher similarity is better"), unavailable);
        System.out.println("ScoreTextTest: " + checks + " checks passed.");
    }
}
