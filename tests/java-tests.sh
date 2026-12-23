#!/usr/bin/env bash
# Compile and run the pure-Java app tests (no Android SDK, no device).
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build/java-test-classes
rm -f build/java-test-classes/nl/fiechtor/agent/*.class
javac -d build/java-test-classes \
  src/nl/fiechtor/agent/Store.java \
  src/nl/fiechtor/agent/EngineFiles.java \
  src/nl/fiechtor/agent/Quarantine.java \
  src/nl/fiechtor/agent/SessionIndex.java \
  tests/java/nl/fiechtor/agent/StoreTest.java \
  tests/java/nl/fiechtor/agent/QuarantineTest.java \
  tests/java/nl/fiechtor/agent/SessionIndexTest.java
for suite in StoreTest QuarantineTest SessionIndexTest; do
  java -cp build/java-test-classes "nl.fiechtor.agent.$suite"
done
