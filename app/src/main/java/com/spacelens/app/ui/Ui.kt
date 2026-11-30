package com.spacelens.app.ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** 组件入口：页面只传文案与回调，不传颜色和尺寸。 */
object Ui {

    enum class Style { PRIMARY, SECONDARY, DANGER }
    enum class StateVariant { NO_DATA, NO_RESULT, ERROR }

    /** 输入框背景：聚焦时 brand 描边，其余 line 描边，全站 EditText 统一使用。 */
    fun inputBackground(context: Context): android.graphics.drawable.Drawable {
        val d = context.resources.displayMetrics.density
        fun shape(stroke: Int) = GradientDrawable().apply {
            cornerRadius = 12f * d
            setColor(Theme.palette.panelSunken)
            setStroke((1f * d).toInt().coerceAtLeast(1), stroke)
        }
        return android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(Theme.palette.brand))
            addState(intArrayOf(), shape(Theme.palette.line))
        }
    }

    fun card(parent: ViewGroup): LinearLayout {
        val card = LinearLayout(parent.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(Space.m), dp(Space.m), dp(Space.m), dp(Space.m))
            Shadow.card(this, Theme.palette.panel, Theme.palette.line, Radius.L.toFloat())
            // 矢量双层阴影（环境 6dp/alpha 5 + 接触 2dp/alpha 9），硬件加速可用，不开软件层。
        }
        parent.addView(card, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
    }

    fun row(
            context: Context,
            title: String,
            subtitle: String = "",
            right: String = "",
            first: Boolean = false,
            onClick: (() -> Unit)? = null,
    ): LinearLayout {
        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(56)
        }
        val line = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(Space.m), dp(Space.s), dp(Space.m), dp(Space.s))
        }
        val text = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        text.addView(TextView(context).apply {
            this.text = title
            textSize = Type.body
            setTextColor(Theme.palette.text)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        })
        if (subtitle.isNotEmpty()) {
            text.addView(TextView(context).apply {
                this.text = subtitle
                textSize = Type.caption
                setTextColor(Theme.palette.muted)
                setPadding(0, dp(Space.xs), 0, 0)
            })
        }
        line.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (right.isNotEmpty()) {
            line.addView(TextView(context).apply {
                this.text = right
                textSize = Type.caption
                setTextColor(Theme.palette.muted)
            })
        }
        outer.addView(line, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))
        if (!first) {
            val d = View(context).apply { setBackgroundColor(Theme.palette.line) }
            outer.addView(d, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                leftMargin = dp(Space.m)
            })
        }
        if (onClick != null) {
            outer.isClickable = true
            outer.setOnClickListener { onClick() }
            Motion.pressable(outer)
        }
        return outer
    }

    fun button(context: Context, text: String, style: Style = Style.PRIMARY,
               onClick: () -> Unit): TextView {
        val (fill, fg) = when (style) {
            Style.PRIMARY -> Theme.palette.brand to onBrand()
            Style.SECONDARY -> Theme.palette.panelSunken to Theme.palette.text2
            Style.DANGER -> Theme.palette.danger to onBrand()
        }
        val tv = TextView(context).apply {
            this.text = text
            textSize = Type.body
            gravity = Gravity.CENTER
            setTextColor(fg)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            background = GradientDrawable().apply {
                cornerRadius = dp(Radius.M).toFloat()
                setColor(fill)
                setStroke(maxOf(1, dp(1)), if (style == Style.SECONDARY)
                    Theme.palette.line else fill)
            }
            setPadding(dp(Space.m), 0, dp(Space.m), 0)
            isClickable = true
            setOnClickListener { onClick() }
        }
        Motion.pressable(tv)
        return tv
    }

    fun empty(context: Context, text: String, action: String = "重试",
              onClick: (() -> Unit)? = null): LinearLayout {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(Space.xl), dp(Space.xxl), dp(Space.xl), dp(Space.xxl))
        }
        box.addView(TextView(context).apply {
            this.text = text
            textSize = Type.body
            gravity = Gravity.CENTER
            setTextColor(Theme.palette.muted)
        })
        onClick?.let { click ->
            val b = button(context, action, Style.SECONDARY, click)
            val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
            lp.topMargin = dp(Space.m)
            box.addView(b, lp)
        }
        return box
    }

    /** 空态/无结果/错误三变体；错误必须带原因。 */
    fun state(
            context: Context,
            variant: StateVariant,
            title: String,
            body: String = "",
            action: String = "",
            onClick: (() -> Unit)? = null,
    ): LinearLayout {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(Space.xl), dp(Space.xxl), dp(Space.xl), dp(Space.xxl))
        }
        box.addView(View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(Radius.S).toFloat()
                setColor(Theme.palette.brandSoft)
            }
        }, LinearLayout.LayoutParams(dp(32), dp(32)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(Space.m)
        })
        box.addView(TextView(context).apply {
            text = title
            textSize = Type.headline
            gravity = Gravity.CENTER
            setTextColor(Theme.palette.text)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        val detail = when {
            variant == StateVariant.ERROR && body.isBlank() -> "原因：未提供"
            variant == StateVariant.ERROR -> "原因：$body"
            else -> body
        }
        if (detail.isNotBlank()) {
            box.addView(TextView(context).apply {
                text = detail
                textSize = Type.caption
                gravity = Gravity.CENTER
                setTextColor(if (variant == StateVariant.ERROR)
                    Theme.palette.danger else Theme.palette.muted)
                setPadding(0, dp(Space.s), 0, 0)
            })
        }
        if (action.isNotBlank() && onClick != null) {
            val b = button(context, action, Style.SECONDARY, onClick)
            box.addView(b, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply {
                topMargin = dp(Space.m)
            })
        }
        return box
    }

    /** 一次性提示条：关闭后按 key 永久记住。 */
    fun hintBar(
            context: Context,
            key: String,
            text: String,
            action: String = "",
            onAction: (() -> Unit)? = null,
    ): View {
        val prefs = context.getSharedPreferences("ui_hints", Context.MODE_PRIVATE)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(Space.m), dp(Space.s), dp(Space.s), dp(Space.s))
            background = GradientDrawable().apply {
                cornerRadius = dp(Radius.M).toFloat()
                setColor(Theme.palette.brandSoft)
                setStroke(dp(1), Theme.palette.brand)
            }
        }
        if (prefs.getBoolean(key, false)) {
            root.visibility = View.GONE
            return root
        }
        root.addView(TextView(context).apply {
            this.text = text
            textSize = Type.caption
            setTextColor(Theme.palette.text2)
            setLineSpacing(dp(2).toFloat(), 1f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (action.isNotBlank() && onAction != null) {
            root.addView(TextView(context).apply {
                this.text = action
                textSize = Type.caption
                setTextColor(Theme.palette.brand)
                setPadding(dp(Space.s), 0, dp(Space.s), 0)
                isClickable = true
                setOnClickListener { onAction() }
                Motion.pressable(this)
            })
        }
        root.addView(TextView(context).apply {
            this.text = "×"
            textSize = Type.headline
            setTextColor(Theme.palette.muted)
            gravity = Gravity.CENTER
            setPadding(dp(Space.s), 0, dp(Space.s), 0)
            isClickable = true
            setOnClickListener {
                prefs.edit().putBoolean(key, true).apply()
                root.visibility = View.GONE
            }
        })
        return root
    }

    /** 数字用等宽字形，避免列表滚动时左右跳动。 */
    fun numberText(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = Type.mono
        setTextColor(Theme.palette.text)
        typeface = Typeface.MONOSPACE
        fontFeatureSettings = "tnum"
    }

    /** 路径不省略：最多 2 行，超出末尾渐隐；点击看全文并可复制。 */
    fun pathText(context: Context, text: String): TextView {
        val view = FadePathText(context).apply {
            this.text = text
            textSize = Type.caption
            setTextColor(Theme.palette.muted)
            maxLines = 2
            ellipsize = null
            fontFeatureSettings = "tnum"
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(2), 0, 0)
            isClickable = true
        }
        view.setOnClickListener { showFullPath(context, text) }
        return view
    }

    private fun showFullPath(context: Context, path: String) {
        val scroll = ScrollView(context)
        val text = TextView(context).apply {
            this.text = path
            textSize = Type.body
            setTextColor(Theme.palette.text)
            setTextIsSelectable(true)
            setPadding(dp(Space.l), dp(Space.m), dp(Space.l), dp(Space.m))
        }
        scroll.addView(text)
        val dialog = AlertDialog.Builder(context)
                .setTitle("完整路径")
                .setView(scroll)
                .setNegativeButton("关闭", null)
                .setPositiveButton("复制路径", null)
                .create()
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(
                    android.graphics.drawable.ColorDrawable(Theme.palette.panel))
            text.setTextColor(Theme.palette.text)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(Theme.palette.brand)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(Theme.palette.brand)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("path", path))
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private class FadePathText(context: Context) : TextView(context) {
        private val fade = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            fade.shader = LinearGradient(0f, height * 0.55f, 0f, height.toFloat(),
                    android.graphics.Color.TRANSPARENT, Theme.palette.panel,
                    Shader.TileMode.CLAMP)
            canvas.drawRect(0f, height * 0.55f, width.toFloat(), height.toFloat(), fade)
        }
    }

    fun section(context: Context, title: String, action: String = "",
                onClick: (() -> Unit)? = null): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(Space.m), dp(Space.s), dp(Space.m), dp(Space.s))
        }
        row.addView(TextView(context).apply {
            this.text = title
            textSize = Type.headline
            setTextColor(Theme.palette.text)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (action.isNotEmpty()) {
            row.addView(TextView(context).apply {
                this.text = action
                textSize = Type.caption
                setTextColor(Theme.palette.brand)
                setPadding(dp(Space.s), 0, 0, 0)
                if (onClick != null) {
                    isClickable = true
                    setOnClickListener { onClick() }
                    Motion.pressable(this)
                }
            })
        }
        return row
    }

    fun divider(context: Context): View = View(context).apply {
        setBackgroundColor(Theme.palette.line)
        layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
            leftMargin = dp(Space.m)
        }
    }

    private fun dp(v: Int): Int =
            (v * ResourcesHolder.density).toInt().coerceAtLeast(1)

    private fun onBrand(): Int =
            if (Theme.palette.dark) Theme.palette.text else Theme.palette.panel
}

private object ResourcesHolder {
    val density: Float get() = android.content.res.Resources.getSystem().displayMetrics.density
}
