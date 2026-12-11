# project : hzpt-ridecode
# file    : scripts\capture-live.ps1
# created : 2026-12-11
# status  : active
# purpose : 真机取证抓取器（**开发者工具，不进入模块、不影响用户**）。
#           起一个持续 logcat 落盘到 logs\live-*.log，跑完自动做两件事：
#             1) 证明「这段日志发生在模块安装之后」（比对 dumpsys lastUpdateTime 与日志首行时间）；
#             2) 抽出 T1-A / T1-B / T1-G / heal / scan 的关键行，打印摘要。
#           背景：2026-12-11 那次「闲置 10 分钟后点乘车码」的实测，命中行被 logcat 环形缓冲滚掉了，
#                 没法留证。以后做长窗口测试，先跑这个脚本，再操作手机。
# input   : 已连接设备（adb）；可选 -Serial；可选 -Seconds（默认 600 秒）
# output  : logs\live-<时间戳>.log（原始）+ logs\live-<时间戳>-summary.md（摘要与校验）
# depends : C:\Tools\platform-tools\adb.exe（只读工具目录；产物只写本项目 logs\）
# usage   :
#   .\scripts\capture-live.ps1                      # 抓 10 分钟，并自动强停+启动一次目标 App
#   .\scripts\capture-live.ps1 -Seconds 900 -NoLaunch
#   .\scripts\capture-live.ps1 -Serial 4b94c743 -Seconds 60
#
# 抓取期间正常操作手机即可；到点（或 Ctrl+C）自动收尾并给摘要。

[CmdletBinding()]
param(
    [string]$Serial = "",
    [int]$Seconds = 600,
    [switch]$NoLaunch,
    [string]$TargetPackage = "com.dtdream.publictransit",
    [string]$ModulePackage = "io.github.winmerdx.ridecode"
)

$ErrorActionPreference = "Stop"
$adb = "C:\Tools\platform-tools\adb.exe"
$projRoot = Split-Path -Parent $PSScriptRoot
$logsDir = Join-Path $projRoot "logs"
$ts = Get-Date -Format "yyyyMMdd-HHmmss"
$logFile = Join-Path $logsDir "live-$ts.log"
$sumFile = Join-Path $logsDir "live-$ts-summary.md"

function A([string[]]$cmdArgs) {
    if ($Serial) { & $adb -s $Serial @cmdArgs } else { & $adb @cmdArgs }
}

if (-not (Test-Path $logsDir)) { New-Item -ItemType Directory -Path $logsDir | Out-Null }

# ---------------------------------------------------------------- 0) 设备
$devices = (& $adb devices) | Select-Object -Skip 1 | Where-Object { $_ -match "\sdevice$" }
if (-not $devices) {
    Write-Host "没有在线设备：插线并允许 USB 调试，或先 adb connect <ip:port>。" -ForegroundColor Red
    exit 2
}
if (-not $Serial) { $Serial = ($devices[0] -split "\s+")[0] }
Write-Host "device = $Serial"

# ---------------------------------------------------------------- 1) 模块安装时间（用于事后自证）
$modDump = (A @("shell", "dumpsys", "package", $ModulePackage)) -join "`n"
$modVersion = ([regex]::Match($modDump, "versionName=(\S+)")).Groups[1].Value
$modUpdated = ([regex]::Match($modDump, "lastUpdateTime=([\d\-: ]+)")).Groups[1].Value
if (-not $modVersion) {
    Write-Host "警告：设备上没有 $ModulePackage（日志里不会有 HZPT 行）" -ForegroundColor Yellow
}
Write-Host ("module  = {0}（{1} 安装/更新）" -f $modVersion, $modUpdated)

# ---------------------------------------------------------------- 2) 开始抓取
A @("logcat", "-c") | Out-Null
$argList = @()
if ($Serial) { $argList += @("-s", $Serial) }
$argList += @("logcat", "-v", "time", "-s", "HZPT:V", "NPatch:V", "*:S")
$proc = Start-Process -FilePath $adb -ArgumentList $argList -NoNewWindow -PassThru `
    -RedirectStandardOutput $logFile

if (-not $NoLaunch) {
    Start-Sleep -Milliseconds 600
    A @("shell", "am", "force-stop", $TargetPackage) | Out-Null
    Start-Sleep -Milliseconds 800
    A @("shell", "monkey", "-p", $TargetPackage, "-c", "android.intent.category.LAUNCHER", "1") 2>$null | Out-Null
    Write-Host "已强停并启动 $TargetPackage，开始抓取…"
}

Write-Host ("抓取中：{0} 秒（可 Ctrl+C 提前结束）。现在可以正常操作手机，例如：进乘车码 → 回桌面 → 等一会儿 → 再点快捷方式。" -f $Seconds)
$deadline = (Get-Date).AddSeconds($Seconds)
try {
    while ((Get-Date) -lt $deadline -and -not $proc.HasExited) {
        Start-Sleep -Milliseconds 500
    }
} finally {
    if (-not $proc.HasExited) {
        try { Stop-Process -Id $proc.Id -Force } catch { }
    }
}

# ---------------------------------------------------------------- 3) 收尾与校验
$lines = @()
if (Test-Path $logFile) { $lines = Get-Content $logFile -Encoding UTF8 }

$firstTs = ($lines | Where-Object { $_ -match "^\d\d-\d\d \d\d:\d\d:\d\d" } | Select-Object -First 1)
$firstShort = if ($firstTs) { $firstTs.Substring(0, 18) } else { "（无日志）" }

# 模块更新时间的格式是 2026-12-11 09:11:24，日志首行是 12-11 09:11:27.483
$postInstall = "无法判定（缺时间）"
if ($firstTs -and $modUpdated) {
    try {
        $mtime = [datetime]::ParseExact($modUpdated, "yyyy-MM-dd HH:mm:ss", $null)
        # 日志行只有 月-日，补上年份后比较；容差 2 秒（dumpsys 与 logcat 的秒级取整）
        $ltime = [datetime]::ParseExact(
            ("{0}-{1}" -f $mtime.Year, $firstTs.Substring(0, 14).TrimEnd()),
            "yyyy-MM-dd HH:mm:ss", $null)
        $postInstall = if ($ltime -ge $mtime.AddSeconds(-2)) {
            "✅ 日志晚于模块安装（$($mtime.ToString('yyyy-MM-dd HH:mm:ss')) → $firstShort）"
        } else {
            "❌ 日志早于模块安装！这段日志不是本次装包产生的（$($mtime.ToString('yyyy-MM-dd HH:mm:ss')) vs $firstShort）"
        }
    } catch {
        $postInstall = "无法判定（$($_.Exception.Message)）"
    }
}

$patterns = @{
    "注入"   = "backend=modern|backend=legacy|module="
    "扫描"   = "scan: rounds=|SCAN: target"
    "自愈"   = "heal:"
    "T1-A"  = "T1-A:"
    "T1-B"  = "T1-B:"
    "T1-G"  = "T1-G:|T\.bg\.restart|阻断后台超时重启"
    "登录"   = "login: 判定"
    "异常"   = "HZPT ERROR|WARN"
}
$sections = foreach ($k in $patterns.Keys) {
    $hit = $lines | Select-String -Pattern $patterns[$k] | ForEach-Object { $_.Line.Trim() } | Select-Object -Unique
    [pscustomobject]@{ 类别 = $k; 条数 = @($hit).Count; 样本 = (@($hit) | Select-Object -First 6) -join "`n" }
}

$summary = @()
$summary += "# 真机取证摘要 ($ts)"
$summary += ""
$summary += "- 设备：$Serial"
$summary += "- 模块：$modVersion（$modUpdated 安装/更新）"
$summary += "- 抓取时长：$Seconds 秒；原始日志：``$([System.IO.Path]::GetFileName($logFile))``（$([math]::Round((Get-Item $logFile).Length/1024,1)) KB / $($lines.Count) 行）"
$summary += "- 时序自证：$postInstall"
$summary += ""
$summary += "| 类别 | 条数 |"
$summary += "| --- | --- |"
foreach ($s in $sections) { $summary += ("| {0} | {1} |" -f $s.类别, $s.条数) }
$summary += ""
foreach ($s in $sections) {
    if ($s.条数 -gt 0) {
        $summary += "## $($s.类别)"
        $summary += '```'
        $summary += $s.样本
        $summary += '```'
        $summary += ""
    }
}
$summary -join "`n" | Set-Content $sumFile -Encoding UTF8

Write-Host ""
Write-Host "=== 摘要 ==="
Write-Host $postInstall
$sections | Format-Table 类别, 条数 -AutoSize | Out-String -Width 60 | Write-Host
Write-Host "原始日志: $logFile"
Write-Host "摘要    : $sumFile"
if ($postInstall -like "❌*") { exit 1 }
