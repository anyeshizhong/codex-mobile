@echo off
setlocal
cd /d "%~dp0"
if not defined SUIXING_ADB if exist "D:\scrcpy-win64-v3.3.4\adb.exe" set "SUIXING_ADB=D:\scrcpy-win64-v3.3.4\adb.exe"
start "" pythonw.exe "%~dp0pc\app\desktop.pyw" --detect-usb %*
