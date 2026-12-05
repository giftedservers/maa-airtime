@echo off
setlocal
set GRADLE_VERSION=8.9
if defined GRADLE_USER_HOME (
  set GRADLE_BASE=%GRADLE_USER_HOME%\maa-airtime-agent
) else (
  set GRADLE_BASE=%USERPROFILE%\.gradle\maa-airtime-agent
)
set GRADLE_BIN=%GRADLE_BASE%\gradle-%GRADLE_VERSION%\bin\gradle.bat
if exist "%GRADLE_BIN%" goto run
where gradle >nul 2>nul
if %ERRORLEVEL% EQU 0 (
  gradle %*
  exit /b %ERRORLEVEL%
)
where powershell >nul 2>nul
if %ERRORLEVEL% NEQ 0 (
  echo Gradle is not installed and PowerShell is unavailable. Open this project in Android Studio or install Gradle 8.9.
  exit /b 1
)
if not exist "%GRADLE_BASE%" mkdir "%GRADLE_BASE%"
set GRADLE_ZIP=%GRADLE_BASE%\gradle-%GRADLE_VERSION%-bin.zip
echo Downloading Gradle %GRADLE_VERSION% (first build only)...
powershell -NoProfile -ExecutionPolicy Bypass -Command "Invoke-WebRequest -Uri 'https://services.gradle.org/distributions/gradle-%GRADLE_VERSION%-bin.zip' -OutFile '%GRADLE_ZIP%'"
if %ERRORLEVEL% NEQ 0 exit /b %ERRORLEVEL%
powershell -NoProfile -ExecutionPolicy Bypass -Command "Expand-Archive -Path '%GRADLE_ZIP%' -DestinationPath '%GRADLE_BASE%' -Force"
if %ERRORLEVEL% NEQ 0 exit /b %ERRORLEVEL%
:run
call "%GRADLE_BIN%" %*
exit /b %ERRORLEVEL%
