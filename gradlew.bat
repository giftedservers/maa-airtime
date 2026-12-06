@echo off
setlocal

set GRADLE_VERSION=8.13
set EXPECTED_SHA256=20f1b1176237254a6fc204d8434196fa11a4cfb387567519c61556e8710aed78

if defined GRADLE_USER_HOME (
  set GRADLE_BASE=%GRADLE_USER_HOME%\maa-airtime-agent
) else (
  set GRADLE_BASE=%USERPROFILE%\.gradle\maa-airtime-agent
)

set GRADLE_DIST=%GRADLE_BASE%\gradle-%GRADLE_VERSION%
set GRADLE_BIN=%GRADLE_DIST%\bin\gradle.bat
set GRADLE_ZIP=%GRADLE_BASE%\gradle-%GRADLE_VERSION%-bin.zip

where powershell >nul 2>nul
if %ERRORLEVEL% NEQ 0 (
  echo PowerShell is required to verify the Gradle distribution checksum.
  exit /b 1
)

if exist "%GRADLE_ZIP%" (
  powershell -NoProfile -ExecutionPolicy Bypass -Command "$h=(Get-FileHash -Algorithm SHA256 -LiteralPath '%GRADLE_ZIP%').Hash.ToLower(); if ($h -ne '%EXPECTED_SHA256%') { exit 1 }"
  if errorlevel 1 (
    echo Cached Gradle archive failed SHA-256 verification. Removing it.
    del /f /q "%GRADLE_ZIP%" >nul 2>nul
    if exist "%GRADLE_DIST%" rmdir /s /q "%GRADLE_DIST%"
  )
) else (
  if exist "%GRADLE_DIST%" rmdir /s /q "%GRADLE_DIST%"
)

if not exist "%GRADLE_ZIP%" (
  if not exist "%GRADLE_BASE%" mkdir "%GRADLE_BASE%"
  echo Downloading Gradle %GRADLE_VERSION%...
  powershell -NoProfile -ExecutionPolicy Bypass -Command "Invoke-WebRequest -UseBasicParsing -Uri 'https://services.gradle.org/distributions/gradle-%GRADLE_VERSION%-bin.zip' -OutFile '%GRADLE_ZIP%'"
  if errorlevel 1 exit /b 1

  powershell -NoProfile -ExecutionPolicy Bypass -Command "$h=(Get-FileHash -Algorithm SHA256 -LiteralPath '%GRADLE_ZIP%').Hash.ToLower(); if ($h -ne '%EXPECTED_SHA256%') { exit 1 }"
  if errorlevel 1 (
    echo Downloaded Gradle archive failed SHA-256 verification. Refusing to execute it.
    del /f /q "%GRADLE_ZIP%" >nul 2>nul
    exit /b 1
  )
)

if not exist "%GRADLE_BIN%" (
  powershell -NoProfile -ExecutionPolicy Bypass -Command "Expand-Archive -Path '%GRADLE_ZIP%' -DestinationPath '%GRADLE_BASE%' -Force"
  if errorlevel 1 exit /b 1
)

call "%GRADLE_BIN%" %*
exit /b %ERRORLEVEL%
