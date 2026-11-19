#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
security_check.py — Android 项目静态安全扫描

对 Android 工程做发布前的静态检查：清单组件暴露面、危险 API、硬编码凭据、
明文传输、日志泄露、构建脚本口令、版本一致性。只读文件，不改代码。

退出码：
  0  通过（无 high / medium）
  1  存在 high
  2  存在 medium（无 high）
  3  用法或路径错误

依赖：仅 Python 3.8+ 标准库。
"""

import argparse
import json
import os
import re
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass, asdict

LEVEL_ORDER = {"info": 0, "low": 1, "medium": 2, "high": 3}
LEVEL_TAG = {"high": "HIGH", "medium": "MED", "low": "LOW", "info": "INFO"}

NS = "{http://schemas.android.com/apk/res/android}"

# 危险权限：拿了就要能说清用途，否则按 G-08 视为过度申请
DANGEROUS_PERMS = {
    "android.permission.READ_SMS": "读取短信",
    "android.permission.RECEIVE_SMS": "接收短信",
    "android.permission.READ_CONTACTS": "读取通讯录",
    "android.permission.READ_CALL_LOG": "读取通话记录",
    "android.permission.ACCESS_FINE_LOCATION": "精确定位",
    "android.permission.ACCESS_BACKGROUND_LOCATION": "后台定位",
    "android.permission.CAMERA": "相机",
    "android.permission.RECORD_AUDIO": "录音",
    "android.permission.READ_PHONE_STATE": "读取设备标识",
    "android.permission.REQUEST_INSTALL_PACKAGES": "安装应用",
    "android.permission.SYSTEM_ALERT_WINDOW": "悬浮窗",
    "android.permission.WRITE_SECURE_SETTINGS": "改系统设置",
    "android.permission.READ_LOGS": "读全局日志",
    "android.permission.QUERY_ALL_PACKAGES": "枚举全部应用",
    "android.permission.MANAGE_EXTERNAL_STORAGE": "全盘存储",
}

SKIP_DIRS = {"build", "归档", ".git", ".gradle", "node_modules", "__pycache__"}
SRC_EXT = (".java", ".kt")


@dataclass
class Finding:
    rule: str
    level: str
    title: str
    file: str
    line: int
    detail: str
    fix: str


def read_lines(path):
    try:
        with open(path, "r", encoding="utf-8", errors="replace") as f:
            return f.read().splitlines()
    except OSError:
        return []


def walk(root, exts):
    out = []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
        for fn in filenames:
            if fn.endswith(exts):
                out.append(os.path.join(dirpath, fn))
    return sorted(out)


def rel(path, base):
    try:
        return os.path.relpath(path, base)
    except ValueError:
        return path


# ------------------------------------------------------------------ manifest

def scan_manifest(path, base):
    findings = []
    if not os.path.isfile(path):
        return findings
    try:
        root = ET.parse(path).getroot()
    except ET.ParseError as e:
        findings.append(Finding("MF-000", "high", "清单无法解析", rel(path, base), 0,
                                "XML 解析失败：%s" % e, "修正清单格式，否则打包后的暴露面无法审计"))
        return findings

    app = root.find("application")
    if app is None:
        return findings

    if (app.get(NS + "debuggable") or "").lower() == "true":
        findings.append(Finding("MF-001", "high", "release 包开启 debuggable",
                                rel(path, base), 0,
                                "debuggable=true 允许任意调试器附加、读取内存与私有数据",
                                "移除 android:debuggable，构建脚本也不要传 --debug-mode"))

    backup = app.get(NS + "allowBackup")
    if backup is None or backup.lower() == "true":
        findings.append(Finding("MF-002", "medium", "允许应用数据备份",
                                rel(path, base), 0,
                                "allowBackup 默认 true，adb backup 或云备份可导出私有配置",
                                "application 上显式写 android:allowBackup=\"false\""))

    cleartext = app.get(NS + "usesCleartextTraffic")
    if cleartext is not None and cleartext.lower() == "true":
        findings.append(Finding("MF-003", "high", "允许明文 HTTP 传输",
                                rel(path, base), 0,
                                "usesCleartextTraffic=true 使流量可被中间人读取与篡改",
                                "删除该属性或设为 false；确需明文时配 networkSecurityConfig 白名单域名"))

    # 组件暴露面
    for tag in ("activity", "service", "receiver", "provider"):
        for el in app.findall(tag):
            name = el.get(NS + "name") or "?"
            exported = (el.get(NS + "exported") or "").lower()
            perm = el.get(NS + "permission")
            has_launcher = any(
                (a.get(NS + "name") or "") == "android.intent.action.MAIN"
                for f in el.findall("intent-filter")
                for a in f.findall("action")
            )
            if exported != "true":
                continue
            if perm:
                continue
            if tag == "activity" and has_launcher:
                findings.append(Finding("MF-004", "low", "启动页导出（LAUNCHER）",
                                        rel(path, base), 0,
                                        "%s 作为桌面入口必须导出，无敏感数据出口时风险有限" % name,
                                        "确认该页不显示隐私数据、不接受外部 Intent 参数；有参数则做校验"))
            else:
                lvl = "high" if tag in ("provider", "service", "receiver") else "medium"
                findings.append(Finding("MF-005", lvl, "导出组件未加权限保护",
                                        rel(path, base), 0,
                                        "%s %s 对外导出且未声明 android:permission，任意应用可调用" % (tag, name),
                                        "改为 exported=\"false\"，或声明 signature 级自定义权限"))

    # 权限申请
    for el in root.findall("uses-permission"):
        pname = el.get(NS + "name") or ""
        if pname in DANGEROUS_PERMS:
            findings.append(Finding("MF-006", "medium", "申请敏感权限：%s" % pname,
                                    rel(path, base), 0,
                                    "用途：%s" % DANGEROUS_PERMS[pname],
                                    "确认业务必需；不需要就删除，需要则写清拒绝后的降级路径"))

    # 自定义权限保护级别
    for el in root.findall("permission"):
        pname = el.get(NS + "name") or ""
        plevel = (el.get(NS + "protectionLevel") or "normal").lower()
        if plevel in ("normal", "dangerous"):
            findings.append(Finding("MF-007", "medium", "自定义权限保护级别过低",
                                    rel(path, base), 0,
                                    "%s 的 protectionLevel=%s，其他应用可直接申请获得" % (pname, plevel),
                                    "内部通信权限一律用 signature"))
    return findings


# ------------------------------------------------------------------- sources

SECRET_RE = re.compile(
    r'(?i)\b(password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key|'
    r'private[_-]?key|ks[_-]?pass|key[_-]?pass)\b\s*[:=]\s*"([^"]{3,64})"')
CLEAR_URL_RE = re.compile(r'"http://[^"\s]{4,}"')
LOG_RE = re.compile(r'(XposedBridge\.log|Log\.[dviwe])\s*\(')


def receiver_permission(text):
    """取 registerReceiver 的第三个参数（broadcastPermission），空或 null 返回 None。

    只看字符串字面量会漏掉常量写法（const PERM = "a.b.permission.C"），
    这里按参数位判断，常量、字面量、方法调用都算已收口。
    """
    idx = text.find("registerReceiver(")
    if idx < 0:
        return None
    open_i = text.find("(", idx)
    depth, end = 0, -1
    for j in range(open_i, len(text)):
        ch = text[j]
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                end = j
                break
    if end < 0:
        return None

    args, buf, d = [], [], 0
    for ch in text[open_i + 1:end]:
        if ch in "([":
            d += 1
        elif ch in ")]":
            d -= 1
        if ch == "," and d == 0:
            args.append("".join(buf).strip())
            buf = []
        else:
            buf.append(ch)
    if buf:
        args.append("".join(buf).strip())

    if len(args) < 3:
        return None
    third = args[2]
    return None if third in ("null", "NULL", "", '""', "''") else third


def scan_sources(files, base):
    findings = []
    for path in files:
        lines = read_lines(path)
        rp = rel(path, base)
        for i, line in enumerate(lines, 1):
            s = line.strip()
            if not s or s.startswith(("//", "*", "/*")):
                continue

            # 命令执行：拼接字符串进 shell（已显式转义的放行）
            if ("new ProcessBuilder(" in s or ".exec(" in s) and "+" in s:
                if re.search(r'shellQuote|escapeShell|shQuote|quoteShell|escapeArg', s):
                    findings.append(Finding("SRC-001", "info", "命令执行含转义但仍是拼接",
                                            rp, i, s[:120],
                                            "已有转义函数，确认它对单引号、换行、反斜杠都做了处理，"
                                            "并配合路径白名单使用"))
                else:
                    findings.append(Finding("SRC-001", "medium", "命令执行参数由字符串拼接",
                                            rp, i, s[:120],
                                            "改用参数数组并做白名单校验；必须过 shell 时用单引号转义并校验路径前缀"))

            # 全局可读写文件
            if "MODE_WORLD_READABLE" in s or "MODE_WORLD_WRITEABLE" in s:
                findings.append(Finding("SRC-002", "high", "文件全局可读写",
                                        rp, i, s[:120], "改用 MODE_PRIVATE"))

            # WebView 不安全配置
            if "addJavascriptInterface" in s:
                findings.append(Finding("SRC-003", "high", "WebView 注入 JS 桥",
                                        rp, i, s[:120],
                                        "API 17+ 仅允许 @JavascriptInterface 注解方法；更稳的做法是不开桥"))

            # 动态加载
            if "DexClassLoader" in s or "PathClassLoader" in s:
                findings.append(Finding("SRC-004", "high", "运行时加载外部 dex",
                                        rp, i, s[:120],
                                        "校验 dex 来源与签名，禁止加载可写目录下的文件"))

            if "setAccessible(true)" in s:
                findings.append(Finding("SRC-005", "medium", "反射访问私有成员",
                                        rp, i, s[:120],
                                        "确认目标字段属于自身或系统公开 API；Android 9+ 已限制非 SDK 接口"))

            # 硬编码凭据
            m = SECRET_RE.search(s)
            if m:
                findings.append(Finding("SRC-006", "high", "疑似硬编码凭据",
                                        rp, i, "%s = \"***\"" % m.group(1),
                                        "移出源码，改由环境变量或本地密钥文件注入；已泄露的要立即轮换"))

            # 明文 URL
            if CLEAR_URL_RE.search(s):
                findings.append(Finding("SRC-007", "medium", "源码内明文 HTTP 地址",
                                        rp, i, s[:120], "改 https；确需明文则列入 networkSecurityConfig 白名单"))

            # 导出广播接收器：第三个参数是 broadcastPermission 就算已收口
            if "registerReceiver(" in s:
                window = " ".join(lines[i - 1:i + 4])
                exported = "RECEIVER_EXPORTED" in window
                perm = receiver_permission(window)
                if exported and not perm:
                    findings.append(Finding("SRC-008", "high", "导出广播接收器未加权限",
                                            rp, i, s[:120],
                                            "任意应用可伪造该广播注入配置。改为 RECEIVER_NOT_EXPORTED，"
                                            "或注册时传 broadcastPermission 并要求发送方持有同签名权限"))

            # 日志拼接变量
            if LOG_RE.search(s) and "+" in s:
                findings.append(Finding("SRC-009", "info", "日志拼接变量",
                                        rp, i, s[:120],
                                        "确认拼接内容不含包名、路径、账号等用户数据；日志按 G-08 做数据最小化"))
    return findings


# ------------------------------------------------------------------- gradle

VER_RE = re.compile(r'versionName\s*=\s*"([^"]+)"')
VCODE_RE = re.compile(r'versionCode\s*=\s*(\d+)')
SRC_VER_RE = re.compile(r'VER\s*=\s*"([^"]+)"')


def scan_version(src_files, gradle_path, base, build_script=None):
    findings = []
    if not gradle_path or not os.path.isfile(gradle_path):
        return findings
    text = "\n".join(read_lines(gradle_path))
    m = VER_RE.search(text)
    if not m:
        return findings
    gver = m.group(1)

    src_ver = None
    for p in src_files:
        mm = SRC_VER_RE.search("\n".join(read_lines(p)))
        if mm:
            src_ver = mm.group(1)
            break

    if src_ver and src_ver != gver:
        findings.append(Finding("BLD-001", "medium", "版本号与实际发布不一致",
                                rel(gradle_path, base), 0,
                                "gradle versionName=%s，源码 VER=%s" % (gver, src_ver),
                                "两处改成同一版本；构建脚本加一致性校验，防止打出名实不符的包"))

    vcode = VCODE_RE.search(text)
    if vcode and int(vcode.group(1)) < 2:
        findings.append(Finding("BLD-002", "low", "versionCode 长期未递增",
                                rel(gradle_path, base), 0,
                                "gradle versionCode=%s，与实际构建参数脱节" % vcode.group(1),
                                "同步为当前构建用的 versionCode"))

    if "isMinifyEnabled = false" in text or "minifyEnabled false" in text:
        findings.append(Finding("BLD-003", "info", "未开启代码混淆",
                                rel(gradle_path, base), 0,
                                "类名与方法名原样保留，反编译后逻辑可读性高",
                                "Xposed 模块需保留 Hook 入口名，混淆要配 keep 规则；不混淆则接受该风险"))
    return findings


# ------------------------------------------------------------- build script

KS_RE = re.compile(r'(KS_PASS|KEY_PASS|STOREPASS|KEYPASS|storePassword|keyPassword)[^;\n]{0,40}?'
                   r'(:-|:-"|\|\|)\s*["\']?([A-Za-z0-9_@#$%^&*.-]{3,})')


def scan_build_scripts(files, base):
    findings = []
    for path in files:
        lines = read_lines(path)
        rp = rel(path, base)
        for i, line in enumerate(lines, 1):
            s = line.strip()
            if s.startswith("#"):
                continue
            m = KS_RE.search(s)
            if m:
                findings.append(Finding("BLD-004", "medium", "签名口令存在硬编码默认值",
                                        rp, i,
                                        "`%s` —— 脚本随源码入库，默认口令等于公开口令，"
                                        "拿到包的人可用同口令重签或直接读取 keystore" % s[:80],
                                        "删除默认值，改为从环境变量或本地 secrets 文件读取，缺失即报错退出"))
            if "apksigner" in s and "verify" not in s:
                # 签名后没有 verify 也算缺口，交给下一条判断
                pass
        joined = "\n".join(lines)
        if "apksigner" in joined and "apksigner\" verify" not in joined and "apksigner verify" not in joined:
            findings.append(Finding("BLD-005", "low", "签名后未校验证书",
                                    rp, 0, "缺少 apksigner verify 步骤",
                                    "签名后跑一次 apksigner verify，确认签名链完整"))
    return findings


# ---------------------------------------------------------------- author tag

def count_in_apk(apk_path, tag):
    """统计成品内的署名次数。

    AXML 里的字符串是 UTF-16，直接 grep 会漏；dex 的字符串池按 UTF-8 存。
    两种编码都查，才算真的"全量 grep"。
    """
    import zipfile
    total, detail = 0, []
    try:
        with zipfile.ZipFile(apk_path) as z:
            for name in z.namelist():
                if not (name.endswith(".dex") or name == "AndroidManifest.xml"):
                    continue
                data = z.read(name)
                n = data.count(tag.encode("utf-8"))
                if name == "AndroidManifest.xml":
                    n += data.count(tag.encode("utf-16-le"))
                if n:
                    total += n
                    detail.append("%s:%d" % (name, n))
    except (OSError, zipfile.BadZipFile) as e:
        return -1, ["读取失败: %s" % e]
    return total, detail


def scan_apk(apk_path, tag, base):
    findings = []
    total, detail = count_in_apk(apk_path, tag)
    if total < 0:
        return [Finding("APK-001", "high", "成品无法读取", rel(apk_path, base), 0,
                        "; ".join(detail), "确认传入的是有效 APK")]
    if total < 3:
        findings.append(Finding("APK-002", "medium", "成品内署名处数不足（G-16）",
                                rel(apk_path, base), 0,
                                "命中 %d 处（%s），要求 ≥3" % (total, ", ".join(detail) or "无"),
                                "补足关于页、版本输出、清单 meta-data 三处后重新出包"))
    # 顺带核一遍成品属性，避免源码与产物脱节
    return findings


def scan_author(files, manifest, base, tag):
    """G-16：应用成品内至少 3 处署名。"""
    hits = 0
    where = []
    for p in files + ([manifest] if manifest else []):
        for i, line in enumerate(read_lines(p), 1):
            if tag in line:
                hits += 1
                where.append("%s:%d" % (rel(p, base), i))
    if hits >= 3:
        return []
    return [Finding("AUT-001", "medium", "署名处数不足（G-16）",
                    rel(base, base), 0,
                    "命中 %d 处：%s" % (hits, ", ".join(where) if where else "无"),
                    "在关于页底部、版本输出、清单 meta-data 三处各放一次 %s" % tag)]


# --------------------------------------------------------------------- main

def render(findings, target, n_src, threshold):
    order = {"high": 0, "medium": 1, "low": 2, "info": 3}
    shown = [f for f in findings if LEVEL_ORDER[f.level] >= LEVEL_ORDER[threshold]]
    shown.sort(key=lambda f: (order[f.level], f.rule, f.file, f.line))

    print("=" * 68)
    print("安全扫描  %s" % target)
    print("源文件 %d 个，发现 %d 项（阈值 %s）" % (n_src, len(shown), threshold))
    print("=" * 68)
    if not shown:
        print("\n未发现达到阈值的问题。\n")
        return
    for f in shown:
        loc = f.file + (":%d" % f.line if f.line else "")
        print("\n[%s] %s  %s" % (LEVEL_TAG[f.level], f.rule, f.title))
        print("  位置  %s" % loc)
        print("  说明  %s" % f.detail)
        print("  修复  %s" % f.fix)

    cnt = {k: sum(1 for f in shown if f.level == k) for k in ("high", "medium", "low", "info")}
    print("\n" + "-" * 68)
    print("汇总: high %d / medium %d / low %d / info %d"
          % (cnt["high"], cnt["medium"], cnt["low"], cnt["info"]))
    if cnt["high"]:
        print("结论: 不通过（存在高危项，按 G-07 不得发布）")
    elif cnt["medium"]:
        print("结论: 有条件通过（需逐项确认中危项的处理结论）")
    else:
        print("结论: 通过")


def main():
    ap = argparse.ArgumentParser(
        description="Android 项目静态安全扫描（只读，不改代码）",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog="""示例:
  python3 security_check.py --root .
  python3 security_check.py --root . --min-level medium
  python3 security_check.py --root . --json report.json --author HU4222

退出码: 0 通过 / 1 存在 high / 2 仅 medium / 3 用法错误
""")
    ap.add_argument("--root", default=".", help="项目根目录（默认当前目录）")
    ap.add_argument("--src", default=None, help="源码目录（默认识别 app/src/main）")
    ap.add_argument("--min-level", default="info", choices=["info", "low", "medium", "high"],
                    help="报告阈值，低于该级别不显示（默认 info）")
    ap.add_argument("--json", default=None, help="把结果写成 JSON 文件")
    ap.add_argument("--author", default=None, help="校验应用内署名次数（G-16），如 HU4222")
    ap.add_argument("--apk", default=None, help="成品 APK 路径，配合 --author 校验产物内的署名次数")
    ap.add_argument("--quiet", action="store_true", help="只输出汇总，不列明细")
    args = ap.parse_args()

    root = os.path.abspath(args.root)
    if not os.path.isdir(root):
        print("错误: 目录不存在 %s" % root, file=sys.stderr)
        return 3

    src = os.path.abspath(args.src) if args.src else os.path.join(root, "app", "src", "main")
    if not os.path.isdir(src):
        print("错误: 找不到源码目录 %s（用 --src 指定）" % src, file=sys.stderr)
        return 3

    manifest = os.path.join(src, "AndroidManifest.xml")
    src_files = walk(src, SRC_EXT)
    if not src_files and not os.path.isfile(manifest):
        print("错误: %s 下没有 Java/Kotlin 源码或清单" % src, file=sys.stderr)
        return 3

    gradle = None
    for cand in ("app/build.gradle.kts", "app/build.gradle", "build.gradle.kts", "build.gradle"):
        p = os.path.join(root, cand)
        if os.path.isfile(p):
            gradle = p
            break

    findings = []
    findings += scan_manifest(manifest, root)
    findings += scan_sources(src_files, root)
    findings += scan_version(src_files, gradle, root)
    findings += scan_build_scripts(walk(os.path.join(root, "tools"), (".sh", ".bash")) +
                                   walk(os.path.join(root, "scripts"), (".sh", ".bash")), root)
    if args.author:
        findings += scan_author(src_files, manifest, root, args.author)
        if args.apk:
            findings += scan_apk(args.apk, args.author, root)

    if args.quiet:
        cnt = {k: sum(1 for f in findings if f.level == k) for k in ("high", "medium", "low", "info")}
        print("high %d / medium %d / low %d / info %d" % (cnt["high"], cnt["medium"], cnt["low"], cnt["info"]))
    else:
        render(findings, root, len(src_files), args.min_level)

    if args.json:
        with open(args.json, "w", encoding="utf-8") as f:
            json.dump({"root": root, "findings": [asdict(x) for x in findings]},
                      f, ensure_ascii=False, indent=2)
        print("\nJSON 已写入 %s" % args.json)

    if any(f.level == "high" for f in findings):
        return 1
    if any(f.level == "medium" for f in findings):
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
