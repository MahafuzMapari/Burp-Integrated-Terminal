#!/usr/bin/env bash
# Offline build: needs only a JDK 21 (javac + jar). Output: IntegratedTerminal.jar
set -euo pipefail
cd "$(dirname "$0")"
rm -rf build/classes build/jar IntegratedTerminal.jar
mkdir -p build/classes build/jar

# compile against everything in libs/ (the Burp API and annotations are compile-only)
javac -Xlint:all,-serial --release 21 -cp "libs/*" -d build/classes $(find src/main/java -name '*.java')

# shade: our classes + runtime libraries (NOT the Burp API, which Burp provides)
cp -r build/classes/. build/jar/
for j in libs/*.jar; do
  case "$j" in *compileonly*) continue;; esac
  (cd build/jar && jar xf "../../$j")
done
rm -rf build/jar/META-INF/*.SF build/jar/META-INF/*.RSA build/jar/META-INF/*.DSA build/jar/META-INF/MANIFEST.MF
find build/jar -name module-info.class -delete
mkdir -p build/jar/META-INF/services
echo "com.integratedterminal.IntegratedTerminalExtension" > build/jar/META-INF/services/burp.api.montoya.BurpExtension
cp LICENSE build/jar/META-INF/LICENSE-IntegratedTerminal.txt 2>/dev/null || true
printf 'Manifest-Version: 1.0\nCreated-By: IntegratedTerminal build.sh\nImplementation-Title: Integrated Terminal\nImplementation-Version: 1.0.0\n' > build/MANIFEST.MF
jar cfm IntegratedTerminal.jar build/MANIFEST.MF -C build/jar .
echo "Built IntegratedTerminal.jar ($(du -h IntegratedTerminal.jar | cut -f1))"
