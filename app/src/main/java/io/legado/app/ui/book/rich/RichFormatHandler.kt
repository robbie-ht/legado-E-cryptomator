package io.legado.app.ui.book.rich

import android.content.Context
import android.text.Spanned

/**
 * 富文本格式处理器
 *
 * 阅读器本身不认识任何具体格式, 所有格式差异都收敛到实现类里:
 * 想支持新格式(html / docx / rst / org ...)只要实现这个接口并注册即可,
 * 阅读器主体(目录/书签/排版/进度)完全不用改。
 */
interface RichFormatHandler {

    /** 展示名, 用于日志和设置页 */
    val name: String

    /** 能否处理该文件名(按后缀判断) */
    fun canHandle(fileName: String): Boolean

    /**
     * 把原始内容渲染成富文本, 同时给出目录
     *
     * @param raw 文件原始文本
     * @param widthPx 可用宽度, 图片等需要按宽度缩放
     */
    fun render(context: Context, raw: String, widthPx: Int): RenderedDoc
}

/**
 * 渲染结果
 *
 * @param content 渲染后的富文本
 * @param toc 目录项(可为空), offset 是 content 里的字符位置
 */
data class RenderedDoc(
    val content: Spanned,
    val toc: List<TocItem>
) {
    val hasToc: Boolean get() = toc.size >= 2
}

/**
 * 目录项
 *
 * @param level 层级(1 开始), 用于缩进
 * @param title 标题文字
 * @param offset 在渲染结果里的字符偏移, 用于滚动定位
 */
data class TocItem(
    val level: Int,
    val title: String,
    val offset: Int
) {
    /** 目录里展示用的缩进前缀 */
    fun displayTitle(): String = "  ".repeat((level - 1).coerceIn(0, 4)) + title
}

/**
 * 格式注册表
 *
 * 按注册顺序匹配, 先注册的优先。新增格式时在这里加一行即可。
 */
object RichFormatRegistry {

    private val handlers = mutableListOf<RichFormatHandler>()

    init {
        register(io.legado.app.ui.book.rich.handlers.MarkdownFormatHandler())
    }

    fun register(handler: RichFormatHandler) {
        handlers.add(handler)
    }

    fun unregister(handler: RichFormatHandler) {
        handlers.remove(handler)
    }

    /** 所有已注册的处理器(只读) */
    fun all(): List<RichFormatHandler> = handlers.toList()

    /** 找到能处理该文件的处理器, 没有返回 null */
    fun handlerFor(fileName: String): RichFormatHandler? =
        handlers.firstOrNull { it.canHandle(fileName) }

    /** 是否支持该文件 */
    fun supports(fileName: String): Boolean = handlerFor(fileName) != null
}