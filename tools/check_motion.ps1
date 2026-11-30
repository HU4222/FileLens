# 动效标准 v2 检查（Windows 版，与 tools/check_motion.sh 同规则）
# 用法：powershell -File tools/check_motion.ps1   （构建前跑一次，退出码非 0 不许提交）
$ErrorActionPreference = "Stop"
Set-Location (Join-Path $PSScriptRoot "..")
$src = "app/src/main/java"
$fail = 0

function Nodes($path, $pattern) {
    return @(Select-String -Path $path -Pattern $pattern -AllMatches -ErrorAction SilentlyContinue)
}

Write-Output "== 1. 裸数字时长"
$hit = Nodes "$src\com\spacelens\app\*\*.kt" "tween\(\s*[0-9]"
$hit += Nodes "$src\com\spacelens\app\*.kt" "tween\(\s*[0-9]"
if ($hit.Count -gt 0) { $hit | ForEach-Object { "  $($_.Filename):$($_.LineNumber)" }; Write-Output "FAIL: 时长必须用 MotionDurations"; $fail = 1 } else { Write-Output "OK" }

Write-Output "== 2. 已废弃曲线"
$hit = Nodes "$src\com\spacelens\app\*\*.kt" "Ease\s*(::|\.)\s*(outCubic|inCubic|inOutSoft|inOutCubic|outExpo)"
$hit += Nodes "$src\com\spacelens\app\*.kt" "Ease\s*(::|\.)\s*(outCubic|inCubic|inOutSoft|inOutCubic|outExpo)"
if ($hit.Count -gt 0) { $hit | ForEach-Object { "  $($_.Filename):$($_.LineNumber): $($_.Line.Trim())" }; Write-Output "FAIL: 改用 apple / softOut / linear / mirror"; $fail = 1 } else { Write-Output "OK" }

Write-Output "== 3. 曲线封闭集"
$used = @()
Get-ChildItem -Path $src -Recurse -Filter *.kt | ForEach-Object {
    $m = [regex]::Matches((Get-Content $_.FullName -Raw -Encoding UTF8), "Ease\s*(::|\.)\s*([a-zA-Z]+)")
    foreach ($x in $m) { $used += $x.Groups[2].Value }
}
$used = $used | Sort-Object -Unique
Write-Output ("在用曲线: " + ($used -join " "))
foreach ($c in $used) {
    if ($c -notin @("apple", "softOut", "linear", "mirror")) { Write-Output "FAIL: 曲线 $c 不在封闭集"; $fail = 1 }
}
if ($fail -eq 0) { Write-Output "OK" }

Write-Output "== 4. Ease 对象没有新增 easing"
$motion = Get-Content "$src\com\spacelens\app\ui\Motion.kt" -Raw -Encoding UTF8
$block = [regex]::Match($motion, "(?s)object Ease \{.*?\n\}").Value
$funs = [regex]::Matches($block, "(?m)^\s+fun ([a-zA-Z]+)\(") | ForEach-Object { $_.Groups[1].Value } | Sort-Object -Unique
$allowed = @("linear", "apple", "softOut", "mirror", "outCubic", "inCubic", "inOutSoft", "inOutCubic", "outExpo")
$extra = $funs | Where-Object { $_ -notin $allowed }
if ($extra) { Write-Output ("  " + ($extra -join ", ")); Write-Output "FAIL: 新增曲线需先改 docs/MOTION.md"; $fail = 1 } else { Write-Output ("OK（" + ($funs -join " / ") + "）") }

Write-Output ""
if ($fail -ne 0) { Write-Output "check_motion: FAILED"; exit 1 }
Write-Output "check_motion: PASSED"
exit 0
