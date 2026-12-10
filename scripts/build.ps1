<#
  project : hzpt-ridecode (LSPosed module for com.dtdream.publictransit)
  purpose : 主构建入口。导出工具变量 → 调 scripts/build.py → 自动跑 scripts/verify.py。
  input   : $env:LSPOSED_TOOLS（缺则报错退出）、src/、scripts/build.py
  output  : output\HZPT-RideCodeFix-<ver>.apk + logs\build-*.out.txt + logs\verify-*.out.txt
  usage   : .\scripts\build.ps1 [-Clean] [-SkipVerify]

  两个沙箱约束带来的写法（不是风格选择）：
  1) 子进程不能用管道捕获输出（named pipe denied）→ 一律 Start-Process + 重定向到文件。
  2) 该组合下 Process.ExitCode 不可靠 → 让 build.py / verify.py 把退出码写进
     cache\build-status.txt / cache\verify-status.txt，本脚本读文件判定成败。
#>
[CmdletBinding()]
param(
    [switch]$Clean,
    [switch]$SkipVerify
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

# 中文输出统一走 UTF-8，否则 GBK 代码页会把报告显示成乱码。
try {
    [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
    $env:PYTHONIOENCODING = 'utf-8'
} catch { }

function Fail([string]$message) {
    Write-Host ''
    Write-Host "ERROR: $message" -ForegroundColor Red
    exit 1
}

function Show-Log([string]$path) {
    if (Test-Path $path) {
        Get-Content $path -Encoding UTF8 | ForEach-Object { Write-Host $_ }
    }
}

# ---------------------------------------------------------------- 1) 工具根目录
if (-not $env:LSPOSED_TOOLS) {
    $env:LSPOSED_TOOLS = [Environment]::GetEnvironmentVariable('LSPOSED_TOOLS', 'User')
}
if (-not $env:LSPOSED_TOOLS) {
    Fail "环境变量 LSPOSED_TOOLS 未设置。先执行: [Environment]::SetEnvironmentVariable('LSPOSED_TOOLS','C:\Tools\Lsposed','User')，或 . 'C:\Tools\Lsposed\env\set-tools-env.ps1' 后重试。"
}
if (-not (Test-Path $env:LSPOSED_TOOLS)) {
    Fail "LSPOSED_TOOLS 指向的目录不存在: $env:LSPOSED_TOOLS"
}

$envScript = Join-Path $env:LSPOSED_TOOLS 'env\set-tools-env.ps1'
if (Test-Path $envScript) {
    . $envScript
} else {
    Write-Host "tools   : $env:LSPOSED_TOOLS（无 set-tools-env.ps1，回落到 tools.json）" -ForegroundColor Yellow
}
Write-Host "tools   : $env:LSPOSED_TOOLS" -ForegroundColor DarkGray

# ---------------------------------------------------------------- 2) Python
$python = $null
$cmd = Get-Command python -ErrorAction SilentlyContinue
if ($cmd) { $python = $cmd.Source }
if (-not $python) {
    $cmd = Get-Command py -ErrorAction SilentlyContinue
    if ($cmd) { $python = $cmd.Source }
}
if (-not $python) { Fail '找不到 python（PATH 里没有 python/py）。构建脚本依赖 Python 3。' }

$root    = Split-Path $PSScriptRoot -Parent
$logsDir = Join-Path $root 'logs'
$cacheDir = Join-Path $root 'cache'
if (-not (Test-Path $logsDir))  { New-Item -ItemType Directory -Path $logsDir  | Out-Null }
if (-not (Test-Path $cacheDir)) { New-Item -ItemType Directory -Path $cacheDir | Out-Null }
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'

# ---------------------------------------------------------------- 3) 构建
$buildPy  = Join-Path $PSScriptRoot 'build.py'
$buildLog = Join-Path $logsDir "build-$stamp.out.txt"
$buildStatus = Join-Path $cacheDir 'build-status.txt'

if (Test-Path $buildStatus) { Remove-Item $buildStatus -Force }
$buildArgs = @($buildPy)
if ($Clean) { $buildArgs += '--clean' }

Write-Host ''
Write-Host '=== build ===' -ForegroundColor Cyan
$null = Start-Process -FilePath $python -ArgumentList $buildArgs -NoNewWindow -Wait `
    -RedirectStandardOutput $buildLog -RedirectStandardError ($buildLog + '.err')
Show-Log $buildLog
Show-Log ($buildLog + '.err')

if (-not (Test-Path $buildStatus)) {
    Fail "构建未产出状态文件（脚本可能异常退出）。日志: $buildLog"
}
$buildCode = [int]((Get-Content $buildStatus -Raw -Encoding UTF8).Trim())
if ($buildCode -ne 0) {
    Fail "构建失败（exit=$buildCode）。完整日志: $buildLog"
}

# ---------------------------------------------------------------- 4) 自检
if ($SkipVerify) {
    Write-Host '（已跳过 verify）' -ForegroundColor Yellow
    exit 0
}

$verifyPy     = Join-Path $PSScriptRoot 'verify.py'
$verifyLog    = Join-Path $logsDir "verify-$stamp.out.txt"
$verifyStatus = Join-Path $cacheDir 'verify-status.txt'

if (Test-Path $verifyStatus) { Remove-Item $verifyStatus -Force }

Write-Host ''
Write-Host '=== verify ===' -ForegroundColor Cyan
$null = Start-Process -FilePath $python -ArgumentList @($verifyPy) -NoNewWindow -Wait `
    -RedirectStandardOutput $verifyLog -RedirectStandardError ($verifyLog + '.err')
Show-Log $verifyLog
Show-Log ($verifyLog + '.err')

if (-not (Test-Path $verifyStatus)) {
    Fail "自检未产出状态文件。日志: $verifyLog"
}
$verifyCode = [int]((Get-Content $verifyStatus -Raw -Encoding UTF8).Trim())
if ($verifyCode -ne 0) {
    Fail "自检失败（exit=$verifyCode）。日志: $verifyLog"
}

Write-Host ''
Write-Host 'DONE.' -ForegroundColor Green
exit 0
