@echo off
setlocal enabledelayedexpansion
title DocWorkspace - Android install
cd /d "%~dp0"

echo ============================================
echo   DocWorkspace for Android - one-click setup
echo ============================================
echo.

set "APK=%~dp0DocWorkspace.apk"
if not exist "%APK%" (
  echo [X] DocWorkspace.apk is missing from this folder.
  echo     Keep this script next to the APK and run it again.
  pause
  exit /b 1
)

rem --- find adb: PATH first, then the usual Android SDK location ------------
set "ADB="
where adb >nul 2>nul && set "ADB=adb"
if not defined ADB (
  for %%D in (
    "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
    "%ANDROID_HOME%\platform-tools\adb.exe"
    "%ANDROID_SDK_ROOT%\platform-tools\adb.exe"
  ) do (
    if exist "%%~D" if not defined ADB set "ADB=%%~D"
  )
)
if not defined ADB (
  echo [X] adb was not found, so this PC cannot install over USB.
  echo.
  echo     Easiest route instead:
  echo       1. Copy DocWorkspace.apk to the phone
  echo          ^(USB cable, Google Drive, or send it to yourself^).
  echo       2. Tap the file on the phone and choose Install.
  echo       3. If Android asks, allow "Install unknown apps" for that app.
  echo.
  pause
  exit /b 1
)
echo [1/4] adb found: %ADB%

rem --- is a phone connected and authorised? --------------------------------
set "DEVICES="
for /f "skip=1 tokens=1,2" %%A in ('"%ADB%" devices') do (
  if not "%%A"=="" if /i not "%%B"=="offline" if /i not "%%B"=="unauthorized" set "DEVICES=%%A"
)
if not defined DEVICES (
  echo [X] No phone detected.
  echo.
  echo     - Plug the phone in with a USB cable.
  echo     - On the phone: Settings ^> Developer options ^> USB debugging = On.
  echo     - Tap "Allow" on the "Allow USB debugging?" prompt.
  echo     - Run this file again.
  echo.
  echo     No cable? Copy DocWorkspace.apk to the phone and tap it.
  echo.
  pause
  exit /b 1
)
echo [2/4] Phone detected: !DEVICES!

echo [3/4] Installing DocWorkspace...
"%ADB%" install -r "%APK%"
if errorlevel 1 (
  echo.
  echo [X] Install failed. If the phone already has a build signed with a
  echo     different key, uninstall it first:
  echo       "%ADB%" uninstall com.docworkspace.app
  echo     then run this file again.
  pause
  exit /b 1
)

echo [4/4] Starting DocWorkspace on the phone...
"%ADB%" shell monkey -p com.docworkspace.app -c android.intent.category.LAUNCHER 1 >nul 2>nul

echo.
echo Done. DocWorkspace is installed and should be opening on the phone.
echo Next: on this PC open DocWorkspace, go to Devices, click "Pair a phone",
echo then scan the code with the phone.
echo.
pause
