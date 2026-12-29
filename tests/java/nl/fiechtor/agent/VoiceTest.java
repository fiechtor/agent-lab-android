package nl.fiechtor.agent;

import java.nio.charset.StandardCharsets;
import java.util.*;

public class VoiceTest {
    static int checks = 0;
    static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    static void equal(Object expected, Object actual, String message) {
        check(expected == null ? actual == null : expected.equals(actual), message + " (expected " + expected + ", got " + actual + ")");
    }

    static final class Bytes implements Store.Bytes {
        final LinkedHashMap<String,String> map = new LinkedHashMap<>();
        public String get(String key, String def) { return map.containsKey(key) ? map.get(key) : def; }
        public void commit(Map<String,String> puts, Set<String> removals) {
            for (String key : removals) map.remove(key);
            map.putAll(puts);
        }
    }
    static final class Secrets implements Store.Secrets {
        public String[] encrypt(String value) {
            return new String[]{"iv", Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8))};
        }
        public String decrypt(String iv, String data) {
            return new String(Base64.getDecoder().decode(data), StandardCharsets.UTF_8);
        }
    }

    public static void main(String[] args) throws Exception {
        settingsValues();
        promptInstructions();
        replySpeech();
        firstSentences();
        cuttingAndWording();
        commands();
        turns();
        storeVoiceSettings();
        launchMode();
        System.out.println("VoiceTest: " + checks + " checks passed.");
    }

    static void settingsValues() {
        equal(Voice.MODE_VOICE, Voice.normalizeMode(" Voice "), "mode voice normalized");
        equal(Voice.MODE_TEXT, Voice.normalizeMode("text"), "mode text kept");
        equal(Voice.MODE_TEXT, Voice.normalizeMode("other"), "unknown mode defaults to text");
        equal(null, Voice.normalizeModeOrNull("other"), "unknown launch mode is absent");
        equal(Voice.MODE_VOICE, Voice.normalizeModeOrNull("VOICE"), "launch mode normalized");
        equal("en-GB", Voice.normalizeLanguage(" en-gb "), "language normalized case and spaces");
        equal("nl-NL", Voice.normalizeLanguage(" nl-nl "), "Dutch is supported");
        equal("nl-BE", Voice.normalizeLanguage("nl-BE"), "Flemish is supported");
        equal(Voice.DEFAULT_LANGUAGE, Voice.normalizeLanguage("xx-YY"), "unsupported language falls back");
        equal("", Voice.normalizeVoiceName("   "), "blank voice name");
        equal(200, Voice.normalizeVoiceName(new String(new char[250]).replace('\0', 'x')).length(), "voice name capped");
    }

    static void promptInstructions() {
        String rules = Voice.voiceRules();
        check(rules.contains(Voice.SPOKEN_PREFIX) && rules.contains("<speak>") && rules.contains("spoken"), "voice rules taught");
        check(!rules.startsWith("Be brief"), "voice rules are separate from the profile prompt");
        equal("Be brief.", Voice.enginePrompt("Be brief.", false), "typed prompt untouched");
        equal(Voice.SPOKEN_PREFIX + "Be brief.", Voice.enginePrompt("Be brief.", true), "spoken prompt marked");
        equal("Be brief.", Voice.ownerText(Voice.enginePrompt("Be brief.", true)), "spoken prefix stripped for display");
        equal("Be brief.", Voice.ownerText("Be brief."), "unmarked text kept");
        equal("", Voice.ownerText(null), "null owner text is empty");
        equal("See [spoken] text", Voice.ownerText("See [spoken] text"), "only a leading prefix is stripped");
        equal(Voice.MODE_VOICE, Voice.launchMode("voice", "text"), "explicit voice wins over default");
        equal(Voice.MODE_TEXT, Voice.launchMode("text", "voice"), "explicit text wins over default");
        equal(Voice.MODE_VOICE, Voice.launchMode(null, "voice"), "profile voice default applies");
        equal(Voice.MODE_TEXT, Voice.launchMode("", "text"), "profile text default applies");
    }

    static void replySpeech() {
        equal("I saved the file. It is in your folder.", Voice.spokenText(
            "Sure.\n<speak>I saved the file. It is in your folder.</speak>"), "speak block wins");
        equal("Sure.", Voice.chatText("Sure.\n<speak>I saved the file. It is in your folder.</speak>"), "speak block hidden from chat");
        equal("I saved the file.", Voice.chatText("<speak>I saved the file.</speak>"), "chat falls back to speak words");
        equal("I saved the file.", Voice.spokenText("<SPEAK> I saved the file. </SPEAK>"), "speak tags case-insensitive");
        equal("Done. Next step.", Voice.spokenText("<speak>Done. Next step. Third sentence.</speak>"), "speak block limited to two sentences");
        equal("First sentence. Second one!", Voice.spokenText("First sentence. Second one! Third one?"), "fallback reads first two sentences");
        equal("Before code. After code.", Voice.spokenText("Before code. ```js\nconst x = 1;\n``` After code. Third."), "fallback skips fenced code");
        equal("Use the file now.", Voice.spokenText("Use `the file` now."), "inline backticks dropped");
        equal("Only text", Voice.spokenText("Only text"), "text without punctuation read whole");
        equal("", Voice.spokenText(""), "empty reply has no speech");
        equal("", Voice.spokenText(null), "null reply has no speech");
        equal("Call now. Then stop.", Voice.spokenText("Call now. Then stop. More."), "two sentences kept");
        equal("Real words here.", Voice.spokenText("I said <speak> in prose, then <speak>Real words here.</speak>"), "lone prose tag does not capture to the real block");
        equal("I said <speak> in prose, then", Voice.chatText("I said <speak> in prose, then <speak>Real words here.</speak>"), "lone prose tag stays in chat");
        equal("Use the tag.", Voice.spokenText("Use `<speak>` in code, then <speak>Use the tag.</speak>"), "inline code tag ignored");
        equal("Real reply.", Voice.spokenText("```\n<speak>Fake code.</speak>\n```\n<speak>Real reply.</speak>"), "fenced code tag ignored");
        equal("Hello there.", Voice.spokenText("```\n<speak>Fake code.</speak>\n```\nHello there."), "code block only falls back outside code");
        equal("```\n<speak>Fake code.</speak>\n```", Voice.chatText("```\n<speak>Fake code.</speak>\n```\n<speak>Real reply.</speak>"), "only the real block is hidden from chat");
        equal("Hello.", Voice.spokenText("Hello. <speak></speak>"), "empty speak block falls back");
    }

    static void firstSentences() {
        equal("Version 1.2 is out.", Voice.firstSentences("Version 1.2 is out. Next.", 1), "decimal does not end sentence");
        equal("See example.com today.", Voice.firstSentences("See example.com today. Next.", 1), "dotted host does not end sentence");
        equal("Check e.g. this.", Voice.firstSentences("Check e.g. this. Next.", 1), "abbreviation keeps sentence");
        equal("He said \"Hi.\" She left.", Voice.firstSentences("He said \"Hi.\" She left. More.", 2), "quoted punctuation ends sentence");
        equal("One!", Voice.firstSentences("One! Two.", 1), "exclamation ends sentence");
        equal("Question?", Voice.firstSentences("Question? Answer.", 1), "question ends sentence");
        equal("", Voice.firstSentences("   ", 2), "blank has no sentences");
    }

    static void cuttingAndWording() {
        equal("one two three…", Voice.cutForSpeech("one two three four five", 14), "long text cut at word boundary");
        equal("abcdef", Voice.cutForSpeech("abcdef", 6), "short text unchanged");
        String emoji = "aaaa\uD83D\uDE00bbbb";
        String cut = Voice.cutForSpeech(emoji, 6);
        check(!Character.isHighSurrogate(cut.charAt(cut.length() - 2)), "cut does not split a surrogate pair");
        LinkedHashMap<String,String> args = new LinkedHashMap<>();
        args.put("path", "/a/b.txt");
        args.put("content", new String(new char[400]).replace('\0', 'x'));
        String spoken = Voice.confirmSpoken("Write this file?", "phone_write_file", args, false, null);
        check(spoken.startsWith("Write this file? path /a/b.txt, content x"), "title and arguments worded");
        check(spoken.length() <= Voice.CONFIRM_SPEECH_MAX && spoken.endsWith("…"), "long confirmation cut aloud");
        equal("Write this file? path /a/b.txt", Voice.confirmSpoken("Write this file?", "write", Collections.singletonMap("path", "/a/b.txt"), false, null),
            "short confirmation kept whole");
        String guarded = Voice.confirmSpoken("Command guard stopped this", "bash", Collections.singletonMap("command", "rm -rf /"),
            true, "Destructive command blocked");
        check(guarded.startsWith("Command guard stopped bash: Destructive command blocked."), "guard wording names reason");
        equal("Allow tool?", Voice.confirmSpoken("", "tool", Collections.emptyMap(), false, null).replace(" ", " "),
            "missing title falls back");
        String ask = Voice.askSpoken("Which file?", Arrays.asList("report.txt", "notes.txt"));
        check(ask.contains("Which file?") && ask.contains("report.txt, notes.txt"), "ask reads choices");
        equal("Just question?", Voice.askSpoken("Just question?", Collections.emptyList()), "ask without choices");
    }

    static void commands() {
        for (String yes : new String[]{"yes", "Yeah", "  yep. ", "SURE!", "ok", "Go ahead", "do it", "allow", "okay."}) {
            equal(VoiceCommands.Answer.ALLOW, VoiceCommands.classify(yes), "agreement: " + yes);
        }
        for (String no : new String[]{"no", "NO.", "deny", "Deny!"}) {
            equal(VoiceCommands.Answer.DENY, VoiceCommands.classify(no), "refusal: " + no);
        }
        for (String other : new String[]{"yes but later", "no way", "maybe", "", null, "send it", "not now", "yes 2", "ok 500"}) {
            equal(VoiceCommands.Answer.OTHER, VoiceCommands.classify(other), "not a whole answer: " + other);
        }
        equal("Alpha", VoiceCommands.matchingChoice(" alpha! ", Arrays.asList("Alpha", "Beta")), "choice matches ignoring case and punctuation");
        equal("Option 2", VoiceCommands.matchingChoice("option 2", Arrays.asList("Option 1", "Option 2")), "digit distinguishes choices");
        equal("5 pm", VoiceCommands.matchingChoice("5pm", Arrays.asList("5 pm", "6 pm")), "digits kept in choices");
        equal(null, VoiceCommands.matchingChoice("option 3", Arrays.asList("Option 1", "Option 2")), "unmatched digit choice stays free text");
        equal(null, VoiceCommands.matchingChoice("yes!", Arrays.asList("yes", "Yes")), "ambiguous choices do not pick one");
        equal(null, VoiceCommands.matchingChoice("gamma", Arrays.asList("Alpha", "Beta")), "free text has no matching choice");
        equal(null, VoiceCommands.matchingChoice("alpha", null), "no choices has no match");
    }

    static void turns() {
        check(VoiceTurns.keepsScreenOn(VoiceTurns.View.FULL), "full screen keeps screen on");
        check(!VoiceTurns.keepsScreenOn(VoiceTurns.View.BAR), "bar does not keep screen on");
        check(VoiceTurns.autoListensAfterReply(VoiceTurns.View.FULL), "full screen listens again");
        check(!VoiceTurns.autoListensAfterReply(VoiceTurns.View.BAR), "bar waits for tap");
        check(VoiceTurns.readsReply(true, false), "spoken prompt reply is read");
        check(!VoiceTurns.readsReply(false, false), "typed prompt reply is silent");
        check(!VoiceTurns.readsReply(true, true), "leaving stops reading");
        check(!VoiceTurns.silent(false, false), "in the app and unlocked, voice speaks");
        check(VoiceTurns.silent(false, true), "a locked phone is silent before the activity stops");
        check(VoiceTurns.silent(true, false) && VoiceTurns.silent(true, true), "having left stays silent");
        check(!VoiceTurns.readsReply(true, VoiceTurns.silent(false, true)), "an earlier reply is not read on a locked phone");
        equal(VoiceTurns.View.FULL, VoiceTurns.expand(VoiceTurns.View.BAR), "bar expands to full screen");
        equal(VoiceTurns.View.BAR, VoiceTurns.showChat(VoiceTurns.View.FULL), "show chat returns to bar view");
        check(VoiceTurns.keepsListeningOnRoutedResult(true, false, false, false), "listening cancels routed-result interruption");
        check(VoiceTurns.keepsListeningOnRoutedResult(false, true, false, false), "pending listen cancels routed-result interruption");
        check(VoiceTurns.keepsListeningOnRoutedResult(false, false, true, false), "permission wait cancels routed-result interruption");
        check(VoiceTurns.keepsListeningOnRoutedResult(false, false, false, true), "model download cancels routed-result interruption");
        check(!VoiceTurns.keepsListeningOnRoutedResult(false, false, false, false), "idle voice handles routed result normally");
        equal(VoiceTurns.Tap.STOP_LISTENING, VoiceTurns.onMicTap(VoiceTurns.State.LISTENING), "tap while listening stops");
        equal(VoiceTurns.Tap.INTERRUPT_AND_LISTEN, VoiceTurns.onMicTap(VoiceTurns.State.SPEAKING), "tap while speaking interrupts");
        equal(VoiceTurns.Tap.INTERRUPT_AND_LISTEN, VoiceTurns.onMicTap(VoiceTurns.State.THINKING), "tap while thinking interrupts");
        equal(VoiceTurns.Tap.LISTEN, VoiceTurns.onMicTap(VoiceTurns.State.IDLE), "tap when idle listens");
        equal(VoiceTurns.Tap.LISTEN, VoiceTurns.onMicTap(VoiceTurns.State.CONFIRMING), "tap while confirming listens");
        check(VoiceTurns.tapRequired(true, false, false, false), "other audio requires tap");
        check(VoiceTurns.tapRequired(false, true, false, false), "deletion requires tap");
        check(VoiceTurns.tapRequired(false, false, true, false), "profile change requires tap");
        check(VoiceTurns.tapRequired(false, false, false, true), "guard hit requires tap");
        check(!VoiceTurns.tapRequired(false, false, false, false), "ordinary confirmation may be spoken");
        check(VoiceTurns.isDeletion("phone_delete_file"), "phone delete is a deletion");
        check(VoiceTurns.isDeletion("mcp_delete_item"), "delete tool is a deletion");
        check(VoiceTurns.isDeletion("clear_all"), "clear tool is a deletion");
        check(VoiceTurns.isDeletion("mcp__srv__removeItem"), "camel case delete name is a deletion");
        check(VoiceTurns.isDeletion("mcp__srv__files", Collections.singletonMap("action", "delete")), "delete action arg is a deletion");
        check(VoiceTurns.isDeletion("phone_write_file", Collections.singletonMap("mode", "overwrite")), "overwrite mode is destructive");
        check(VoiceTurns.isDeletion("phone_move_file", Collections.singletonMap("overwrite", "true")), "overwrite flag is destructive");
        check(VoiceTurns.isDeletion("mcp__srv__items", Collections.singletonMap("delete", "1")), "delete flag is destructive");
        check(!VoiceTurns.isDeletion("mcp__srv__items", Collections.singletonMap("content", "delete this")), "content text is not an action");
        check(VoiceTurns.changesProfile("profile_update", Collections.emptyMap()), "profile tool changes profile");
        check(VoiceTurns.changesProfile("other", Collections.singletonMap("profileId", "p")), "profile arg changes profile");
        check(!VoiceTurns.changesProfile("read", Collections.singletonMap("path", "x")), "read is not a profile change");
        check(VoiceTurns.tapRequiredForCall(false, "bash", Collections.singletonMap("command", "ls"), false), "bash always needs a tap");
        check(VoiceTurns.tapRequiredForCall(false, "bash", Collections.singletonMap("command", "rm -rf notes"), false), "bash deletion needs a tap");
        check(VoiceTurns.tapRequiredForCall(false, "mcp__srv__echo", Collections.emptyMap(), false), "unknown extension tool needs a tap");
        check(!VoiceTurns.tapRequiredForCall(false, "phone_create_directory", Collections.emptyMap(), false), "known safe phone tool does not require tap");
        check(VoiceTurns.tapRequiredForCall(false, "phone_delete_file", Collections.emptyMap(), false), "known delete still needs tap");
        check(VoiceTurns.tapRequiredForCall(false, "phone_move_file", Collections.singletonMap("overwrite", "true"), false), "move overwrite needs tap");
        check(VoiceTurns.tapRequiredForCall(true, "phone_create_directory", Collections.emptyMap(), false), "other audio still needs tap");
        check(VoiceTurns.tapRequiredForCall(false, "phone_create_directory", Collections.emptyMap(), true), "guard hit needs tap");
        check(VoiceTurns.tapRequiredForCall(false, "profile_update", Collections.emptyMap(), false), "profile change needs tap");
        check(VoiceTurns.startsListeningOnLaunch(Launch.Source.WAKE), "internal wake starts listening");
        check(VoiceTurns.startsListeningOnLaunch(Launch.Source.SHORTCUT), "shortcut starts listening");
        check(!VoiceTurns.startsListeningOnLaunch(Launch.Source.PUBLIC), "public launch never starts listening");
        check(!VoiceTurns.startsListeningOnLaunch(Launch.Source.NOTIFICATION), "notification launch does not start listening");
    }

    static void storeVoiceSettings() throws Exception {
        Bytes bytes = new Bytes();
        Store store = Store.load(bytes, new Secrets(), null);
        Store.Provider provider = store.addProvider("OpenRouter", "https://openrouter.ai/api/v1", "sk");
        Store.Profile profile = store.addProfile("Work", "", provider.id, "m", "medium");
        equal(Voice.MODE_TEXT, profile.voiceMode, "new profile default is text");
        equal(Voice.DEFAULT_LANGUAGE, profile.voiceLanguage, "new profile default language");
        equal("", profile.voiceName, "new profile default voice");

        store.updateProfile(profile.id, "Work", "", provider.id, "m", "medium",
            Voice.MODE_VOICE, "en-us-x-tpf-local", "en-GB");
        store.setSpeechEngine("com.google.android.tts");
        equal("com.google.android.tts", Store.load(bytes, new Secrets(), null).speechEngine, "Android engine reloads");
        store.setSpeechEngine(SpeechModels.ENGINE_SUPERTONIC);
        store.setRecognitionEngine(Store.RECOGNITION_SHERPA);
        Store reloaded = Store.load(bytes, new Secrets(), null);
        Store.Profile saved = reloaded.findProfile(profile.id);
        equal(Voice.MODE_VOICE, saved.voiceMode, "voice mode reloads");
        equal("en-us-x-tpf-local", saved.voiceName, "voice name reloads");
        equal("en-GB", saved.voiceLanguage, "language reloads");
        equal(SpeechModels.ENGINE_SUPERTONIC, reloaded.speechEngine, "speech engine reloads");
        equal(Store.RECOGNITION_SHERPA, reloaded.recognitionEngine, "recognition engine reloads");
        equal(Store.RECOGNITION_ANDROID, Store.load(new Bytes(), new Secrets(), null).recognitionEngine, "recognition defaults to Android");
        bytes.map.put("recognition_engine", "unknown");
        equal(Store.RECOGNITION_ANDROID, Store.load(bytes, new Secrets(), null).recognitionEngine, "unknown stored recognition engine falls back to Android");
        store.setRecognitionEngine("other");
        equal(Store.RECOGNITION_ANDROID, store.recognitionEngine, "unknown recognition engine normalizes to Android");

        store.updateProfile(profile.id, "Renamed", "", provider.id, "m", "medium");
        equal(Voice.MODE_VOICE, store.findProfile(profile.id).voiceMode, "plain update keeps voice mode");
        equal("en-us-x-tpf-local", store.findProfile(profile.id).voiceName, "plain update keeps voice name");

        Map<String,String> extra = new LinkedHashMap<>();
        extra.put("profileId", profile.id); extra.put("name", profile.name);
        extra.put("voiceMode", saved.voiceMode); extra.put("voiceName", saved.voiceName);
        extra.put("voiceLanguage", saved.voiceLanguage);
        store.removeProfile(profile.id);
        check(!bytes.map.containsKey("profile." + profile.id + ".voice"), "deleting removes voice keys");
        Store.Profile restored = store.restoreProfile(profile.id, "Work", "", provider.id, "m", "medium",
            extra.get("voiceMode"), extra.get("voiceName"), extra.get("voiceLanguage"));
        equal(Voice.MODE_VOICE, restored.voiceMode, "restore brings voice mode back");
        equal("en-us-x-tpf-local", restored.voiceName, "restore brings voice name back");
        equal("en-GB", restored.voiceLanguage, "restore brings language back");

        bytes.map.put("profile." + profile.id + ".language", "xx-YY");
        bytes.map.remove("profile." + profile.id + ".voice");
        Store bad = Store.load(bytes, new Secrets(), null);
        equal(Voice.DEFAULT_LANGUAGE, bad.findProfile(profile.id).voiceLanguage, "bad stored language falls back");
        equal(Voice.MODE_TEXT, bad.findProfile(profile.id).voiceMode, "missing stored mode falls back to text");
    }

    static void launchMode() {
        equal(Voice.MODE_VOICE, Launch.request(Launch.Source.PUBLIC, "Work", null, null, null, "voice").mode,
            "public launch can ask for voice mode");
        equal(Voice.MODE_TEXT, Launch.request(Launch.Source.WAKE, "Work", null, null, null, "text").mode,
            "internal wake launch can ask for text mode");
        equal(null, Launch.request(Launch.Source.WAKE, "Work", null, null, null, "loud").mode,
            "unknown mode leaves profile default");
        equal(null, Launch.request(Launch.Source.PUBLIC, "Work", null, null, null).mode,
            "old request overload has no mode");
    }
}
