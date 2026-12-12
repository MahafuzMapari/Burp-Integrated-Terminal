@echo off
rem UNTESTED: translation of build.sh. Needs a JDK 21 on PATH (javac, jar).
setlocal
cd /d "%~dp0"
if exist build\classes rmdir /s /q build\classes
if exist build\jar rmdir /s /q build\jar
if exist IntegratedTerminal.jar del IntegratedTerminal.jar
mkdir build\classes build\jar
dir /s /b src\main\java\*.java > build\sources.txt
javac -Xlint:all,-serial --release 21 -cp "libs\*" -d build\classes @build\sources.txt || exit /b 1
xcopy /e /q /y build\classes\* build\jar\ >nul
for %%j in (libs\*.jar) do (
  echo %%j | findstr /i "compileonly" >nul || (pushd build\jar & jar xf "..\..\%%j" & popd)
)
del /q build\jar\META-INF\*.SF build\jar\META-INF\*.RSA build\jar\META-INF\*.DSA build\jar\META-INF\MANIFEST.MF 2>nul
del /s /q build\jar\module-info.class 2>nul
mkdir build\jar\META-INF\services 2>nul
>build\jar\META-INF\services\burp.api.montoya.BurpExtension echo com.integratedterminal.IntegratedTerminalExtension
>build\MANIFEST.MF echo Manifest-Version: 1.0
>>build\MANIFEST.MF echo Created-By: IntegratedTerminal build.bat
jar cfm IntegratedTerminal.jar build\MANIFEST.MF -C build\jar .
echo Built IntegratedTerminal.jar
