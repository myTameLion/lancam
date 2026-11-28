# LanCam 一键回归（契约驱动开发规范第 4 步）
# 用法：pwsh ./scripts/check-all.ps1 [-Fast]
#   -Fast：跳过 Android assembleDebug（仅跑单测），用于日常快速回归
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$failures = @()

function Step($name, $scriptBlock) {
  Write-Host "`n=== [$name] ===" -ForegroundColor Cyan
  try { & $scriptBlock; Write-Host "[$name] PASS" -ForegroundColor Green }
  catch { Write-Host "[$name] FAIL`n$_" -ForegroundColor Red; $script:failures += $name }
}

Step "契约完整性" {
  if (-not (Test-Path "$root/shared/VERSION")) { throw "shared/VERSION 缺失" }
  foreach ($m in @("server", "web", "android/lan-stream-sdk", "android/app")) {
    $readme = "$root/$m/README.md"
    if (Test-Path $readme) {
      $hasVer = Select-String -Path $readme -Pattern "契约版本" -Quiet
      if (-not $hasVer) { throw "$m/README.md 未登记契约版本" }
    }
  }
}

Step "server 构建+测试" {
  Push-Location "$root/server"
  npm run build
  if ($LASTEXITCODE -ne 0) { Pop-Location; throw "server build 失败" }
  npm run test
  if ($LASTEXITCODE -ne 0) { Pop-Location; throw "server test 失败" }
  Pop-Location
}

Step "web 构建+测试" {
  Push-Location "$root/web"
  npm run build
  if ($LASTEXITCODE -ne 0) { Pop-Location; throw "web build 失败" }
  npm run test
  if ($LASTEXITCODE -ne 0) { Pop-Location; throw "web test 失败" }
  Pop-Location
}

$gradleAvailable = Test-Path "$root/android/gradlew.bat"
if (-not $env:LANCAM_SKIP_ANDROID -and $gradleAvailable) {
  Step "android 单元测试" {
    Push-Location "$root/android"
    $gradlew = if ($IsWindows -or $env:OS -like "*Windows*") { ".\gradlew.bat" } else { "./gradlew" }
    & $gradlew --no-daemon :lan-stream-sdk:testDebugUnitTest :app:testDebugUnitTest
    if ($LASTEXITCODE -ne 0) { Pop-Location; throw "android 单测失败" }
    Pop-Location
  }
  if (-not $Fast) {
    Step "android assembleDebug" {
      Push-Location "$root/android"
      $gradlew = if ($IsWindows -or $env:OS -like "*Windows*") { ".\gradlew.bat" } else { "./gradlew" }
      & $gradlew --no-daemon :app:assembleDebug
      if ($LASTEXITCODE -ne 0) { Pop-Location; throw "assembleDebug 失败" }
      Pop-Location
    }
  }
} else {
  Write-Host "`n[android] 跳过（LANCAM_SKIP_ANDROID 或 gradlew 未就绪）" -ForegroundColor Yellow
}

Write-Host "`n────────────────────────────"
if ($failures.Count -gt 0) {
  Write-Host "回归失败：$($failures -join ', ')" -ForegroundColor Red
  exit 1
}
Write-Host "全部通过 ✅" -ForegroundColor Green
