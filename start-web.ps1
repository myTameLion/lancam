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

Write-Host "[LanCam] 启动中... 默认地址 http://localhost:8080（可用 PORT 环境变量改端口，Ctrl+C 停止）"
Set-Location $root
node $bundle
