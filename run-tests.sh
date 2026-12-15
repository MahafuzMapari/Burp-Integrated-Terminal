#!/usr/bin/env bash
# Runs the automated functional + security suite. Linux only (uses /proc, /bin/bash, Xvfb for a real GUI).
# Requirements: JDK 21 (full, not headless), xvfb. Output: see docs/test-output-linux.txt for a reference run.
set -euo pipefail
cd "$(dirname "$0")"
[ -f IntegratedTerminal.jar ] || bash build.sh
rm -rf build/test-classes /tmp/it_tests; mkdir -p build/test-classes
MONTOYA=libs/montoya-api-2026.7-compileonly.jar
javac --release 21 -cp "IntegratedTerminal.jar:$MONTOYA" -d build/test-classes $(find src/test/java -name '*.java')
# usage: run-tests.sh            -> everything
#        run-tests.sh A B         -> only those SelfTest sections (A B C D E P); "pre" runs the stand-alone tests below
if [ "$#" -eq 0 ] || [ "$1" = "pre" ]; then
java -cp "build/test-classes" com.integratedterminal.BurpJnaScenarioTest IntegratedTerminal.jar "$MONTOYA" libs/jna-5.19.1.jar
# emulator robustness: hostile output must not exhaust memory or blind the display (headless is enough for these)
TC="build/test-classes:IntegratedTerminal.jar:$MONTOYA"
java -Djava.awt.headless=true -Xmx512m -cp "$TC" com.integratedterminal.terminal.UnterminatedStringTest osc 6
java -Djava.awt.headless=true -Xmx512m -cp "$TC" com.integratedterminal.terminal.UnterminatedStringTest dcs 6
java -Djava.awt.headless=true -cp "$TC" com.integratedterminal.terminal.EmulatorFuzzTest 0 30 300
fi
[ "${1:-}" = "pre" ] && exit 0
# A window manager makes keyboard focus behave like a real desktop (without one, focus is lost after dialogs).
WM=""; command -v openbox >/dev/null 2>&1 && WM="openbox &"
exec xvfb-run -a -s "-screen 0 1600x1000x24" sh -c "$WM sleep 1; exec java -cp build/test-classes:IntegratedTerminal.jar:$MONTOYA com.integratedterminal.SelfTest $*"
