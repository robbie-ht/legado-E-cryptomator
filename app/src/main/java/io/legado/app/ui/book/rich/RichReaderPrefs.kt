package io.legado.app.ui.book.rich

import android.content.Context
import android.graphics.Color
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefInt
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.putPrefInt
import io.legado.app.utils.putPrefString

/**
 * 富文本阅读器的排版设置
 *
 * 与主阅读界面(ReadConfig)分开存, 因为这里是滚动式富文本, 参数语义不同。
 */
object RichReaderPrefs {

    private const val KEY_FONT_SIZE = "richFontSize"
    private const val KEY_LINE_SPACING = "richLineSpacing"
    private const val KEY_PADDING = "richPadding"
    private const val KEY_BG = "richBgColor"
    private const val KEY_TEXT = "richTextColor"
    private const val KEY_DARK = "richDarkMode"

    const val DEFAULT_FONT_SIZE = 16
    const val DEFAULT_LINE_SPACING = 4
    const val DEFAULT_PADDING = 18

    /** 白天 / 夜间两套配色 */
    private const val BG_LIGHT = "#FAFAFA"
    private const val TEXT_LIGHT = "#1F1F1F"
    private const val BG_DARK = "#121212"
    private const val TEXT_DARK = "#C8C8C8"

    fun fontSize(context: Context): Int =
        context.getPrefInt(KEY_FONT_SIZE, DEFAULT_FONT_SIZE).coerceIn(12, 32)

    fun setFontSize(context: Context, value: Int) =
        context.putPrefInt(KEY_FONT_SIZE, value.coerceIn(12, 32))

    fun lineSpacing(context: Context): Int =
        context.getPrefInt(KEY_LINE_SPACING, DEFAULT_LINE_SPACING).coerceIn(0, 20)

    fun setLineSpacing(context: Context, value: Int) =
        context.putPrefInt(KEY_LINE_SPACING, value.coerceIn(0, 20))

    fun padding(context: Context): Int =
        context.getPrefInt(KEY_PADDING, DEFAULT_PADDING).coerceIn(8, 40)

    fun setPadding(context: Context, value: Int) =
        context.putPrefInt(KEY_PADDING, value.coerceIn(8, 40))

    fun darkMode(context: Context): Boolean =
        context.getPrefBoolean(KEY_DARK, false)

    fun setDarkMode(context: Context, value: Boolean) {
        context.putPrefBoolean(KEY_DARK, value)
        // 切换时清掉自定义颜色, 回到对应预设
        context.putPrefString(KEY_BG, null)
        context.putPrefString(KEY_TEXT, null)
    }

    fun backgroundColor(context: Context): Int {
        val custom = context.getPrefString(KEY_BG)
        if (!custom.isNullOrBlank()) {
            runCatching { return Color.parseColor(custom) }
        }
        return Color.parseColor(if (darkMode(context)) BG_DARK else BG_LIGHT)
    }

    fun setBackgroundColor(context: Context, color: Int) {
        context.putPrefString(KEY_BG, String.format("#%06X", 0xFFFFFF and color))
    }

    fun textColor(context: Context): Int {
        val custom = context.getPrefString(KEY_TEXT)
        if (!custom.isNullOrBlank()) {
            runCatching { return Color.parseColor(custom) }
        }
        return Color.parseColor(if (darkMode(context)) TEXT_DARK else TEXT_LIGHT)
    }

    fun setTextColor(context: Context, color: Int) {
        context.putPrefString(KEY_TEXT, String.format("#%06X", 0xFFFFFF and color))
    }

    /** 背景可选色板 */
    val backgroundPalette: List<Int> = listOf(
        Color.parseColor("#FAFAFA"),
        Color.parseColor("#F5F0E6"),
        Color.parseColor("#E8F0E8"),
        Color.parseColor("#2B2B2B"),
        Color.parseColor("#121212"),
        Color.parseColor("#000000")
    )

    /** 文字可选色板 */
    val textPalette: List<Int> = listOf(
        Color.parseColor("#1F1F1F"),
        Color.parseColor("#4A4A4A"),
        Color.parseColor("#8B4513"),
        Color.parseColor("#C8C8C8"),
        Color.parseColor("#9BC69B"),
        Color.parseColor("#E0C080")
    )
}