package com.xthlove.flymemusic.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/**
 * 小组件配置页（添加时可选跳过，长按小组件可重新配置）：
 * 逐组件选配色模式 + 是否显示附加行（歌词行/上下句）。
 * 保存后立即刷新该组件，不用等系统周期更新。
 */
class WidgetConfigActivity : Activity() {

    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var selectedMode = WidgetTheme.Mode.AUTO
    private var showExtra = true
    private val modeRows = mutableListOf<Pair<WidgetTheme.Mode, TextView>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        widgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // 先报取消：用户中途退出时系统不会把半成品组件留在桌面
        setResult(
            RESULT_CANCELED,
            Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId),
        )
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        val dark = WidgetTheme.isDark(this)
        val titleColor = if (dark) Color.WHITE else Color.rgb(0x11, 0x11, 0x14)
        val subColor = if (dark) {
            Color.argb(0xCC, 0xFF, 0xFF, 0xFF)
        } else {
            Color.rgb(0x4A, 0x4A, 0x52)
        }

        val providerClass = try {
            AppWidgetManager.getInstance(this)
                .getAppWidgetInfo(widgetId)?.provider?.className.orEmpty()
        } catch (e: Exception) {
            ""
        }
        val isPlaylist = providerClass.endsWith("PlaylistWidgetProvider")
        val isLyric = providerClass.endsWith("LyricWidgetProvider")

        selectedMode = WidgetTheme.modeFor(this, widgetId)
        showExtra = WidgetTheme.showExtraFor(this, widgetId)

        fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(28), dp(24), dp(24))
        }
        root.addView(TextView(this).apply {
            text = "小组件外观"
            textSize = 22f
            setTextColor(titleColor)
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "配色默认跟随深浅色，也可以为这个小组件固定一种。"
            textSize = 14f
            setTextColor(subColor)
            setPadding(0, dp(8), 0, dp(18))
        })

        val modes = if (isPlaylist) {
            // 歌单组件没有封面取色，不提供封面模式
            WidgetTheme.Mode.entries.filter { it != WidgetTheme.Mode.COVER }
        } else {
            WidgetTheme.Mode.entries
        }
        for (mode in modes) {
            val row = TextView(this).apply {
                textSize = 16f
                setTextColor(titleColor)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                setOnClickListener {
                    selectedMode = mode
                    refreshModeRows()
                }
            }
            modeRows.add(mode to row)
            root.addView(row)
        }
        refreshModeRows()

        if (!isPlaylist) {
            val extraRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            extraRow.addView(TextView(this).apply {
                text = if (isLyric) "显示上一句 / 下一句" else "显示歌词行"
                textSize = 16f
                setTextColor(titleColor)
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                )
            })
            extraRow.addView(Switch(this).apply {
                isChecked = showExtra
                setOnCheckedChangeListener { _, checked -> showExtra = checked }
            })
            root.addView(extraRow)
        }

        root.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(20),
            )
        })
        root.addView(Button(this).apply {
            text = "完成"
            textSize = 16f
            setOnClickListener { saveAndFinish() }
        })

        setContentView(root)
    }

    private fun refreshModeRows() {
        for ((mode, row) in modeRows) {
            row.text = (if (mode == selectedMode) "●  " else "○  ") + mode.label
        }
    }

    private fun saveAndFinish() {
        WidgetTheme.setMode(this, widgetId, selectedMode)
        WidgetTheme.setShowExtra(this, widgetId, showExtra)
        // 立即刷新全部组件（配色/附加行即时生效）
        MusicWidgetProvider.refreshAll(this)
        LyricWidgetProvider.refreshAll(this)
        PlaylistWidgetProvider.refreshAll(this)
        setResult(
            RESULT_OK,
            Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId),
        )
        finish()
    }
}
