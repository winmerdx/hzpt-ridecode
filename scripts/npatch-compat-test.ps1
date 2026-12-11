# project : hzpt-ridecode
# file    : scripts\npatch-compat-test.ps1
# created : 2026-12-10
# status  : active
# purpose : npatch 侧兼容性验证（modern API 102 路径）——环境体检 + 日志抓取 + 判据核对。
#           不负责「patch 目标 App」那一步（npatch 的 patch 是 Manager 里的 GUI 流程，
#           或用 patch 模块的 CLI，见 docs\03-build-and-install.md §5）。
# input   : 已连接的安卓设备（adb）、已安装的 npatch（要求 >= v1.0.7）、目标 App、
#           本模块 APK（默认 output\HZPT-RideCodeFix-1.0.0.apk）
# output  : 控制台判据表 + logs\npatch-<时间戳>.log（原始 logcat）+ logs\npatch-<时间戳>-verdict.txt
# depends : C:\Tools\platform-tools\adb.exe（只读工具目录，输出一律写回本项目 logs\）
# usage   :
#   .\scripts\npatch-compat-test.ps1                      # 只体检 + 抓一次启动日志
#   .\scripts\npatch-compat-test.ps1 -InstallModule       # 先装模块 APK 再测
#   .\scripts\npatch-compat-test.ps1 -Serial 192.168.1.5:5555
#
# 判据（modern，不是 legacy）：
#   1) Toast / 日志出现 backend=modern api=102（framework 名来自 getFrameworkName()，未必是 LSPosed）
#   2) SCAN: 项数 = 6
#   3) T1-G 命中行存在（阻断后台超时重启）
#   出现 backend=legacy 或 "Unsupported Xposed LoadedModule API" = npatch 版本不够或路由错。

[CmdletBinding()]
param(
    [string]$Serial = "",
    [string]$ApkPath = "output\HZPT-RideCodeFix-1.0.0.apk",
    [string]$ModulePackage = "io.github.winmerdx.ridecode",
    [string]$TargetPackage = "com.dtdream.publictransit",
    [switch]$InstallModule,
    [int]$SettleSeconds = 15
)

$ErrorActionPreference = "Stop"
$adb = "C:\Tools\platform-tools\adb.exe"
$projRoot = Split-Path -Parent $PSScriptRoot
$ts = Get-Date -Format "yyyyMMdd-HHmmss"
$logFile = Join-Path $projRoot "logs\npatch-$ts.log"
$verdictFile = Join-Path $projRoot "logs\npatch-$ts-verdict.txt"

function A([string[]]$cmdArgs) {
    if ($Serial) { & $adb -s $Serial @cmdArgs } else { & $adb @cmdArgs }
}

$results = New-Object System.Collections.Generic.List[object]
function Check([string]$name, [bool]$pass, [string]$detail) {
    $results.Add([pscustomobject]@{ Check = $name; Result = $(if ($pass) { "PASS" } else { "FAIL" }); Detail = $detail })
    Write-Host ("[{0}] {1} :: {2}" -f $(if ($pass) { "PASS" } else { "FAIL" }), $name, $detail)
}

Write-Host "=== 1. 设备 ==="
$devices = (& $adb devices) | Select-Object -Skip 1 | Where-Object { $_ -match "\sdevice$" }
if (-not $devices) { Write-Host "没有在线设备。插线/授权 USB 调试，或用 adb connect <ip:port>。"; exit 2 }
if (-not $Serial) {
    $Serial = ($devices[0] -split "\s+")[0]
}
Write-Host "device = $Serial"
Check "设备在线" $true $Serial

Write-Host "=== 2. npatch 版本（要求 >= v1.0.7：API 102 modern） ==="
$npatchDump = (A @("shell", "dumpsys", "package", "top.nkbe.npatch")) -join "`n"
if (-not $npatchDump -or $npatchDump -match "Unable to find package") {
    Check "npatch 已安装" $false "top.nkbe.npatch 不存在"
} else {
    $verName = ([regex]::Match($npatchDump, "versionName=(\S+)")).Groups[1].Value
    $verCode = ([regex]::Match($npatchDump, "versionCode=(\d+)")).Groups[1].Value
    $v = [version](($verName -replace "^v", "") -replace "[^0-9.].*$", "")
    $ok = ($v -ge [version]"1.0.7")
    Check "npatch 版本 >= 1.0.7" $ok "versionName=$verName versionCode=$verCode（<1.0.7 时本模块会被判 UNSUPPORTED）"
}

Write-Host "=== 3. 目标 App ==="
$targetDump = (A @("shell", "dumpsys", "package", $TargetPackage)) -join "`n"
$tVer = ([regex]::Match($targetDump, "versionName=(\S+)")).Groups[1].Value
$tCode = ([regex]::Match($targetDump, "versionCode=(\d+)")).Groups[1].Value
$tPath = ([regex]::Match($targetDump, "codePath=(\S+)")).Groups[1].Value
Check "目标 App 存在" ([bool]$tVer) "version=$tVer code=$tCode path=$tPath"
$patched = $targetDump -match "npatch"
Write-Host ("     目标 App 是否 npatch-patched（看 dumpsys 里有无 npatch 元数据）: {0}" -f $patched)
if (-not $patched) {
    Write-Host "     -> 还没 patch。先在 npatch Manager 里对 $TargetPackage 跑一次 patch 并安装 patched 包（docs\03 §5）。"
}

Write-Host "=== 4. 模块 ==="
$apkFull = Join-Path $projRoot $ApkPath
if (-not (Test-Path $apkFull)) { Check "模块 APK 存在" $false $apkFull } else { Check "模块 APK 存在" $true ("{0} ({1} B)" -f $apkFull, (Get-Item $apkFull).Length) }
if ($InstallModule) {
    A @("uninstall", $ModulePackage) | Out-Null
    $out = A @("install", $apkFull)
    Check "模块安装" (($out -join " ") -match "Success") ($out -join " ")
} else {
    $modDump = (A @("shell", "dumpsys", "package", $ModulePackage)) -join "`n"
    $mVer = ([regex]::Match($modDump, "versionName=(\S+)")).Groups[1].Value
    Check "模块已安装" ([bool]$mVer) "installed version=$mVer（未装就加 -InstallModule）"
}

Write-Host "=== 5. 抓日志（强停 -> 启动 -> 等 ${SettleSeconds}s） ==="
A @("logcat", "-c") | Out-Null
A @("shell", "am", "force-stop", $TargetPackage) | Out-Null
Start-Sleep -Milliseconds 800
A @("shell", "monkey", "-p", $TargetPackage, "-c", "android.intent.category.LAUNCHER", "1") | Out-Null
Start-Sleep -Seconds $SettleSeconds
$raw = (A @("logcat", "-d", "-s", "HZPT:V", "NPatch:V", "LSPosedFramework:V", "*:S")) -join "`n"
$raw | Set-Content -Path $logFile -Encoding UTF8
Write-Host "raw logcat -> $logFile"

Write-Host "=== 6. 判据 ==="
$modernHit = $raw -match "backend=modern api=102"
$legacyHit = $raw -match "backend=legacy"
$unsupported = $raw -match "Unsupported Xposed LoadedModule API"
$scanIds = ([regex]::Matches($raw, "SCAN: target (\S+)") | ForEach-Object { $_.Groups[1].Value } | Sort-Object -Unique)
$t1g = $raw -match "T1-G:"
$injToast = $raw -match "toast: HZPT 模块已注入"

Check "注入成功（modern/api102）" $modernHit ("backend=modern api=102 命中" )
Check "未走 legacy" (-not $legacyHit) $(if ($legacyHit) { "出现 backend=legacy —— npatch 判成 legacy 了，检查 module.prop 与 npatch 版本" } else { "无 legacy 行" })
Check "npatch 未报 UNSUPPORTED" (-not $unsupported) $(if ($unsupported) { "日志里有 Unsupported Xposed LoadedModule API" } else { "无该错误" })
Check "SCAN 项数 = 6" ($scanIds.Count -eq 6) ("ids=" + ($scanIds -join ", "))
Check "T1-G 有命中/挂钩记录" $t1g $(if ($t1g) { "存在 T1-G: 行" } else { "没有 T1-G: 行（没挂钩或没触发）" })
Check "注入 Toast 记录" $injToast $(if ($injToast) { "有" } else { "无（子进程/门控关闭时不打）" })

Write-Host "=== 7. 结论 ==="
$failed = $results | Where-Object { $_.Result -eq "FAIL" }
$verdict = if ($failed.Count -eq 0) { "ALL PASS" } else { "FAIL x$($failed.Count)" }
Write-Host $verdict

$report = @()
$report += "npatch 兼容测试 $ts  device=$Serial  verdict=$verdict"
$report += ""
$results | ForEach-Object { $report += ("[{0}] {1} :: {2}" -f $_.Result, $_.Check, $_.Detail) }
$report += ""
$report += "raw logcat: $logFile"
$report -join "`n" | Set-Content -Path $verdictFile -Encoding UTF8
Write-Host "verdict -> $verdictFile"
if ($failed.Count -ne 0) { exit 1 }
