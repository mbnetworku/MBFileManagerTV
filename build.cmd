@echo off
rem Builds the app. Usage: build.cmd assembleDebug   or   build.cmd assembleRelease
set JAVA_HOME=C:\Program Files\Eclipse Adoptium\jdk-17.0.21.9-hotspot
cd /d D:\Android\re2\MBFileManagerTV
call D:\Android\re2\tools\gradle-8.7\bin\gradle.bat %1 -q > build.log 2>&1
echo exit=%ERRORLEVEL% >> build.log
