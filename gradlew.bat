@echo off
setlocal
set "COMPOSE_EPUB_WRAPPER_DIR=%~dp0gradle\wrapper"
set "WRAPPER_JAR=%COMPOSE_EPUB_WRAPPER_DIR%\gradle-wrapper.jar"

if not exist "%WRAPPER_JAR%" (
    powershell -NoProfile -Command "$ErrorActionPreference = 'Stop'; $path = Join-Path $env:COMPOSE_EPUB_WRAPPER_DIR 'gradle-wrapper.jar'; $tmp = $path + '.' + [Guid]::NewGuid(); try { Invoke-WebRequest -UseBasicParsing -TimeoutSec 30 -Uri 'https://raw.githubusercontent.com/gradle/gradle/v8.14.0/gradle/wrapper/gradle-wrapper.jar' -OutFile $tmp; if ((Get-FileHash $tmp -Algorithm SHA256).Hash -ne '7d3a4ac4de1c32b59bc6a4eb8ecb8e612ccd0cf1ae1e99f66902da64df296172') { throw 'Gradle Wrapper SHA-256' }; Move-Item -Force $tmp $path } finally { if (Test-Path $tmp) { Remove-Item $tmp } }"
    if errorlevel 1 exit /b 1
)

set "JAVA_CMD=java.exe"
if defined JAVA_HOME set "JAVA_CMD=%JAVA_HOME%\bin\java.exe"
"%JAVA_CMD%" -classpath "%WRAPPER_JAR%" org.gradle.wrapper.GradleWrapperMain %*
exit /b %ERRORLEVEL%
