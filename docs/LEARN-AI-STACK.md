# 代码知识与原理 · 学习笔记

配套文档：《FileLens AI 能力接入执行方案（云端 API 版）》
写这份的原因：方案里用到的每一块技术，都有「为什么必须这么做」和「不这么做会怎样」。只抄代码不学原理，出了错就无从下手。

---

## 零、全景：四层各需要什么知识

```
UI 层（Canvas 自绘）      → 状态机、软键盘 inset、密码显示策略
能力层（算法）            → DCT/感知哈希、BM25、余弦相似度、8bit 量化
网络层（协议）            → HTTP、SSE 流式、错误码分类、超时
安全层（密钥）            → Keystore/TEE、AES-GCM、IV、日志脱敏
```

每一层都有一个"看起来能跑、其实有隐患"的写法。下面逐个讲。

---

## 一、密钥安全：Keystore + AES-GCM

### 1.1 三种存法的真实区别

| 存法 | 攻击者拿到后 |
|---|---|
| 写死在代码里 | `strings` 扫一遍 APK 就拿到 —— **最差** |
| SharedPreferences 明文 | root 或备份提取即可读，XML 是纯文本 |
| SharedPreferences + 自己写死一个密钥去加密 | 密钥在 APK 里，等于没加密 |
| **Keystore 生成密钥 + AES-GCM 加密存储** | 密钥材料在 TEE 里，**APK 里根本没有密钥** |

关键点：**加密密钥不能和密文放在一起**。Keystore 的意义就是把密钥交给系统安全硬件保管，应用只能"请它加密/解密"，拿不到密钥本身。

### 1.2 代码拆解（来自 PocketAgent 的 `SecurePrefs.kt`，已在真机验证）

```kotlin
// 1. 取密钥；没有就生成一把 256 位 AES 密钥，交给 AndroidKeyStore 保管
private fun secretKey(): SecretKey {
    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

    val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    gen.init(
        KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)  // GCM 不需要填充
            .setKeySize(256)
            .build()
    )
    return gen.generateKey()
}
```

**为什么 GCM 不需要 padding**：GCM 是流式模式（CTR + GHASH），逐字节加密，不要求块对齐。配 `PKCS5Padding` 反而会报错。

```kotlin
// 2. 加密：IV 和密文一起存，格式 "base64(iv):base64(ciphertext)"
private fun encrypt(plain: String): String? = try {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, secretKey())
    val iv = cipher.iv                       // 每次加密自动生成新的 IV
    val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
    Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
        Base64.encodeToString(body, Base64.NO_WRAP)
} catch (e: Exception) {
    Log.w(TAG, "encrypt failed: ${e.message}")   // 注意：不打印明文
    null
}
```

**IV 为什么可以明文存**：IV 不是密钥。它的作用是让**同样的明文每次加密出不同密文**。但有一条铁律：

> **同一个密钥 + 同一个 IV 加密两次，GCM 会被彻底攻破**（能还原出明文异或值）。

所以 IV 必须每次重新生成、绝不复用。`cipher.init(ENCRYPT_MODE, key)` 会自动生成随机 IV，这就是为什么代码里没有手动造 IV——手动造容易写出固定 IV 的 bug。

```kotlin
// 3. 解密：注意 GCMParameterSpec 要带 tag 长度 128
cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
String(cipher.doFinal(body), Charsets.UTF_8)
```

`128` 是认证标签位数（bit）。GCM 除了加密还会产出 16 字节的校验标签，解密时校验失败会抛 `AEADBadTagException` ——**这等于自带防篡改**，密文被改过一个字节都解不出来。

### 1.3 三个必须处理的边界

| 场景 | 会发生什么 | 必须怎么做 |
|---|---|---|
| **alias 冲突** | 同一台手机装了两个用同一 alias 的应用，Keystore 条目会被后者覆盖，前者解密失败 | alias 带应用前缀，如 `filelens_master` |
| 应用重装 / 换机 | Keystore 密钥随之消失，密文变成永久垃圾 | 解密返回 `null` 时**当成"未配置"处理**，不要让用户卡在崩溃里 |
| 备份还原 | 密文被备份到新机，密钥没跟过去 | 把该 prefs 文件排除出 auto backup |

**代码里最容易被忽略的一行**：解密失败返回 `null` 而不是抛异常。上面 `decrypt()` 的 `catch` 返回 `null`，`apiKey` 的 getter 用 `?.let { decrypt(it) }`，于是"解不出来"和"没配过"在业务层是同一个状态——**都引导用户重新填**。这是对的设计。

### 1.4 日志不输出的三条落地规则

```kotlin
// 规则 1：需要标识时只露头尾
fun maskKey(k: String): String =
    if (k.length <= 8) "****" else k.take(3) + "****" + k.takeLast(4)

// 规则 2：请求头整体替换
Log.i(TAG, "POST $baseUrl  Authorization: Bearer <redacted>")

// 规则 3：序列化前过滤敏感键
private val SENSITIVE = setOf("api_key", "apiKey", "authorization")
```

**为什么"不打日志"还不够**：`HttpURLConnection` 和很多 HTTP 库在异常时会打印整个请求，包括头。所以光在自己的 `Log.i` 里小心没用，必须**在异常路径上也要脱敏**——这就是规则 2 存在的理由。

### 自测

```bash
adb logcat -c && <跑一轮完整 AI 流程> && adb logcat -d | grep -iE "sk-[A-Za-z0-9]{10}"
# 必须一条都没有
```

---

## 二、调用大模型：HTTP + SSE 流式

### 2.1 最小协议面

OpenAI 兼容的对话接口只有一个形态：

```
POST {baseUrl}/chat/completions
Authorization: Bearer <key>
Content-Type: application/json

{ "model": "...", "messages": [...], "stream": true }
```

`messages` 是数组，每条 `{role, content}`，role 只有三种：`system` / `user` / `assistant`（工具结果时是 `tool`）。

**为什么只做这一个协议就够**：DeepSeek、通义、Kimi、SiliconFlow、OpenAI 以及各种中转，全部兼容这个形状。做各家私有 SDK 是无底洞。

### 2.2 SSE 是什么，为什么不用 WebSocket

模型回复是一个字一个字生成的。要边生成边显示，就得让服务器"边算边吐"。

- **WebSocket**：全双工、要握手升级协议、要处理心跳，重
- **SSE（Server-Sent Events）**：就是**一个不结束的 HTTP 响应**，服务器一直往里写文本行，格式固定：

```
data: {"choices":[{"delta":{"content":"你"}}]}

data: {"choices":[{"delta":{"content":"好"}}]}

data: [DONE]
```

每行以 `data: ` 开头，空行分隔，最后发 `[DONE]` 结束。**本质是"读一个不会关闭的 InputStream"**，所以任何 HTTP 客户端都能做，不需要额外库。

### 2.3 逐行解析的五个细节（每个都踩过）

```kotlin
while (true) {
    val line = source.readUtf8Line() ?: break     // ① 读到 null 就是流结束
    if (!line.startsWith("data:")) continue        // ② 忽略空行、注释行
    val payload = line.removePrefix("data:").trim()
    if (payload.isEmpty()) continue
    if (payload == "[DONE]") break                 // ③ 正常收尾

    val chunk = runCatching { JSONObject(payload) }.getOrNull() ?: continue
    chunk.optJSONObject("error")?.let {            // ④ 错误也可能夹在流里
        throw IllegalStateException("API 错误：${it.optString("message")}")
    }
    ...
}
```

**细节 ⑤（最坑，真实踩过）**：

```kotlin
// ❌ 错误写法
val textDelta = delta.optString("content")
// ✅ 正确写法：自己判断是不是 JSON null
fun safeString(o: JSONObject, k: String): String {
    val v = o.opt(k)
    return if (v == null || v == JSONObject.NULL) "" else v.toString()
}
```

**原因**：只带 `tool_calls` 的 chunk 里，`content` 字段是 JSON 的 `null`。`org.json` 的 `optString("content")` 会把 `JSONObject.NULL` 转成**字符串 `"null"`** 返回，于是回答前面会糊上一串 `nullnullnull`。

这个 bug 的特点是：**大多数时候不出现**（只有纯工具调用那一轮才有），上线后才偶发。

### 2.4 超时三个值为什么不一样

```kotlin
.connectTimeout(20, SECONDS)   // 建立 TCP 连接：20s 够了，超了说明网络不通
.readTimeout(180, SECONDS)     // 读响应：流式输出可能持续很久，不能设短
.writeTimeout(30, SECONDS)     // 写请求体：我们发的 JSON 不大
```

**`readTimeout` 设 30 秒会怎样**：模型思考 + 长回答超过 30 秒没吐完，连接被客户端单方面断掉，用户看到"生成到一半失败了"。而实际上服务端已经计费。

### 2.5 错误码分类与重试边界

| 状态码 | 含义 | 重试？ | 给用户的提示 |
|---|---|---|---|
| 401 | Key 无效/过期 | **不重试** | 到服务商控制台确认 Key |
| 404 | 模型名不存在 | **不重试** | 检查模型名 |
| 400 | 请求格式错 | **不重试** | 通常是漏了 `reasoning_content`（见第三节） |
| 429 | 限流/额度不足 | 退避重试 2 次 | 稍后再试或充值 |
| 500/502/503 | 服务端故障 | 退避重试 2 次 | 稍后再试 |
| 超时 | — | 可重试 1 次 | 网络不稳定 |

**为什么 401 不能重试**：重试 100 次结果都一样，只会白白拖时间，还可能因连续失败触发风控。

**退避**：第一次等 0.5s，第二次 2s。不要固定间隔——固定间隔的重试会在服务端恢复瞬间造成二次冲击。

### 2.6 换成零依赖的 `HttpURLConnection`

PocketAgent 用的是 OkHttp（第三方库）。FileLens 有"不引第三方依赖"的约束，所以移植时要换掉：

```kotlin
val conn = (URL(url).openConnection() as HttpURLConnection).apply {
    requestMethod = "POST"
    connectTimeout = 20_000
    readTimeout = 180_000
    doOutput = true
    setRequestProperty("Authorization", "Bearer $key")
    setRequestProperty("Content-Type", "application/json; charset=utf-8")
    setRequestProperty("Accept", "text/event-stream")
}
conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

val code = conn.responseCode
if (code !in 200..299) {
    val err = (conn.errorStream ?: conn.inputStream).bufferedReader().readText().take(400)
    throw IllegalStateException("HTTP $code: $err")     // err 里若含 Key 片段需脱敏
}
conn.inputStream.bufferedReader().use { reader ->
    while (true) {
        val line = reader.readLine() ?: break
        ...
    }
}
```

**两个坑**：
1. 非 2xx 时输入流要读 `errorStream`，读 `inputStream` 会抛异常
2. `HttpURLConnection` 不支持真正的流式取消，要用 `disconnect()` + 线程中断兜底，并在 UI 层用"已取消"标记丢弃后续回调

---

## 三、工具调用循环：模型怎么"用工具"

### 3.1 一轮完整的报文序列

```
① 请求： [system, user]
② 响应： assistant 说"我需要查一下" + tool_calls:[{id:"call_1", name:"search_files", arguments:"{\"q\":\"预算\"}"}]
③ 请求： [system, user, assistant(带 tool_calls), tool(tool_call_id:"call_1", content:"找到 3 个文件...")]
④ 响应： assistant 基于结果给出最终回答（无 tool_calls）
```

**注意第 ③ 步**：不是"重新问一遍"，而是**把工具结果追加进历史再问**。模型看到工具返回了什么，才能继续。

### 3.2 必须回传 `reasoning_content`（否则直接 400）

思考模式下，带 `tool_calls` 的 assistant 消息里有一个 `reasoning_content`（模型的思考过程）。下一轮请求**必须原样带回去**：

```kotlin
m.reasoningContent?.takeIf { it.isNotEmpty() }?.let {
    o.put("reasoning_content", it)
}
```

**为什么**：服务端要靠这段思考内容维持推理链的连续性。丢了它，请求签名对不上，直接返回 400。

这是最反直觉的一条——**看起来是"无用的思考过程"，实际是协议必需字段**。

### 3.3 轮次上限：防止死循环烧钱

```kotlin
private const val MAX_TOOL_ROUNDS = 6
while (rounds <= MAX_TOOL_ROUNDS) { ... }
// 超限后强制收口
return finalText.ifEmpty { "工具调用轮次超出上限，已停止。" }
```

**为什么必须有**：模型可能反复调用同一个工具（参数写错 → 报错 → 再试 → 再错）。没有上限时，一次对话能烧掉几十万 token。

**收口策略**：超限不是抛异常，而是把"已拿到的部分结果"返回给用户，并明说停了。这样用户至少能看到已有进展。

### 3.4 工具定义长什么样

```json
{
  "type": "function",
  "function": {
    "name": "search_files",
    "description": "按文件名关键词搜索。不要用它查目录大小。",
    "parameters": {
      "type": "object",
      "properties": { "q": { "type": "string" } },
      "required": ["q"]
    }
  }
}
```

**`description` 的写法很关键**：要写清"什么时候用"和"什么时候不要用"。模型完全靠这段文字决定调不调、调哪个。写得含糊，它就会乱调。

---

## 四、感知哈希（pHash）：认得出"同一张图"

### 4.1 为什么 SHA-256 不够

SHA-256 是**逐字节**哈希。同一张照片：

- 重新压缩（质量 95 → 85）→ 字节全变 → SHA-256 完全不同
- 缩放（4000×3000 → 1920×1440）→ 完全不同
- 微信转发一次 → 不同

但人眼一看就知道是同一张。**所以需要"按视觉内容"算的哈希**。

### 4.2 直觉：不比较像素，比较"亮暗起伏的形状"

1. 缩到 **32×32** 灰度 —— 这一步丢掉细节、抹平缩放差异
2. 做 **DCT**（离散余弦变换）—— 把图像从"像素点阵"变成"频率成分"
3. 只取**左上角 8×8** 的低频系数 —— 低频代表"哪里亮哪里暗"的整体结构
4. 用这 64 个系数和它们的**均值**比：大于均值得 1，否则得 0
5. 得到 **64 个 bit**

```
DCT 系数矩阵（左上低频，右下高频）
┌─────────────────┐
│███░░░░░│        │  ← 左上是轮廓信息（我们只用这块）
│██░░░░░░│        │
│░░░░░░░░│  高频  │
│────────┘        │
│        细节噪声   │
└─────────────────┘
```

**为什么扔掉高频**：高频是"这个像素和旁边像素差多少"，压缩、缩放、轻微噪点都会改变它。扔掉它，哈希就对这些变化不敏感——这正是我们要的。

**为什么和均值比而不是和中位数比**：两种都用，均值的实现更短；中位数对极端亮度更稳（比如大部分是白墙的照片）。工程上均值够用。

### 4.3 汉明距离与阈值

两个 pHash 的差异 = **不同 bit 的个数**（异或后数 1 的个数）。

| 汉明距离 | 含义 |
|---|---|
| 0 | 几乎完全一样 |
| 1–10 | 同一张图的不同版本（缩放/压缩/轻微裁剪） |
| 10–20 | 相似但不一定同源（同场景不同张） |
| >20 | 基本无关 |

阈值取 **≤10** 是经验值。取得越小越保守（漏检多），越大越激进（误报多）。

```kotlin
fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
```

`Long.bitCount` 是硬件指令，一次算 64 bit，非常快。所以 10 万张图的暴力比对是 10 万次异或 + 计数，几十毫秒就能跑完——**不需要任何索引结构**。

### 4.4 局限（必须知道的）

| 情况 | pHash 表现 |
|---|---|
| 缩放、压缩、轻微裁剪 | 能认出 |
| 旋转 90° | **认不出**（低频结构变了） |
| 加滤镜、调色 | 大概率能认出 |
| 同场景不同照片 | 认不出（这是对的） |

所以 pHash 解决的是"同一张图的多份拷贝"，不是"相似的照片"。后者要靠图像嵌入（向量）。

---

## 五、BM25：为什么不用 TF-IDF

### 5.1 TF-IDF 的两个毛病

- **词频线性增长**：一个词出现 10 次得分就是出现 1 次的 10 倍。但第 10 次出现提供的信息远不如第 1 次
- **不惩罚长文档**：长文档天然包含更多词，容易排前面

### 5.2 BM25 的两个修正

```
score = Σ IDF(词) × (tf × (k1+1)) / (tf + k1 × (1 - b + b × 文档长度/平均长度))
```

| 参数 | 作用 | 常用值 |
|---|---|---|
| `k1` | 控制词频饱和速度。越小越快饱和 | 1.2 ~ 2.0 |
| `b` | 控制长度归一化强度。0 = 不归一，1 = 完全归一 | 0.75 |

**`k1` 的直觉**：`tf` 很小时分母约等于 `k1`，分数随 tf 增长；`tf` 很大时分母也变大，分数趋近上限 `k1+1`。**这就是"饱和"**。

### 5.3 中文要先分词

BM25 是按"词"算的，中文没有空格，必须先切词。零依赖的做法是**二元组（bigram）**：

```
"预算分析" → 预/算/分/析 + 预算/算分/分析
```

退而求其次但效果不差。引入分词库（jieba 等）会多一个依赖，先用 bigram。

---

## 六、向量检索：按"意思"找

### 6.1 embedding 是什么

一句话：**把一段文本压成一串数字（比如 256 个），让"意思接近"的文本在这串数字上也接近。**

```
"预算分析"    → [0.12, -0.08, 0.55, ...]
"成本核算"    → [0.11, -0.05, 0.58, ...]   ← 这两个很近
"猫咪图片"    → [-0.31, 0.42, 0.02, ...]   ← 这个很远
```

这就是为什么"上次讨论模型训练成本的材料"能找到 `项目预算分析.pdf` ——**文件名不含任何查询词，但意思接近**。

### 6.2 为什么用余弦而不是欧氏距离

余弦只看**方向**，不看长度：

```
cos(a,b) = (a·b) / (|a| × |b|)
```

文本嵌入的"长度"往往反映文本长短，而不是语义强弱。用欧氏距离会把长文本系统性地判为"更远"。余弦把长度除掉，只比方向。

### 6.3 8bit 量化：25 倍压缩怎么来的

原始向量是 float32（4 字节/维）。256 维 × 10 万条 = **102 MB**。太大。

8bit 量化：把每维压到 0–255 的整数。

```
v_q = round((v - min) / (max - min) × 255)      // 存
v'  = v_q / 255 × (max - min) + min             // 用时还原
```

256 维 × 10 万条 × 1 字节 = **25.6 MB**。压缩 4 倍，精度损失约 0.4%（1/255）。

**为什么这个损失可以接受**：向量检索只用来"粗排"（从 10 万条里选出 200 条候选），后面还有精排。粗排偶尔差几名不影响最终结果。

**如果精确度不够怎么办**：把 `min/max` 存成每向量一对（额外 8 字节），而不是全局一对——这样避免所有向量共用一个缩放范围导致的精度塌陷。

### 6.4 为什么暴力扫描够用

10 万条 × 256 维 = 2560 万次乘加。现代手机 CPU 一秒能做几十亿次乘加，**所以 50ms 内能扫完**。

这意味着：**不需要 HNSW、不需要 IVF、不需要任何近似索引库**。那些库是为"千万到亿级"设计的，在 10 万级反而是负担（构建时间 + 内存 + 精度损失都不划算）。

> 这条很重要：**很多时候"用更简单的方案"是对的，因为问题规模没那么大**。判断依据是先算复杂度，再选方案。

---

## 七、混合排序：为什么必须融合

三类信号各有盲区：

| 信号 | 强在 | 盲在 |
|---|---|---|
| 名称精确匹配 | 用户记得文件名时最准 | 记不得就废 |
| BM25 关键词 | 专有名词、术语 | 同义词、口语描述 |
| 向量语义 | 自然语言描述 | 容易"意思对但对象错" |

**融合方法**（最简单可用的一种）：

```
1. 三路各取前 N 条（比如 50 条），拿到各自分数
2. 每路分数 min-max 归一化到 0~1 —— 因为三路量纲完全不同，不能直接相加
3. final = 0.35 × name + 0.35 × bm25 + 0.30 × vector
```

**为什么必须归一化**：BM25 分数可能是 0–25，余弦是 0–1，直接加权等于让 BM25 一家独大。

**为什么权重不是平均**：名称精确匹配在"用户知道名字"时准确率远高于其他两路，所以给略高的权重；但也不能太高，否则退化成普通搜索。

---

## 八、界面里的输入框：先确认到底是哪种界面

**这里我先写错过一次，留着当反面教材。**

我原先写的是「FileLens 全部界面是 Canvas 自绘，没有 `EditText`」。实际核查结果是：

| 判断 | 事实 |
|---|---|
| 「全部自绘」 | ❌ 错。只有 15 个文件重写了 `onDraw`（树图、胶囊导航、状态条这类） |
| 「没有 EditText」 | ❌ 错。`SettingsPage.kt`、`SearchPage.kt`、`Dialogs.kt` 都在用 `EditText` |
| 准确说法 | ✅ **主视觉页面自绘，设置页 / 对话框 / 搜索框用原生控件** |

**这个误判的代价**：我按"没有 EditText"写了任务书，要求开发者自己实现光标、软键盘避让、密码圆点、长按粘贴——**全是白工**。`EditText` 本来就白送这些。

**教训**：判断技术前提前，先 `grep` 一次，不要从"项目印象"推导。一句 `grep -rln "EditText" --include="*.kt"` 就能省掉一轮返工。

### 所以 API Key 输入框怎么做

用 `EditText`，把它的"原生味"去掉：

```kotlin
EditText(ctx).apply {
    hint = "sk-xxxxxxxxxxxxxxxxxxxxxxxx"          // 框内占位
    inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
    background = GradientDrawable().apply {        // 自己画背景，去掉下划线
        cornerRadius = 12 * d
        setColor(panel)
        setStroke(1, line)
    }
    setPadding(16, 12, 16, 12)
}
```

自己接管、`EditText` 不提供的那三件：

| 需求 | 怎么做 |
|---|---|
| 显示/隐藏 5 秒自动恢复 | 改 `inputType` + `setSelection`，用 `postDelayed` 5 秒后改回 |
| 失焦只做格式校验、不发请求 | `setOnFocusChangeListener` 里只跑 `startsWith("sk-")` 与长度判断 |
| 错误只显示当前一条 | 框下方一个 `TextView`，每次覆盖文案与颜色，不追加 |

**不要做的事**：不要为了"统一自绘风格"自己实现 `InputConnection`。粘贴、光标定位、输入法联想、RTL 全要自己兜，200 行起步，且几乎必然出兼容问题。**原生控件 + 自绘皮肤**是这里的正确取舍。

---

## 九、成本：token 怎么估

中文大约 **1 个汉字 ≈ 1.5–2 token**（英文约 1 词 ≈ 1.3 token）。

估算公式（够用，不需要精确）：

```
预估输入 token ≈ 中文字数 × 1.8 + 英文单词数 × 1.3 + 每条消息 4
预估输出 token ≈ 你希望的最大回答长度 × 1.8
```

**为什么要在调用前估**：一次语义索引要处理 2000 个文件。如果每个文件不做估算就直接发，用户可能在不知情的情况下花掉几十块。**先估 → 超阈值弹确认 → 再做**，这是对用户钱包的基本尊重。

**为什么要本地记账**：服务商的账单是月结的，用户在应用里看不到"这次操作花了多少"。本地按 token 记账（价格让用户自己填，因为各家不同），才能给出"本月已用 X 元"的实时反馈。

---

## 十、学完应该能回答的问题

如果下面这些能答上来，这套技术就真的会了：

1. 为什么 API Key 不能和密文存在同一个文件里？
2. 同一个密钥用同一个 IV 加密两次会发生什么？
3. 为什么 SSE 只要一个普通 HTTP 客户端就能实现？
4. `optString("content")` 在什么情况下会返回字符串 `"null"`，后果是什么？
5. 401 为什么不重试，429 为什么要重试？
6. 工具调用时漏传 `reasoning_content` 会怎样？
7. 为什么 pHash 要丢掉高频系数？
8. BM25 的 `k1` 调大调小分别会发生什么？
9. 余弦相似度比欧氏距离更适合文本向量的原因是什么？
10. 10 万条向量为什么不需要 HNSW？

---

## 十一、按依赖排的学习顺序

```
第 1 周  HTTP + SSE（最容易验证：用 curl 就能试通）
第 2 周  Keystore + AES-GCM（有明确的"对/错"判定：反编译搜不到 Key 就算对）
第 3 周  工具调用循环（报文序列必须手画一遍才记得住）
第 4 周  pHash（纯算法，有现成图片可以立刻验证）
第 5 周  BM25 + 向量 + 融合排序（这三块要一起学，单独学没意义）
第 6 周  Canvas 输入框等 UI 细节（最后学，因为最容易改）
```

**验证方式比学习方式更重要**：每一块都要有一个"能在 5 分钟内跑出结果"的验证手段。没有验证手段的知识，学完就忘。

---

*本文所有代码片段来自 `PocketAgent`（已在真机验证）或本方案的参考实现。算法部分为原理说明，落地代码见后续批次。*
