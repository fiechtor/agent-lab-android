#!/usr/bin/env bash
# Compile and run the pure-Java app tests (no Android SDK, no device).
set -euo pipefail
cd "$(dirname "$0")/.."
# Every library the APK ships has a notice.
while read -r _ url; do
  name=${url##*/}; name=${name%.[aj]ar}
  grep -qF -- "$name" licenses/LIBRARIES.md || { echo "FAIL: $name is missing from licenses/LIBRARIES.md" >&2; exit 1; }
done < deps.lock
# The jars the tests need (commonmark-java for Markdown, jsoup for web search, snakeyaml-engine for frontmatter),
# pinned in deps.lock.
# Maven Central answers 429 to GitHub's shared runners, so its files come from Google's mirror of it, and from
# Central only if that fails. Both are checked against the hash in deps.lock.
mkdir -p build/test-deps
while read -r sha url; do
  case "$url" in
    */org/commonmark/*|*/org/jsoup/*|*/org/snakeyaml/*|*/org/apache/commons/commons-compress/*)
      f=build/test-deps/${url##*/}
      if [ ! -f "$f" ]; then
        curl -fsSL --retry 2 -o "$f.tmp" "${url/repo1.maven.org/maven-central.storage-download.googleapis.com}" ||
          curl -fsSL --retry 6 -o "$f.tmp" "$url"
        mv "$f.tmp" "$f"
      fi
      python3 -c 'import hashlib,sys; h,f=sys.argv[1],sys.argv[2]; assert hashlib.sha256(open(f,"rb").read()).hexdigest()==h, f+" hash mismatch"' "$sha" "$f"
      ;;
  esac
done < deps.lock
CP=$(printf '%s:' build/test-deps/*.jar)
mkdir -p build/java-test-classes
rm -f build/java-test-classes/nl/fiechtor/agent/*.class
javac -classpath "$CP" -d build/java-test-classes \
  src/nl/fiechtor/agent/Builder.java \
  src/nl/fiechtor/agent/Proposals.java \
  src/nl/fiechtor/agent/BuilderTools.java \
  src/nl/fiechtor/agent/Voice.java \
  src/nl/fiechtor/agent/SpeechModels.java \
  src/nl/fiechtor/agent/SpeechText.java \
  src/nl/fiechtor/agent/VoiceIO.java \
  src/nl/fiechtor/agent/Envelope.java \
  src/nl/fiechtor/agent/Markdown.java \
  src/nl/fiechtor/agent/MarkdownDiff.java \
  src/nl/fiechtor/agent/VoiceCommands.java \
  src/nl/fiechtor/agent/VoiceTurns.java \
  src/nl/fiechtor/agent/Store.java \
  src/nl/fiechtor/agent/Launch.java \
  src/nl/fiechtor/agent/EngineFiles.java \
  src/nl/fiechtor/agent/ModelCatalog.java \
  src/nl/fiechtor/agent/SettingsDraft.java \
  src/nl/fiechtor/agent/SettingsSearch.java \
  src/nl/fiechtor/agent/AuthCredential.java \
  src/nl/fiechtor/agent/AuthManager.java \
  src/nl/fiechtor/agent/AuthProtocol.java \
  src/nl/fiechtor/agent/LoginTemp.java \
  src/nl/fiechtor/agent/Quarantine.java \
  src/nl/fiechtor/agent/SessionIndex.java \
  src/nl/fiechtor/agent/Grants.java \
  src/nl/fiechtor/agent/ShellGuard.java \
  src/nl/fiechtor/agent/Workspace.java \
  src/nl/fiechtor/agent/WorkspaceFiles.java \
  src/nl/fiechtor/agent/Confirmations.java \
  src/nl/fiechtor/agent/RunQueue.java \
  src/nl/fiechtor/agent/SessionNotices.java \
  src/nl/fiechtor/agent/SessionPaths.java \
  src/nl/fiechtor/agent/AtomicFiles.java \
  src/nl/fiechtor/agent/ModelArchive.java \
  src/nl/fiechtor/agent/SessionWake.java \
  src/nl/fiechtor/agent/Json.java \
  src/nl/fiechtor/agent/Ask.java \
  src/nl/fiechtor/agent/Todos.java \
  src/nl/fiechtor/agent/SessionReader.java \
  src/nl/fiechtor/agent/McpServers.java \
  src/nl/fiechtor/agent/McpClient.java \
  src/nl/fiechtor/agent/McpSkills.java \
  src/nl/fiechtor/agent/Yaml.java \
  src/nl/fiechtor/agent/DecisionsClient.java \
  src/nl/fiechtor/agent/PhoneTools.java \
  src/nl/fiechtor/agent/PhoneTargets.java \
  src/nl/fiechtor/agent/WebSearch.java \
  src/nl/fiechtor/agent/AccessWait.java \
  src/nl/fiechtor/agent/Skills.java \
  src/nl/fiechtor/agent/SkillLibrary.java \
  src/nl/fiechtor/agent/SkillCopies.java \
  src/nl/fiechtor/agent/BuiltinSkills.java \
  src/nl/fiechtor/agent/Slash.java \
  src/nl/fiechtor/agent/Extensions.java \
  src/nl/fiechtor/agent/ExtensionLibrary.java \
  src/nl/fiechtor/agent/ExtensionCopies.java \
  src/nl/fiechtor/agent/ChatModel.java \
  src/nl/fiechtor/agent/Router.java \
  src/nl/fiechtor/agent/Routing.java \
  src/nl/fiechtor/agent/RouteSessions.java \
  src/nl/fiechtor/agent/TimedCommands.java \
  src/nl/fiechtor/agent/WakeStore.java \
  src/nl/fiechtor/agent/WakeAudioSource.java \
  src/nl/fiechtor/agent/WavAudioSource.java \
  src/nl/fiechtor/agent/SpeakerFacts.java \
  src/nl/fiechtor/agent/WakeHandover.java \
  src/nl/fiechtor/agent/WakeServiceState.java \
  src/nl/fiechtor/agent/AppAudio.java \
  src/nl/fiechtor/agent/HeadlessListen.java \
  src/nl/fiechtor/agent/AudioFeatures.java \
  src/nl/fiechtor/agent/SherpaModel.java \
  src/nl/fiechtor/agent/ContextReason.java \
  src/nl/fiechtor/agent/ContextRules.java \
  src/nl/fiechtor/agent/FallbackGate.java \
  src/nl/fiechtor/agent/KeywordPhrases.java \
  src/nl/fiechtor/agent/MicrophoneRetryPolicy.java \
  src/nl/fiechtor/agent/RearmFlow.java \
  src/nl/fiechtor/agent/RearmPolicy.java \
  src/nl/fiechtor/agent/ScoreText.java \
  src/nl/fiechtor/agent/SpeakerProfile.java \
  src/nl/fiechtor/agent/SpeechGate.java \
  src/nl/fiechtor/agent/SpeechTake.java \
  src/nl/fiechtor/agent/WakeClips.java \
  src/nl/fiechtor/agent/TemplateGate.java \
  src/nl/fiechtor/agent/TestObservations.java \
  src/nl/fiechtor/agent/AssistantPolicy.java \
  src/nl/fiechtor/agent/WakeTemplate.java \
  src/nl/fiechtor/agent/WakeVerifier.java \
  src/nl/fiechtor/agent/WakeGuard.java \
  src/nl/fiechtor/agent/SessionServiceGuard.java \
  src/nl/fiechtor/agent/WakeUiModel.java \
  src/nl/fiechtor/agent/AudioHistory.java \
  src/nl/fiechtor/agent/SpeakerSegments.java \
  src/nl/fiechtor/agent/SpeakerCheck.java \
  src/nl/fiechtor/agent/WakeDeliveryPolicy.java \
  src/nl/fiechtor/agent/WakeLifecycle.java \
  src/nl/fiechtor/agent/WakeFallbackPolicy.java \
  src/nl/fiechtor/agent/WakeEvalStats.java \
  tests/java/nl/fiechtor/agent/StoreTest.java \
  tests/java/nl/fiechtor/agent/SettingsTest.java \
  tests/java/nl/fiechtor/agent/ModelCatalogTest.java \
  tests/java/nl/fiechtor/agent/AuthTest.java \
  tests/java/nl/fiechtor/agent/QuarantineTest.java \
  tests/java/nl/fiechtor/agent/SessionIndexTest.java \
  tests/java/nl/fiechtor/agent/GateTest.java \
  tests/java/nl/fiechtor/agent/ShellGuardTest.java \
  tests/java/nl/fiechtor/agent/WorkspaceFilesTest.java \
  tests/java/nl/fiechtor/agent/SessionsTest.java \
  tests/java/nl/fiechtor/agent/AskTest.java \
  tests/java/nl/fiechtor/agent/SessionReaderTest.java \
  tests/java/nl/fiechtor/agent/McpTest.java \
  tests/java/nl/fiechtor/agent/McpSkillsTest.java \
  tests/java/nl/fiechtor/agent/DecisionsTest.java \
  tests/java/nl/fiechtor/agent/PhoneToolsTest.java \
  tests/java/nl/fiechtor/agent/PhoneTargetsTest.java \
  tests/java/nl/fiechtor/agent/WebSearchTest.java \
  tests/java/nl/fiechtor/agent/LaunchTest.java \
  tests/java/nl/fiechtor/agent/SkillsTest.java \
  tests/java/nl/fiechtor/agent/BuiltinSkillsTest.java \
  tests/java/nl/fiechtor/agent/BuilderTest.java \
  tests/java/nl/fiechtor/agent/AssistantPolicyTest.java \
  tests/java/nl/fiechtor/agent/ExtensionsTest.java \
  tests/java/nl/fiechtor/agent/VoiceTest.java tests/java/nl/fiechtor/agent/EnvelopeTest.java \
  tests/java/nl/fiechtor/agent/SpeechModelsTest.java \
  tests/java/nl/fiechtor/agent/SpeechTextTest.java \
  tests/java/nl/fiechtor/agent/ModelArchiveTest.java \
  tests/java/nl/fiechtor/agent/SherpaModelTest.java \
  tests/java/nl/fiechtor/agent/ChatTest.java \
  tests/java/nl/fiechtor/agent/MarkdownTest.java \
  tests/java/nl/fiechtor/agent/RouterTest.java \
  tests/java/nl/fiechtor/agent/RoutingTest.java \
  tests/java/nl/fiechtor/agent/RouteSessionsTest.java \
  tests/java/nl/fiechtor/agent/TimedCommandsTest.java \
  tests/java/nl/fiechtor/agent/WakeStoreTest.java \
  tests/java/nl/fiechtor/agent/WakeHandoverTest.java \
  tests/java/nl/fiechtor/agent/SpeakerFactsTest.java \
  tests/java/nl/fiechtor/agent/SpeakerCheckTest.java \
  tests/java/nl/fiechtor/agent/WavAudioSourceTest.java \
  tests/java/nl/fiechtor/agent/WakeServiceStateTest.java \
  tests/java/nl/fiechtor/agent/AppAudioTest.java \
  tests/java/nl/fiechtor/agent/HeadlessListenTest.java \
  tests/java/nl/fiechtor/agent/ContextReasonTest.java \
  tests/java/nl/fiechtor/agent/ContextRulesTest.java \
  tests/java/nl/fiechtor/agent/FallbackGateTest.java \
  tests/java/nl/fiechtor/agent/KeywordPhrasesTest.java \
  tests/java/nl/fiechtor/agent/MicrophoneRetryPolicyTest.java \
  tests/java/nl/fiechtor/agent/PersonalizationTest.java \
  tests/java/nl/fiechtor/agent/RearmFlowTest.java \
  tests/java/nl/fiechtor/agent/RearmPolicyTest.java \
  tests/java/nl/fiechtor/agent/ScoreTextTest.java \
  tests/java/nl/fiechtor/agent/SpeakerProfileTest.java \
  tests/java/nl/fiechtor/agent/SpeechGateTest.java \
  tests/java/nl/fiechtor/agent/SpeechTakeTest.java \
  tests/java/nl/fiechtor/agent/WakeClipsTest.java \
  tests/java/nl/fiechtor/agent/TemplateGateTest.java \
  tests/java/nl/fiechtor/agent/SessionServiceGuardTest.java \
  tests/java/nl/fiechtor/agent/TestObservationsTest.java \
  tests/java/nl/fiechtor/agent/WakeGuardTest.java \
  tests/java/nl/fiechtor/agent/WakeHardeningTest.java \
  tests/java/nl/fiechtor/agent/WakeUiModelTest.java
for suite in StoreTest SettingsTest ModelCatalogTest AuthTest QuarantineTest SessionIndexTest GateTest ShellGuardTest WorkspaceFilesTest SessionsTest AskTest SessionReaderTest McpTest McpSkillsTest DecisionsTest PhoneToolsTest PhoneTargetsTest WebSearchTest LaunchTest SkillsTest BuiltinSkillsTest EnvelopeTest BuilderTest AssistantPolicyTest ExtensionsTest VoiceTest SherpaModelTest ChatTest MarkdownTest RouterTest RoutingTest RouteSessionsTest TimedCommandsTest WakeStoreTest WakeHandoverTest SpeakerFactsTest SpeakerCheckTest WavAudioSourceTest WakeServiceStateTest AppAudioTest HeadlessListenTest ContextReasonTest ContextRulesTest FallbackGateTest KeywordPhrasesTest MicrophoneRetryPolicyTest PersonalizationTest RearmFlowTest RearmPolicyTest ScoreTextTest SpeakerProfileTest SpeechGateTest SpeechTakeTest WakeClipsTest TemplateGateTest SessionServiceGuardTest TestObservationsTest WakeGuardTest WakeHardeningTest WakeUiModelTest SpeechModelsTest SpeechTextTest ModelArchiveTest; do
  java -cp "build/java-test-classes:$CP" "nl.fiechtor.agent.$suite"
done
