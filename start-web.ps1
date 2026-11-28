# LanCam 观众端一键启动（D-013：仅需 Node.js >= 20）
$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }
$root = Split-Path -Parent $MyInvocation.MyCommand.Path

$node = Get-Command node -ErrorAction SilentlyContinue
if (-not $node) { Write-Host "[LanCam] 未检测到 Node.js，请先安装 https://nodejs.org/（20 以上版本）" -ForegroundColor Red; exit 1 }

$bundle = Join-Path $root "release/server/index.cjs"
if (-not (Test-Path $bundle)) {
  Write-Host "[LanCam] 缺少 release/server/index.cjs —— 请先在仓库根目录执行: npm install && npm run release" -ForegroundColor Yellow
  exit 1
}

$port = if ($env:PORT) { $env:PORT } else { "8080" }
Write-Host "[LanCam] 启动中... 2 秒后浏览器自动打开 http://localhost:$port（Ctrl+C 停止）"

# 后台延时 2s 用默认浏览器打开服务器地址（隐藏辅助进程，不阻塞 server 前台运行）
Start-Process powershell -WindowStyle Hidden -ArgumentList '-NoProfile', '-Command', "Start-Sleep -Seconds 2; Start-Process 'http://localhost:$port'"

Set-Location $root
node $bundle
