@echo off
setlocal
set "WRAPPER_DIR=%~dp0gradle\wrapper"
set "WRAPPER_JAR=%WRAPPER_DIR%\gradle-wrapper.jar"

if not exist "%WRAPPER_JAR%" (
    powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File "%WRAPPER_DIR%\bootstrap.ps1"
    if errorlevel 1 exit /b 1
)

set "JAVA_CMD=java.exe"
if defined JAVA_HOME set "JAVA_CMD=%JAVA_HOME%\bin\java.exe"
"%JAVA_CMD%" -classpath "%WRAPPER_JAR%" org.gradle.wrapper.GradleWrapperMain %*
exit /b %ERRORLEVEL%
