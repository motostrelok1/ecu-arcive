@echo off
chcp 65001 >nul
cd /d "%~dp0"
set "TEMP=%CD%\.local-tmp"
set "TMP=%TEMP%"
if not exist "%TEMP%" mkdir "%TEMP%"
py -3.12 -X utf8 tools\install_personal_server.py --install
pause
