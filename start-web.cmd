@echo off
rem LanCam viewer quick start. Requires only Node.js >= 20.
rem Chinese guide: see README.md. Default port 8080, change via PORT env var.
rem After the server starts, the default browser opens the server URL automatically.
chcp 65001 >nul
cd /d "%~dp0"

where node >nul 2>nul
if errorlevel 1 (
  echo [LanCam] Node.js not found. Please install Node.js 20+ from https://nodejs.org/ and retry.
  echo [LanCam] Or run start-web.ps1 / npm run dev:server instead.
  pause
  exit /b 1
)

if not exist "release\server\index.cjs" (
  echo [LanCam] Missing release\server\index.cjs
  echo [LanCam] Build it first at repo root: npm install , then npm run release
  pause
  exit /b 1
)

if "%PORT%"=="" set "PORT=8080"

echo [LanCam] Starting server on port %PORT%...
echo [LanCam] Browser will open http://localhost:%PORT% in 2 seconds.
echo [LanCam] Press Ctrl+C to stop. Change port via PORT env var, e.g. set PORT=9000
rem Detached helper: wait for server startup, then open the default browser
rem (ping as a ~2s delay: timeout.exe fails on redirected stdin and can be shadowed in Git Bash PATH)
start "" /min cmd /c "ping -n 3 127.0.0.1 >nul && start http://localhost:%PORT%"
node release\server\index.cjs
echo.
echo [LanCam] Server exited.
pause
