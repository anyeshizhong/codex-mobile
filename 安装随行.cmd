@echo off
setlocal
cd /d "%~dp0"
if not defined SUIXING_ADB if exist "D:\scrcpy-win64-v3.3.4\adb.exe" set "SUIXING_ADB=D:\scrcpy-win64-v3.3.4\adb.exe"
python -B -X utf8 pc\app\install_phone.py
if errorlevel 1 pause
