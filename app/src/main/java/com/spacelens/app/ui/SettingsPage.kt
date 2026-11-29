package com.spacelens.app.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.spacelens.app.BuildConfig
import com.spacelens.app.core.AppStats
import com.spacelens.app.core.CrashLog
import com.spacelens.app.core.Trash
import com.spacelens.app.core.ai.AiConfig
import com.spacelens.app.core.ai.AiSettings
import com.spacelens.app.core.ai.ApiClient
import com.spacelens.app.core.ai.CostLedger
import com.spacelens.app.core.ai.KeyVault
import java.util.Locale

/** 设置页：四项权限、回收站、版本信息。 */
class SettingsPage(context: Context) : LinearLayout(context) {

    var onClose: (() -> Unit)? = null
    var onTrash: (() -> Unit)? = null
    var onTags: (() -> Unit)? = null
    var onMemory: (() -> Unit)? = null
    var onChat: (() -> Unit)? = null
    var onCrashLog: (() -> Unit)? = null
    var onRequestCamera: (() -> Unit)? = null
    private val handler = Handler(Looper.getMainLooper())
    private val rows = ArrayList<Row>()
    private val trashRow = LinearLayout(context)
    private val trashLine = TextView(context)
    private val crashLine = TextView(context)

    private val vault by lazy { KeyVault(context) }
    private var savedKey: String? = null
    private var keyIsMask = false
    private var updatingKey = false
    private var aiEnabled = false
    private var aiLocalOnly = false
    private lateinit var aiBody: LinearLayout
    private lateinit var aiMasterToggle: TextView
    private lateinit var aiBase: EditText
    private lateinit var aiKey: EditText
    private lateinit var aiKeyShow: TextView
    private lateinit var aiKeyStatus: TextView
    private lateinit var aiKeyError: TextView
    private lateinit var aiModel: EditText
    private lateinit var aiTestResult: TextView
    private lateinit var aiLocalToggle: TextView
    private lateinit var aiLocalNote: TextView
    private lateinit var aiBudget: EditText
    private lateinit var aiPrice: EditText
    private lateinit var aiUsage: TextView
    private val hideKeyReveal = Runnable { endKeyReveal() }

    private data class Row(
            val action: TextView,
            val check: () -> Boolean,
            val open: () -> Unit,
    )

    init {
        orientation = VERTICAL
        setBackgroundColor(Theme.palette.bg)
        setPadding(dp(18f), dp(10f), dp(18f), dp(92f))

        val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(context).apply {
            text = "设置"
            textSize = 24f
            typeface = Draw.SANS_MEDIUM
            setTextColor(Theme.palette.text)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        top.addView(TextView(context).apply {
            text = "关闭"
            textSize = 13f
            setTextColor(Theme.palette.muted)
            setPadding(dp(12f), dp(10f), 0, dp(10f))
            setOnClickListener { onClose?.invoke() }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(top, LayoutParams(LayoutParams.MATCH_PARENT, dp(54f)))

        val scroll = ScrollView(context)
        val body = LinearLayout(context).apply { orientation = VERTICAL }
        scroll.addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        body.addView(section("权限"), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addPermission(body, "所有文件访问",
                "用来扫描和整理手机里的文件。\n没有它只能看到系统允许的少部分目录。",
                { allFiles() }, { openAllFiles() })
        addPermission(body, "使用情况访问",
                "用来读取每个应用占了多少空间。\n这是系统级权限，只能在系统设置里开。",
                { AppStats.hasUsageAccess(context) }, { openUsage() })
        addPermission(body, "通知",
                "传输服务在后台运行时需要一条常驻通知，\n没有它服务会被系统杀掉。",
                { notifications() }, { openNotifications() })
        addPermission(body, "相机",
                "扫码连接电脑时要用。",
                { camera() }, { requestCamera() })

        buildAiSection(body)

        body.addView(section("诊断"), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val diagRow = LinearLayout(context).apply {
            orientation = VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            background = rounded(Theme.palette.panelSunken, Theme.palette.line, 12f)
            setOnClickListener { onCrashLog?.invoke() }
        }
        val diagHead = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        crashLine.apply {
            textSize = 14f
            setTextColor(Theme.palette.text2)
        }
        diagHead.addView(crashLine, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        diagHead.addView(TextView(context).apply {
            text = "进入 ›"
            textSize = 12f
            setTextColor(Theme.palette.brand)
            setPadding(dp(8f), 0, 0, 0)
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        diagRow.addView(diagHead, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        diagRow.addView(TextView(context).apply {
            text = "崩溃时自动记录，只存在本机，不会上传。"
            textSize = 11f
            setTextColor(Theme.palette.muted)
            setPadding(0, dp(5f), 0, 0)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        body.addView(diagRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        body.addView(section("其他"), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        trashRow.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            background = rounded(Theme.palette.panelSunken, Theme.palette.line, 12f)
            setOnClickListener {
                android.util.Log.d("FileLensSettings", "trash row clicked")
                val callback = onTrash
                if (callback == null) {
                    android.util.Log.e("FileLensSettings", "trash callback is null")
                    android.widget.Toast.makeText(context, "回收站打开失败",
                            android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    try {
                        callback.invoke()
                    } catch (t: Throwable) {
                        android.util.Log.e("FileLensSettings", "open trash failed", t)
                        android.widget.Toast.makeText(context, "回收站打开失败",
                                android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        trashLine.apply {
            textSize = 14f
            setTextColor(Theme.palette.text2)
        }
        trashRow.addView(trashLine, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        trashRow.addView(TextView(context).apply {
            text = "进入 ›"
            textSize = 12f
            setTextColor(Theme.palette.brand)
            setPadding(dp(8f), 0, 0, 0)
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        body.addView(trashRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val tagsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            background = rounded(Theme.palette.panelSunken, Theme.palette.line, 12f)
            setOnClickListener { onTags?.invoke() }
        }
        tagsRow.addView(TextView(context).apply {
            text = "标签分类"
            textSize = 14f
            setTextColor(Theme.palette.text2)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        tagsRow.addView(TextView(context).apply {
            text = "进入 ›"
            textSize = 12f
            setTextColor(Theme.palette.brand)
            setPadding(dp(8f), 0, 0, 0)
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        val tagsLp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        tagsLp.topMargin = dp(8f)
        body.addView(tagsRow, tagsLp)

        val memoryRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            background = rounded(Theme.palette.panelSunken, Theme.palette.line, 12f)
            setOnClickListener { onMemory?.invoke() }
        }
        memoryRow.addView(TextView(context).apply {
            text = "记忆与工作区"
            textSize = 14f
            setTextColor(Theme.palette.text2)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        memoryRow.addView(TextView(context).apply {
            text = "进入 ›"
            textSize = 12f
            setTextColor(Theme.palette.brand)
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        val memoryLp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        memoryLp.topMargin = dp(8f)
        body.addView(memoryRow, memoryLp)

        val chatRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            background = rounded(Theme.palette.panelSunken, Theme.palette.line, 12f)
            setOnClickListener { onChat?.invoke() }
        }
        chatRow.addView(TextView(context).apply {
            text = "AI 对话"
            textSize = 14f
            setTextColor(Theme.palette.text2)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        chatRow.addView(TextView(context).apply {
            text = "进入 ›"
            textSize = 12f
            setTextColor(Theme.palette.brand)
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        val chatLp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        chatLp.topMargin = dp(8f)
        body.addView(chatRow, chatLp)

        body.addView(TextView(context).apply {
            text = "FileLens ${BuildConfig.VERSION_NAME} · HU4222"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Theme.palette.muted)
            setPadding(0, dp(22f), 0, 0)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        refresh()
    }

    // ------------------------------------------------------------ AI 配置

    /**
     * AI 配置区。卡片样式沿用「权限」区：panel 底 + line 描边 + 12dp 圆角。
     * 总开关关闭时只留开关本身，其余控件整块 GONE（不是置灰）。
     */
    private fun buildAiSection(parent: LinearLayout) {
        val cfg = AiSettings.load(context)
        savedKey = vault.apiKey
        aiEnabled = cfg.enabled
        aiLocalOnly = cfg.localOnly

        parent.addView(section("AI 配置"), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val master = card()
        val masterHead = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val masterText = LinearLayout(context).apply { orientation = VERTICAL }
        masterText.addView(aiTitle("AI 能力总开关"))
        masterText.addView(TextView(context).apply {
            text = "关闭后不显示任何 AI 配置项"
            textSize = 11f
            setTextColor(Theme.palette.muted)
            setPadding(0, dp(3f), 0, 0)
        })
        aiMasterToggle = togglePill(aiEnabled)
        aiMasterToggle.setOnClickListener { setAiEnabled(!aiEnabled) }
        masterHead.addView(masterText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        masterHead.addView(aiMasterToggle, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        master.addView(masterHead, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        master.setOnClickListener { setAiEnabled(!aiEnabled) }
        parent.addView(master, cardLp())

        aiBody = LinearLayout(context).apply { orientation = VERTICAL }
        parent.addView(aiBody, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Base URL
        val baseCard = card()
        baseCard.addView(aiTitle("Base URL"))
        aiBase = aiField("https://api.deepseek.com",
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        aiBase.setText(cfg.baseUrl)
        aiBase.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) normalizeBaseUrlField()
        }
        baseCard.addView(aiBase, fieldLp())
        baseCard.addView(aiHint("默认 https://api.deepseek.com；失焦时自动补全协议并去掉末尾斜杠。"))
        aiBody.addView(baseCard, cardLp())

        // API Key
        val keyCard = card()
        val keyHead = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        keyHead.addView(aiTitle("API Key"), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        aiKeyStatus = TextView(context).apply {
            textSize = 11f
            setTextColor(Theme.palette.muted)
        }
        keyHead.addView(aiKeyStatus, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        keyCard.addView(keyHead, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val keyRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        aiKey = aiField("sk-xxxxxxxxxxxxxxxxxxxxxxxx",
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        aiKey.typeface = Typeface.MONOSPACE
        aiKey.imeOptions = EditorInfo.IME_ACTION_DONE
        aiKey.setOnEditorActionListener { _, _, _ ->
            aiKey.clearFocus()
            hideKeyboard(aiKey)
            true
        }
        aiKey.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                if (keyIsMask) {
                    updatingKey = true
                    aiKey.setText("")
                    keyIsMask = false
                    updatingKey = false
                }
                aiKey.transformationMethod = PasswordTransformationMethod.getInstance()
                aiKey.setTextColor(Theme.palette.text)
            } else {
                onKeyBlur()
            }
        }
        aiKey.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (updatingKey) return
                keyIsMask = false
                aiKey.setTextColor(Theme.palette.text)
                if (aiKeyError.visibility == View.VISIBLE) showKeyError(null)
            }
        })
        val keyLp = LayoutParams(0, dp(44f), 1f)
        keyLp.rightMargin = dp(8f)
        keyRow.addView(aiKey, keyLp)
        aiKeyShow = TextView(context).apply {
            text = "显示"
            textSize = 12f
            setTextColor(Theme.palette.brand)
            setPadding(dp(8f), dp(10f), 0, dp(10f))
            setOnClickListener { revealKey() }
        }
        keyRow.addView(aiKeyShow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        keyCard.addView(keyRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        keyCard.addView(aiHint("仅保存在本机，Android Keystore 加密，不上传。\n" +
                "Key 从服务商控制台获取，本应用不提供、不代购。"))
        aiKeyError = TextView(context).apply {
            textSize = 11f
            setTextColor(Theme.palette.danger)
            setPadding(0, dp(5f), 0, 0)
            visibility = View.GONE
        }
        keyCard.addView(aiKeyError, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        aiBody.addView(keyCard, cardLp())

        // 对话模型名
        val modelCard = card()
        modelCard.addView(aiTitle("对话模型名"))
        aiModel = aiField("deepseek-flash", InputType.TYPE_CLASS_TEXT)
        aiModel.setText(cfg.chatModel)
        modelCard.addView(aiModel, fieldLp())
        modelCard.addView(aiHint("默认 deepseek-flash；以服务商控制台列出的模型名为准。"))
        aiBody.addView(modelCard, cardLp())

        // 测试连通
        val testCard = card()
        val testButton = TextView(context).apply {
            text = "测试连通"
            textSize = 14f
            typeface = Draw.SANS_MEDIUM
            gravity = Gravity.CENTER
            setTextColor(Theme.palette.brand)
            background = rounded(Theme.palette.brandSoft, Theme.palette.brand, 10f)
            isClickable = true
            setOnClickListener { runConnectionTest() }
        }
        testCard.addView(testButton, LayoutParams(LayoutParams.MATCH_PARENT, dp(44f)))
        aiTestResult = TextView(context).apply {
            textSize = 12f
            visibility = View.GONE
            setPadding(0, dp(8f), 0, 0)
        }
        testCard.addView(aiTestResult, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        testCard.addView(aiHint("只有点这个按钮才会向服务商发一次最小请求；填 Key 或失焦都不会联网。"))
        aiBody.addView(testCard, cardLp())

        // 仅本地模式
        val localCard = card()
        val localHead = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        localHead.addView(aiTitle("仅本地模式"), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        aiLocalToggle = togglePill(aiLocalOnly)
        aiLocalToggle.setOnClickListener { setLocalOnly(!aiLocalOnly) }
        localHead.addView(aiLocalToggle, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        localCard.addView(localHead, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        aiLocalNote = aiHint("开启后所有上传路径禁用。本批次只记录状态并提示，调用拦截在后续批次接入。")
        localCard.addView(aiLocalNote, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        aiBody.addView(localCard, cardLp())

        // 月预算、单价、本月用量
        val usageCard = card()
        usageCard.addView(aiTitle("用量与预算"))
        aiBudget = numberField()
        aiBudget.setText(formatNumber(cfg.monthlyBudget))
        aiBudget.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveBudgetAndPrice()
        }
        usageCard.addView(settingRow("月预算（元）", aiBudget), rowLp())
        aiPrice = numberField()
        aiPrice.setText(formatNumber(CostLedger.priceIn(context)))
        aiPrice.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveBudgetAndPrice()
        }
        usageCard.addView(settingRow("单价（元 / 百万 token）", aiPrice), rowLp())
        usageCard.addView(TextView(context).apply {
            text = "本月用量"
            textSize = 13f
            typeface = Draw.SANS_MEDIUM
            setTextColor(Theme.palette.text2)
            setPadding(0, dp(10f), 0, 0)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        aiUsage = TextView(context).apply {
            textSize = 13f
            setTextColor(Theme.palette.text2)
            setPadding(0, dp(4f), 0, 0)
        }
        usageCard.addView(aiUsage, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        usageCard.addView(aiHint("预算或单价填 0 表示不估算费用；填了才会在用量后显示「约 ¥」。"))
        aiBody.addView(usageCard, cardLp())

        // 清除 API 配置
        val clearCard = card()
        val clear = TextView(context).apply {
            text = "清除 API 配置"
            textSize = 14f
            typeface = Draw.SANS_MEDIUM
            gravity = Gravity.CENTER
            setTextColor(Theme.palette.danger)
            setPadding(0, dp(10f), 0, dp(10f))
            isClickable = true
            setOnClickListener { confirmClearKey() }
        }
        clearCard.addView(clear, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        clearCard.addView(aiHint("只删除本机保存的 API Key（含 Keystore 密文），Base URL、模型名与预算保留。"))
        aiBody.addView(clearCard, cardLp())

        refreshAiVisibility()
        refreshKeyStatus()
        refreshUsage()
        showKeyMask()
    }

    private fun card(): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        background = rounded(Theme.palette.panel, Theme.palette.line, 12f)
    }

    private fun cardLp(): LayoutParams = LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(8f)
    }

    private fun fieldLp(): LayoutParams = LayoutParams(
            LayoutParams.MATCH_PARENT, dp(44f)).apply {
        topMargin = dp(6f)
    }

    private fun rowLp(): LayoutParams = LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(6f)
    }

    private fun aiTitle(text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = 14f
        typeface = Draw.SANS_MEDIUM
        setTextColor(Theme.palette.text)
    }

    private fun aiHint(text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = 11f
        setTextColor(Theme.palette.muted)
        setLineSpacing(dp(2f).toFloat(), 1f)
        setPadding(0, dp(5f), 0, 0)
    }

    private fun aiField(hint: String, input: Int): EditText = EditText(context).apply {
        this.hint = hint
        textSize = 14f
        setTextColor(Theme.palette.text)
        setHintTextColor(Theme.palette.muted)
        setSingleLine(true)
        inputType = input
        imeOptions = EditorInfo.IME_ACTION_DONE
        setPadding(dp(10f), 0, dp(10f), 0)
        background = rounded(Theme.palette.panelSunken, Theme.palette.line, 10f)
        minHeight = dp(44f)
        setOnEditorActionListener { _, _, _ ->
            clearFocus()
            hideKeyboard(this)
            true
        }
    }

    private fun numberField(): EditText = aiField("0",
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL).apply {
        setTextColor(Theme.palette.text)
    }

    private fun settingRow(label: String, field: EditText): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(context).apply {
            text = label
            textSize = 13f
            setTextColor(Theme.palette.text2)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        row.addView(field, LayoutParams(dp(118f), dp(40f)))
        return row
    }

    private fun togglePill(on: Boolean): TextView = TextView(context).apply {
        textSize = 12f
        gravity = Gravity.CENTER
        minWidth = dp(48f)
        setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
        setToggle(this, on)
    }

    private fun setToggle(t: TextView, on: Boolean) {
        if (on) {
            t.text = "开"
            t.setTextColor(Theme.palette.brand)
            t.background = rounded(Theme.palette.brandSoft, Theme.palette.brand, Radius.PILL)
        } else {
            t.text = "关"
            t.setTextColor(Theme.palette.muted)
            t.background = rounded(Theme.palette.panelSunken, Theme.palette.line, Radius.PILL)
        }
    }

    private fun hideKeyboard(v: View) {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(v.windowToken, 0)
    }

    private fun refreshAiVisibility() {
        aiBody.visibility = if (aiEnabled) View.VISIBLE else View.GONE
        setToggle(aiMasterToggle, aiEnabled)
    }

    private fun setAiEnabled(on: Boolean) {
        if (aiEnabled == on) return
        aiEnabled = on
        saveAiConfig()
        refreshAiVisibility()
        if (on) showAiIntroIfNeeded()
    }

    private fun setLocalOnly(on: Boolean) {
        aiLocalOnly = on
        setToggle(aiLocalToggle, on)
        aiLocalNote.setTextColor(if (on) Theme.palette.warn else Theme.palette.muted)
        saveAiConfig()
    }

    private fun refreshKeyStatus() {
        val yes = savedKey != null
        aiKeyStatus.text = if (yes) "已配置" else "未配置"
        aiKeyStatus.setTextColor(if (yes) Theme.palette.ok else Theme.palette.muted)
    }

    private fun showKeyError(message: String?) {
        if (message.isNullOrEmpty()) {
            aiKeyError.text = ""
            aiKeyError.visibility = View.GONE
        } else {
            aiKeyError.text = message
            aiKeyError.visibility = View.VISIBLE
        }
    }

    /** 失焦时只做格式校验，不发请求。 */
    private fun onKeyBlur() {
        if (keyIsMask) return
        val raw = aiKey.text.toString().trim()
        if (raw.isEmpty()) {
            if (savedKey == null) showKeyError("请填入 API Key")
            showKeyMask()
            return
        }
        val error = validateKey(raw)
        if (error != null) {
            showKeyError(error)
            return
        }
        vault.apiKey = raw
        savedKey = raw
        refreshKeyStatus()
        showKeyMask()
    }

    private fun validateKey(key: String?): String? = when {
        key.isNullOrEmpty() -> "请填入 API Key"
        !key.startsWith("sk-") -> "Key 通常以 sk- 开头，请检查是否复制完整"
        key.length < 20 -> "Key 长度偏短，请确认没有漏复制"
        else -> null
    }

    /** 未聚焦时显示 sk-****abcd；聚焦编辑时显示圆点。 */
    private fun showKeyMask() {
        handler.removeCallbacks(hideKeyReveal)
        updatingKey = true
        aiKey.transformationMethod = null
        if (aiKey.hasFocus()) {
            if (keyIsMask) {
                aiKey.setText("")
                keyIsMask = false
            }
            aiKey.setTextColor(Theme.palette.text)
        } else if (savedKey != null) {
            aiKey.setText(KeyVault.maskKey(savedKey))
            keyIsMask = true
            aiKey.setTextColor(Theme.palette.muted)
        } else {
            aiKey.setText("")
            keyIsMask = false
            aiKey.setTextColor(Theme.palette.text)
        }
        updatingKey = false
    }

    private fun revealKey() {
        val plain = when {
            keyIsMask -> savedKey
            aiKey.text.isNotEmpty() -> aiKey.text.toString()
            else -> savedKey
        }
        if (plain.isNullOrBlank()) {
            showKeyError("请填入 API Key")
            return
        }
        showKeyError(null)
        handler.removeCallbacks(hideKeyReveal)
        updatingKey = true
        aiKey.transformationMethod = null
        aiKey.setText(plain)
        aiKey.setSelection(plain.length)
        aiKey.setTextColor(Theme.palette.text)
        keyIsMask = false
        updatingKey = false
        // 明文只停 5 秒，之后自动恢复，不依赖用户再点一次
        handler.postDelayed(hideKeyReveal, 5_000L)
    }

    private fun endKeyReveal() {
        if (aiKey.hasFocus()) {
            aiKey.transformationMethod = PasswordTransformationMethod.getInstance()
            aiKey.setTextColor(Theme.palette.text)
        } else {
            showKeyMask()
        }
    }

    private fun normalizeBaseUrlField() {
        val normalized = AiSettings.normalizeBaseUrl(aiBase.text.toString())
        if (normalized != aiBase.text.toString()) {
            aiBase.setText(normalized)
            aiBase.setSelection(normalized.length)
        }
        saveAiConfig()
    }

    private fun currentConfig(): AiConfig {
        val loaded = AiSettings.load(context)
        return loaded.copy(
                baseUrl = AiSettings.normalizeBaseUrl(aiBase.text.toString()),
                chatModel = aiModel.text.toString().trim().ifBlank { AiConfig.DEFAULT_CHAT_MODEL },
                enabled = aiEnabled,
                localOnly = aiLocalOnly,
                monthlyBudget = parseNumber(aiBudget.text.toString()),
        )
    }

    private fun saveAiConfig() {
        AiSettings.save(context, currentConfig())
    }

    private fun parseNumber(raw: String): Float =
            raw.trim().replace(',', '.').toFloatOrNull()?.coerceAtLeast(0f) ?: 0f

    private fun formatNumber(v: Float): String = when {
        v <= 0f -> ""
        v % 1f == 0f -> v.toInt().toString()
        else -> v.toString()
    }

    private fun saveBudgetAndPrice() {
        val budget = parseNumber(aiBudget.text.toString())
        val price = parseNumber(aiPrice.text.toString())
        AiSettings.save(context, currentConfig().copy(monthlyBudget = budget))
        CostLedger.setPrice(context, price, price)
        refreshUsage()
    }

    private fun refreshUsage() {
        val usage = CostLedger.usage(context)
        val priceIn = CostLedger.priceIn(context)
        val priceOut = CostLedger.priceOut(context)
        val base = "已调用 ${usage.calls} 次 · 输入 ${usage.tokensIn} · 输出 ${usage.tokensOut}"
        aiUsage.text = if (priceIn > 0f || priceOut > 0f) {
            base + String.format(Locale.US, " · 约 ¥%.2f", usage.cost(priceIn, priceOut))
        } else {
            base
        }
    }

    /** 当前可用的 Key：掩码态取已保存的，编辑态取输入框里的。 */
    private fun currentKey(): String? = when {
        keyIsMask -> savedKey
        aiKey.text.isNotEmpty() -> aiKey.text.toString().trim()
        else -> savedKey
    }

    /** 只有点「测试连通」才会走到这里，会真发一次最小请求。 */
    private fun runConnectionTest() {
        val key = currentKey()
        val error = validateKey(key)
        if (error != null) {
            showKeyError(error)
            return
        }
        if (key != savedKey) {
            vault.apiKey = key!!
            savedKey = key
            refreshKeyStatus()
        }
        showKeyError(null)
        saveAiConfig()
        aiTestResult.visibility = View.VISIBLE
        aiTestResult.setTextColor(Theme.palette.muted)
        aiTestResult.text = "正在连接…"
        val cfg = currentConfig()
        ApiClient().testConnection(cfg, key) { ok, message ->
            handler.post {
                if (ok) {
                    aiTestResult.visibility = View.VISIBLE
                    aiTestResult.setTextColor(Theme.palette.ok)
                    aiTestResult.text = message
                    // 测试本身也花额度，按估算口径记一次
                    CostLedger.record(context,
                            CostLedger.estimateMessages(
                                    listOf(ApiClient.ChatMessage("user", "ping"))), 1)
                    refreshUsage()
                    if (!aiKey.hasFocus()) showKeyMask()
                } else {
                    aiTestResult.visibility = View.GONE
                    showKeyError(message)
                }
            }
        }
    }

    private fun showAiIntroIfNeeded() {
        if (AiSettings.introSeen(context)) return
        val activity = findActivity() ?: return
        Dialogs.showMessage(
                activity,
                "关于 AI 与隐私",
                "本应用不会把任何内容上传到自己的服务器。AI 功能通过你填写的服务商直连调用，" +
                        "扣的是你账户的额度。默认情况下只有文件名、路径片段与标签会被发送；" +
                        "文档正文与图片必须由你逐次确认后才会发出。",
                positive = "知道了",
                onPositive = { AiSettings.markIntroSeen(context) },
                negative = "不再提示",
                onNegative = { AiSettings.markIntroSeen(context) },
        )
    }

    private fun confirmClearKey() {
        val activity = findActivity()
        if (activity == null) {
            clearKeyNow()
            return
        }
        Dialogs.showMessage(
                activity,
                "清除 API 配置",
                "将删除本机保存的 API Key（Keystore 密文一并删除），" +
                        "Base URL、模型名与预算保持不变。此操作不可恢复。",
                positive = "清除",
                onPositive = { clearKeyNow() },
                negative = "取消",
        )
    }

    private fun clearKeyNow() {
        vault.clear()
        savedKey = null
        handler.removeCallbacks(hideKeyReveal)
        updatingKey = true
        aiKey.transformationMethod = PasswordTransformationMethod.getInstance()
        aiKey.setText("")
        keyIsMask = false
        aiKey.setTextColor(Theme.palette.text)
        updatingKey = false
        showKeyError(null)
        aiTestResult.visibility = View.GONE
        refreshKeyStatus()
        Toast.makeText(context, "已清除 API 配置", Toast.LENGTH_SHORT).show()
    }

    private fun addPermission(
            parent: LinearLayout,
            title: String,
            description: String,
            check: () -> Boolean,
            open: () -> Unit,
    ) {
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = rounded(Theme.palette.panel, Theme.palette.line, 12f)
        }
        val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(context).apply {
            text = title
            textSize = 14f
            typeface = Draw.SANS_MEDIUM
            setTextColor(Theme.palette.text)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val action = TextView(context).apply {
            textSize = 12f
            setPadding(dp(8f), dp(4f), 0, dp(4f))
            setOnClickListener { open() }
        }
        head.addView(action, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        card.addView(head, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.addView(TextView(context).apply {
            text = description
            textSize = 11f
            setTextColor(Theme.palette.muted)
            setPadding(0, dp(5f), 0, 0)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.setOnClickListener { open() }
        val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(8f)
        parent.addView(card, lp)
        rows.add(Row(action, check, open))
    }

    fun refresh() {
        for (row in rows) {
            val yes = row.check()
            row.action.text = if (yes) "已授权 ✓" else "去授权 ›"
            row.action.setTextColor(if (yes) Theme.palette.ok else Theme.palette.warn)
        }
        val items = Trash.entries(context)
        val bytes = items.sumOf { it.size }
        trashLine.text = "回收站 · ${items.size} 项 · " +
                android.text.format.Formatter.formatFileSize(context, bytes)
        crashLine.text = "崩溃日志 · ${CrashLog.count(context)} 份"
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refresh()
    }

    private fun allFiles(): Boolean =
            if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
            else ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                    PackageManager.PERMISSION_GRANTED

    private fun notifications(): Boolean =
            Build.VERSION.SDK_INT < 33 ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED

    private fun camera(): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED

    private fun launch(intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            try {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + context.packageName)))
            } catch (_: Throwable) {
                // 系统设置也不可用时保持页面，不静默崩溃。
            }
        }
    }

    private fun openAllFiles() {
        launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + context.packageName)))
    }

    private fun openUsage() {
        launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
    }

    private fun openNotifications() {
        launch(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        })
    }

    private fun requestCamera() {
        onRequestCamera?.invoke()
        if (onRequestCamera == null) {
            val activity = findActivity()
            if (activity == null) {
                openAppDetails()
            } else {
                activity.requestPermissions(arrayOf(Manifest.permission.CAMERA), 9101)
                postDelayed({ refresh() }, 500L)
            }
        }
    }

    private fun findActivity(): Activity? {
        var c: Context = context
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }

    fun openAppDetails() {
        launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + context.packageName)))
    }

    private fun section(text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = 11f
        setTextColor(Theme.palette.muted)
        setPadding(dp(2f), dp(14f), 0, dp(4f))
    }

    private fun rounded(fill: Int, stroke: Int, radiusDp: Float): GradientDrawable =
            GradientDrawable().apply {
                cornerRadius = dp(radiusDp).toFloat()
                setColor(fill)
                setStroke(dp(1f).coerceAtLeast(1), stroke)
            }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()
}
