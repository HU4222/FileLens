#!/usr/bin/env bash
# 动效标准 v2 检查（见 docs/MOTION.md）。构建前跑一次，非零退出不许提交。
#   1. 禁止裸数字时长：tween(300
#   2. 禁止已废弃曲线：Ease::inCubic / inOutSoft / outCubic / inOutCubic / outExpo
#   3. 曲线必须落在封闭集 {apple, softOut, linear, mirror, inOut}
#   4. 禁止新增 easing 函数：Ease 对象里只允许 linear/apple/softOut/mirror/inOut（废弃项带 @Deprecated 白名单）
set -uo pipefail
cd "$(dirname "$0")/.." || exit 2
SRC="app/src/main/java"
fail=0

echo "== 1. 裸数字时长"
hit=$(grep -rnE "tween\(\s*[0-9]" "$SRC" --include=*.kt || true)
if [ -n "$hit" ]; then echo "$hit"; echo "FAIL: 时长必须用 MotionDurations"; fail=1; else echo "OK"; fi

echo "== 2. 已废弃曲线"
hit=$(grep -rnE "Ease\s*(::|\.)\s*(outCubic|inCubic|inOutSoft|inOutCubic|outExpo)" "$SRC" --include=*.kt || true)
if [ -n "$hit" ]; then echo "$hit"; echo "FAIL: 改用 apple / softOut / linear / mirror"; fail=1; else echo "OK"; fi

echo "== 3. 曲线封闭集"
used=$(grep -rhoE "Ease\s*(::|\.)\s*[a-zA-Z]+" "$SRC" --include=*.kt \
       | sed -E 's/Ease[[:space:]]*(::|\.)[[:space:]]*//' | sort -u | tr '\n' ' ')
echo "在用曲线: $used"
for c in $used; do
  case "$c" in
    apple|softOut|linear|mirror|inOut) ;;
    *) echo "FAIL: 曲线 $c 不在封闭集 {apple, softOut, linear, mirror, inOut}"; fail=1 ;;
  esac
done

echo "== 4. Ease 对象没有新增 easing"
new=$(sed -n '/^object Ease/,/^}/p' "$SRC/com/spacelens/app/ui/Motion.kt" \
      | grep -E "^\s+fun [a-zA-Z]+\(" | grep -vE "fun (linear|apple|softOut|mirror|inOut|outCubic|inCubic|inOutSoft|inOutCubic|outExpo)\(" || true)
if [ -n "$new" ]; then echo "$new"; echo "FAIL: 新增曲线需先改 docs/MOTION.md"; fail=1; else echo "OK"; fi

echo
if [ "$fail" -ne 0 ]; then echo "check_motion: FAILED"; exit 1; fi
echo "check_motion: PASSED"
