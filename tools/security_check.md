# security\_check.md

# security\_check

## 用途

对 Android 工程做发布前的**静态安全扫描**，不改一行代码：查清单组件暴露面、危险 API、
硬编码凭据、明文传输、日志泄露、构建脚本口令、版本一致性，可选校验成品 APK 的署名处数。

解决的是「代码看着没问题，但打包后是另一个样子」这类空档——它同时看源码与构建脚本，
能把「源码改了、产物没变」这种脱节照出来。

**不要用在**：需要动态行为分析的场合（运行期权限提升、内存越权、加固强度评估）；
这类要用 Frida / objection / MobSF 之类会跑起来的手段。也不要拿它替代人工审计：
它只按模式匹配，判断不了「这个导出组件到底该不该导出」。

## 运行环境

- Python 3.8 及以上，只用标准库（`argparse` / `json` / `re` / `xml.etree` / `zipfile`）。
- 不需要 Android SDK，不需要联网，不需要 root。
- 不依赖被扫项目的构建方式，Gradle、Maven、手工 javac 均可。

## 接口与参数

```
python3 security_check.py [--root DIR] [--src DIR] [--min-level LV]
                          [--json FILE] [--author TAG] [--apk FILE] [--quiet]
```

| 参数 | 默认 | 说明 |
| --- | --- | --- |
| `--root` | `.` | 项目根目录，用于定位 `app/src/main`、`app/build.gradle*`、`tools/*.sh` |
| `--src` | 项目根目录/app/src/main | 源码与清单目录，非标准结构时显式给 |
| `--min-level` | `info` | 报告阈值，低于此级不显示（`info`/`low`/`medium`/`high`） |
| `--json` | 无 | 结果写成 JSON，字段含 rule / level / title / file / line / detail / fix |
| `--author` | 无 | 校验署名标签（G-16），如 `HU4222`；源码命中少于 3 处报 medium |
| `--apk` | 无 | 配合 `--author`，校验**成品内**署名次数（dex 按 UTF-8、AXML 按 UTF-16 统计） |
| `--quiet` | 关 | 只打一行汇总，适合放进 CI |

**退出码**

| 码 | 含义 |
| --- | --- |
| 0 | 通过，无 high / medium |
| 1 | 存在 high，按 G-07 不得发布 |
| 2 | 仅存在 medium，需逐项确认处理结论 |
| 3 | 参数或路径错误（找不到源码目录、APK 读不出） |

**规则编号**

| 前缀 | 范围 |
| --- | --- |
| `MF-00x` | AndroidManifest：debuggable、allowBackup、明文流量、导出组件、敏感权限、自定义权限级别 |
| `SRC-00x` | 源码：命令执行拼接、全局可读写文件、WebView 桥、动态加载、反射、硬编码凭据、明文 URL、导出接收器、日志拼接 |
| `BLD-00x` | 构建：版本号不一致、versionCode 未递增、未混淆、签名口令硬编码、签名后未校验 |
| `AUT-001` / `APK-00x` | 署名（G-16）：源码处数、成品处数、成品不可读 |

## 调用示例

```bash
# 常规扫描
python3 tools/security_check.py --root .

# 只关心高危和中危
python3 tools/security_check.py --root . --min-level medium

# 发布前：源码 + 成品一起过，并校验署名
python3 tools/security_check.py --root . --author HU4222 \
    --apk /workspace/StatusBarMonitor_v2.8.3.apk --json /tmp/sec.json

# 非标准目录结构
python3 tools/security_check.py --root . --src module/src/main
```

放进构建脚本时按退出码判断，不要用 `|| true` 吞掉：

```bash
python3 tools/security_check.py --root . --min-level high --quiet || {
  echo "安全扫描未通过，终止发布" >&2; exit 1; }
```

## 已知限制

- **只看模式，不懂语义。** 判不出「这个 Activity 该不该导出」「这个权限是不是多要的」，
只负责把可疑点摆出来，定性仍要人看。
- **常量写法需要看上下文。** 早期版本把 `registerReceiver(r, f, PERM_CFG, ...)` 误报为无权限，
已改为按参数位判断（第三个参数非 null 即视为已收口）。若换了参数顺序仍可能漏判。
- **已转义仍会提示。** 命令拼接里出现 `shellQuote` / `escapeShell` 等函数时降为 info，
仍需人工确认转义是否覆盖单引号、换行、反斜杠。
- **只扫 **`.java`** / **`.kt`**。** Kotlin 扩展函数、反射调用链、native 层的风险扫不到。
- **只扫 **`tools/`** 与 **`scripts/`** 下的 **`.sh`** / **`.bash`**。** 其它位置的构建脚本不会命中。
- **APK 校验只数署名。** 不校验签名链、不比对源码与产物的类差异，这两项仍需
`apksigner verify` 与人工比对。
- **误报率与代码风格强相关。** 大量字符串常量拼接的项目，`SRC-009` 会刷屏，可用
`--min-level medium` 屏蔽 info。

## 维护信息

| 项 | 内容 |
| --- | --- |
| 版本 | 1.0.0 |
| 最后验证 | 2026-11-04 |
| 验证人 | 本 Agent（对 StatusBarMonitor 2.8.2 基线扫出 high 1 / medium 4；修复后 2.8.3 复扫 high 0 / medium 0） |
| 关联项目 | StatusBarMonitor（首个使用方） |
| 已知缺陷 | 上述误报两条已修，无遗留 |
