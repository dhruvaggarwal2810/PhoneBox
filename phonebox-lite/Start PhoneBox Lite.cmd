@echo off
setlocal
cd /d "%~dp0"
title PhoneBox Lite
powershell.exe -NoProfile -NonInteractive -Command "try { $r=Invoke-RestMethod 'http://127.0.0.1:8780/health' -TimeoutSec 2; if ($r.app -eq 'phonebox-lite') { exit 0 } } catch {}; exit 1"
if not errorlevel 1 exit /b 0
where node >nul 2>nul
if errorlevel 1 (
    echo Install Node.js on the desktop, then run this launcher again.
    pause
    exit /b 1
)
if not exist "node_modules\playwright\index.js" call npm ci --no-audit --no-fund
if errorlevel 1 (
    echo Desktop browser dependencies could not be installed.
    pause
    exit /b 1
)
node -e "const fs=require('fs');process.exit(fs.existsSync(require('playwright').chromium.executablePath())?0:1)"
if errorlevel 1 call npx playwright install chromium
if errorlevel 1 (
    echo The desktop renderer could not be installed.
    pause
    exit /b 1
)
set pythonRunner=python
where py >nul 2>nul
if not errorlevel 1 set pythonRunner=py -3
set setupFlag=
if not exist ".local\connection.json" set setupFlag=--open-setup
%pythonRunner% server.py %setupFlag%
echo.
echo PhoneBox Lite has stopped. If Python was not found, install Python 3 first.
pause
