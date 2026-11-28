# FileLens

**An Android file manager that shows you where your storage actually went — and lets you undo a delete.**

No account, no telemetry, no cloud sync. Scanning, cleanup and the recycle bin all run on the device. AI features are **opt-in and disabled by default** — when enabled, they talk only to the API you configure yourself.

[**⬇ Download APK**](https://github.com/HU4222/FileLens/releases/latest/download/FileLens-1.6.0.apk) · [All releases](https://github.com/HU4222/FileLens/releases) · [Build from source](#build-from-source) · [Changelog](CHANGELOG.md) · [Security & privacy](SECURITY.md)

> **中文**：FileLens 是一个安卓文件管理与空间清理工具。核心是「看清空间去哪了」和「删错能反悔」——不要账号、不采集数据，扫描与清理全部在设备本地完成。AI 功能默认关闭，只有你自己配置 API 之后才会启用，且只连你填的服务商。

---

## What is FileLens

Android tells you "184 GB used" and stops there. FileLens answers the next question: **what is using it**.

It scans the whole device and lays the result out as a **treemap** — every folder is a rectangle, its area proportional to the bytes it holds. You see the answer before you tap anything, then drill down to find the exact culprit.

The second half is about deleting. Every delete goes to an in-app recycle bin first, stays restorable for 30 days, and can be undone within five seconds. Deleting the wrong photo stops being permanent.

> **中文**：系统只告诉你用了 184GB，FileLens 回答「是什么用的」。全盘扫描后用矩形树图铺满屏幕，方块面积等于实际占用，不用点开就能看出谁最占地方，再逐层下钻定位。另一半是删除——所有删除先进应用内回收站，30 天内可恢复，删除后 5 秒内可撤销。

---

## Features

| Area | What you get |
|---|---|
| **Overview** | Used / free / scanned figures that match the system, plus a treemap of the entire storage |
| **Drill-down** | Tap a rectangle to enter a folder, breadcrumb jumps back to any level |
| **Search by name** | Type `report` — matches the file name |
| **Search by extension** | `.pdf` or `*.pdf` |
| **Search by path** | `DCIM/` returns only files under that folder |
| **Filters** | Size (`<1MB` / `1–10MB` / `>10MB` / `>100MB`) and age (7 / 30 days / older), stackable with any search |
| **Sorting** | Name, size, or modified time — switching keeps your scroll position |
| **Duplicates** | Groups files with identical content, shows how much space they waste |
| **App usage** | Space per app, sortable by total size or by cache size |
| **Cleanup suggestions** | Ready-to-clear items with sizes, select-all supported |
| **Safe delete** | Everything goes to a recycle bin first, keeping the original folder structure |
| **Undo** | A five-second undo bar appears after every delete |
| **Recycle bin** | Restore individually, delete permanently, or let entries expire after 30 days |
| **Rename / Move** | Renames refuse to overwrite; moving a folder into its own subfolder is rejected |
| **New folder** | Create a directory in the current location |
| **LAN transfer** | Serve files to any browser on the same Wi-Fi, no client to install |
| **Preview** | Images and WebP; undecodable files report the reason and the full path instead of going black |
| **Speed test** | Sequential and 4K random read/write |
| **Adaptive layout** | Bottom capsule bar on phones, side rail plus detail pane on tablets |

> **中文**：功能分为空间（总览 + 树图 + 下钻 + 测速）、搜索（名称／后缀／路径 + 大小与时间筛选 + 三种排序）、清理（重复文件／应用占用／垃圾建议）、删除（回收站 + 5 秒撤销 + 30 天自动过期）、文件操作（重命名／移动／新建文件夹）、局域网传输、预览；界面在手机上用底部胶囊导航，平板上自动换成左侧栏 + 右侧详情栏。

---

## Why deletes are different here

Most file managers delete immediately. FileLens does four things instead:

1. **Moves instead of deleting.** The file goes into an in-app recycle bin, preserving its folder structure — a file deleted from `Download/Photos/` stays under `Download/Photos/` inside the bin.
2. **Undo within 5 seconds.** A bar appears at the bottom; one tap puts it back.
3. **Restorable for 30 days.** Restore any entry, or delete it permanently to actually free space.
4. **Rebuilds missing folders.** If the original folder was renamed or removed while the file sat in the bin, restoring it recreates the folder instead of failing — you never "restore" into a path that no longer exists.

Photos in the gallery go through the system delete flow, so other apps see a consistent state.

> **中文**：删除不是销毁，而是移动，并保留原来的目录结构；删完 5 秒内可撤销；30 天内可恢复或彻底删除；如果恢复时原文件夹已经没了，会自动把文件夹建回来再放文件，不会让你恢复到一个不存在的地方。相册照片走系统删除流程，和其它应用保持一致。

---

## LAN transfer

The phone opens a small HTTP service; any browser on the same Wi-Fi can connect. Nothing leaves the local network.

1. Open the **Transfer** tab and start the service (it is **off by default**)
2. The page shows a LAN address, a QR code, and a 6-digit pairing code
3. On the PC: open the address, enter the 6 digits
4. Browse, download, upload

Details worth knowing:

- The 6-digit code is never sent in plaintext — pairing uses a challenge-response handshake
- The download button is hidden when you browse the phone from the phone itself
- **The receive folder is configurable**, and is probed for writability before it is accepted; if it becomes unavailable the app falls back to the default folder

> **中文**：传输服务默认关闭，开启后页面上有局域网地址、二维码和 6 位配对码；电脑浏览器打开地址输入配对码即可浏览、下载、上传。配对码不在网络上明文传输（挑战-应答）；手机浏览自己时隐藏下载按钮；接收目录可自定义，选之前先探测可写性，失效时自动回退默认目录。

---

## Permissions

| Permission | Used for | Required |
|---|---|---|
| All files access (`MANAGE_EXTERNAL_STORAGE`) | Scanning, storage stats, file management | **Yes** |
| Usage access | Per-app storage stats | Optional |
| Notifications | Transfer service status | Optional |
| Camera | QR pairing with a PC | Optional |

`INTERNET` is used for exactly two things: the LAN transfer service you start yourself, and — only if you configure one — AI API calls to the provider you chose. There is no upload path to any server of our own.

> **中文**：`INTERNET` 权限只有两个用途：你自己开启的局域网传输服务，以及你自己配置的 AI 接口（不配就没有）。不存在任何「上传到我们服务器」的路径。

---

## Security & privacy

Two network paths exist, and they are very different:

- **LAN transfer** — the phone serves files to a browser on the same Wi-Fi. Nothing leaves the local network, no relay, no account.
- **AI features** — off by default. Once you configure an API, requests go **straight to that provider**. The app never proxies them, and never contacts a server of its own.

What the app does to keep AI data in check:

| Control | Behaviour |
|---|---|
| Default state | Nothing is uploaded until you turn AI on |
| Per-send confirmation | Document text and images require your explicit action each time |
| Local-only mode | One switch disables every upload path; pHash and rule-based tagging keep working |
| Path redaction | Device prefixes like `/storage/emulated/0/` are stripped before sending |
| Sensitive-category block | ID cards, payment receipts, verification codes are downgraded and **never** offered as cleanup candidates, never uploaded |
| Key storage | Android Keystore (TEE) + AES-GCM; only ciphertext is written to disk; never logged |
| Backup exclusion | The key file is excluded from auto backup |

Full asset list, threat model and protection matrix: [`SECURITY.md`](SECURITY.md).

> **中文**：网络只有两条路——局域网传文件（不出局域网、无中转），以及默认关闭的 AI 功能（直连你自己配置的服务商，应用不代理、不自建服务器）。AI 侧的护栏：默认不上传、每次发送都要你确认、一键「仅本地模式」、路径脱敏、证件与支付类硬拦截、Key 走 Keystore 加密且不进日志与备份。完整威胁模型见 `SECURITY.md`。

---

## Build from source

Requirements: JDK 17, Android SDK (compileSdk 34, build-tools 34.0.0+), Gradle 8.7.

```bash
# 1. Point the build at your SDK
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

# 2. Build
./gradlew assembleDebug

# 3. Output
# app/build/outputs/apk/debug/app-debug.apk
```

After installing, grant **All files access** manually — without it, scanning and deleting do not work.

> **中文**：需要 JDK 17、Android SDK（compileSdk 34）、Gradle 8.7。创建 `local.properties` 指向本机 SDK，`./gradlew assembleDebug` 即可。装完必须手动授予「所有文件访问」，否则扫描和删除都不可用。

---

## Repository layout

```
app/src/main/java/com/spacelens/app/
├── core/            Scanning, the node index, duplicate detection, trash, snapshots, file ops
├── ui/              Screens: treemap and nav draw on Canvas, settings and dialogs use native views
├── debug/           Debug-build test hooks (see below)
├── HttpServer.kt    LAN transfer service
└── MainActivity.kt  Screen wiring and orchestration

app/src/main/assets/www/   Browser-side UI for the transfer page
docs/                      Decisions, regression records, verification tooling
tools/                     Emulator and automation scripts
```

**Code comments and commit messages are in Chinese** — this is a single-developer project and Chinese is the working language. The README is in English for GitHub readers.

> **中文**：`core/` 是扫描、索引、去重、回收站、快照与文件操作；`ui/` 是界面层——树图与胶囊导航是 Canvas 自绘，设置页与对话框用原生控件；`assets/www/` 是传输页的网页端。**代码注释与提交信息用中文**，README 用英文，方便 GitHub 上的阅读者。

---

## Debug-only test hooks

Most of the UI is drawn on Canvas, so standard UI automation cannot see it. The build contains intent extras that let a test harness drive the app directly — `flPage`, `flTap`, `flDumpControls`, `flDumpCounts` — all guarded by `BuildConfig.DEBUG` and absent from a release build.

```bash
adb shell am start -n com.hu4222.filelens/com.spacelens.app.MainActivity --es flPage clean
adb shell am start -n com.hu4222.filelens/com.spacelens.app.MainActivity --ez flDumpControls true
```

See [`docs/EMU-VERIFY.md`](docs/EMU-VERIFY.md) and [`docs/ASSET-EMU-TOOLCHAIN.md`](docs/ASSET-EMU-TOOLCHAIN.md).

> **中文**：界面是 Canvas 自绘，常规 UI 自动化看不到控件，所以 Debug 构建里带了 `flPage` / `flTap` / `flDumpControls` / `flDumpCounts` 四个入口，供测试直接跳页、按 id 触发动作、导出控件位置、导出各模块计数。全部包在 `BuildConfig.DEBUG` 内，Release 不存在。

---

## Documentation

| Document | Language | What's inside |
|---|---|---|
| [`FEATURES.md`](FEATURES.md) | 中文 | Feature-only overview, no implementation details |
| [`SECURITY.md`](SECURITY.md) | 中文 | Assets, threat model, protection matrix, data-flow table |
| [`CHANGELOG.md`](CHANGELOG.md) | 中文 | Version history |
| [`docs/PROJECT-BRIEF.md`](docs/PROJECT-BRIEF.md) | 中文 | Full project brief written for external review |
| [`docs/DECISIONS.md`](docs/DECISIONS.md) | 中文 | ADRs — what was decided, and what was rejected |
| [`docs/REGRESSION-RESULT.md`](docs/REGRESSION-RESULT.md) | 中文 | 60-item regression log, with evidence for each item |
| [`docs/ASSET-DEFECT-PATTERNS.md`](docs/ASSET-DEFECT-PATTERNS.md) | 中文 | 12 reusable defect patterns found during testing |
| [`docs/EMU-VERIFY.md`](docs/EMU-VERIFY.md) | 中文 | Emulator commands and failure troubleshooting |

> **中文**：`FEATURES.md` 是纯功能说明（给非技术读者）；`SECURITY.md` 是资产清单、威胁模型、防护矩阵与数据流向表；`CHANGELOG.md` 是版本历史；`docs/` 下有项目说明、决策记录（含否决了哪些方案）、回归记录（含每项证据）、可复用缺陷模式，以及模拟器验证手册。

---

## FAQ

**Why does it need full file access?**
A file manager that cannot see the whole filesystem cannot tell you what is using your storage. There is no narrower permission that supports a full-disk treemap.

**Does anything leave the device?**
Not unless you ask it to. Scanning, cleanup, dedupe and the recycle bin are entirely local. There is no analytics and no crash reporting. The only outbound traffic is (a) the LAN transfer service you start yourself, and (b) AI requests to an API you configured — both opt-in, both visible in [`SECURITY.md`](SECURITY.md).

**Is the transfer encrypted?**
Pairing is (challenge-response, the code never crosses the wire). File transfer itself is plain HTTP on the LAN. Use it on networks you trust, or on your phone's hotspot.

**Which Android versions?**
minSdk 26 (Android 8.0). Used daily on Android 14 and Android 16.

**Does AI need a special chip?**
No. Inference happens on the provider's side, so any device that runs the app can use AI features. You supply the API endpoint, key and model name.

**Is there a release APK?**
Yes — grab `FileLens-1.6.0.apk` from [Releases](https://github.com/HU4222/FileLens/releases). It is signed with a **debug key** (no store listing), so sideloading requires "install unknown apps". Verify with `SHA256SUMS.txt`.

> **中文**：只有你主动触发才会有数据离开设备——扫描、清理、去重、回收站全在本地，没有统计也没有崩溃上报；出网的只有你自己开启的局域网传输，以及你自己配置的 AI 接口。配对走挑战-应答，传输在局域网内是明文，请在可信网络下使用。AI 不需要 NPU，推理在服务商侧，任何能装这个应用的手机都能用。发布包在 Releases 里（debug 签名，需允许安装未知来源）；想要可核验的构建，也可以从源码自行编译。

---

## License

MIT — see [`LICENSE`](LICENSE).

> **中文**：MIT 许可证，详见 `LICENSE`。
