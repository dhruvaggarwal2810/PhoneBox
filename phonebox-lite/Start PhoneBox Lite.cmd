@echo off
setlocal
cd /d "%~dp0"
title PhoneBox Lite
set "PLAYWRIGHT_BROWSERS_PATH=%LOCALAPPDATA%\ms-playwright"
set pythonRunner=python
py -3 -V >nul 2>nul
if not errorlevel 1 set pythonRunner=py -3
%pythonRunner% -c "import urllib.request,json,sys; r=json.loads(urllib.request.urlopen('http://127.0.0.1:8780/health',timeout=0.5).read()); sys.exit(0 if r.get('app')=='phonebox-lite' else 1)" >nul 2>nul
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
set setupFlag=
if not exist ".local\connection.json" set setupFlag=--open-setup
%pythonRunner% -u server.py %setupFlag%
echo.
echo PhoneBox Lite has stopped. If Python was not found, install Python 3 first.
pause
