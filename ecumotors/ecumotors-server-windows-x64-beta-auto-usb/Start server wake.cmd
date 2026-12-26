@echo off
chcp 65001 >nul
cd /d "%~dp0"
set "TEMP=%CD%\.local-tmp"
set "TMP=%TEMP%"
if not exist "%TEMP%" mkdir "%TEMP%"
".venv\Scripts\python.exe" -X utf8 -m server.launcher --mode voice --server-wake-name
pause
