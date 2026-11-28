@echo off
rem LanCam viewer quick start. Requires only Node.js >= 20.
rem Chinese guide: see README.md. Default port 8080, change via PORT env var.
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

echo [LanCam] Starting server... Open http://localhost:8080 in your browser.
echo [LanCam] Press Ctrl+C to stop. Change port via PORT env var, e.g. set PORT=9000
node release\server\index.cjs
echo.
echo [LanCam] Server exited.
pause
