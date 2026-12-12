#!/usr/bin/env bash
# Runs the automated functional + security suite. Linux only (uses /proc, /bin/bash, Xvfb for a real GUI).
# Requirements: JDK 21 (full, not headless), xvfb. Output: see docs/test-output-linux.txt for a reference run.
set -euo pipefail
cd "$(dirname "$0")"
[ -f IntegratedTerminal.jar ] || bash build.sh
rm -rf build/test-classes /tmp/it_tests; mkdir -p build/test-classes
MONTOYA=libs/montoya-api-2026.7-compileonly.jar
javac --release 21 -cp "IntegratedTerminal.jar:$MONTOYA" -d build/test-classes $(find src/test/java -name '*.java')
java -cp "build/test-classes" com.integratedterminal.BurpJnaScenarioTest IntegratedTerminal.jar "$MONTOYA" libs/jna-5.19.1.jar
exec xvfb-run -a -s "-screen 0 1600x1000x24" java -cp "build/test-classes:IntegratedTerminal.jar:$MONTOYA" com.integratedterminal.SelfTest
