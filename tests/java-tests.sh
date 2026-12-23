#!/usr/bin/env bash
# Compile and run the pure-Java app tests (no Android SDK, no device).
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build/java-test-classes
rm -f build/java-test-classes/nl/fiechtor/agent/*.class
javac -d build/java-test-classes \
  src/nl/fiechtor/agent/Store.java \
  src/nl/fiechtor/agent/EngineFiles.java \
  src/nl/fiechtor/agent/Grants.java \
  src/nl/fiechtor/agent/Workspace.java \
  src/nl/fiechtor/agent/Confirmations.java \
  tests/java/nl/fiechtor/agent/StoreTest.java \
  tests/java/nl/fiechtor/agent/GateTest.java
java -cp build/java-test-classes nl.fiechtor.agent.StoreTest
java -cp build/java-test-classes nl.fiechtor.agent.GateTest
