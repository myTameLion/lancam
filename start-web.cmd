@echo off
rem LanCam 观众端一键启动（D-013：仅需 Node.js >= 20）
where node >nul 2>nul
if errorlevel 1 (
  echo [LanCam] 未检测到 Node.js，请先安装 https://nodejs.org/（20 以上版本）后重试。
  pause
  exit /b 1
)
cd /d "%~dp0"
if not exist "release\server\index.cjs" (
  echo [LanCam] 缺少 release\server\index.cjs —— 请先在仓库根目录执行 npm install ^&^& npm run release
  pause
  exit /b 1
)
echo [LanCam] 启动中... 默认地址 http://localhost:8080 （可用 PORT 环境变量改端口，Ctrl+C 停止）
node release\server\index.cjs
pause
