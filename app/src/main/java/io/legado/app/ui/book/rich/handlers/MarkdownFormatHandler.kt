package io.legado.app.ui.book.rich.handlers

import android.content.Context
import android.text.Spanned
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import io.legado.app.ui.book.rich.RichFormatHandler
import io.legado.app.ui.book.rich.RenderedDoc
import io.legado.app.ui.book.rich.TocItem
import io.noties.markwon.Markwon
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.html.HtmlPlugin
import io.noties.markwon.image.glide.GlideImagesPlugin

/**
 * Markdown 处理器
 *
 * 渲染交给 Markwon; 目录直接从源文本里解析标题行,
 * 再在渲染结果中定位标题位置(按出现顺序递进搜索, 避免重复标题全部定位到第一处)。
 */
class MarkdownFormatHandler : RichFormatHandler {

    override val name: String = "Markdown"

    override fun canHandle(fileName: String): Boolean =
        fileName.endsWith(".md", true) || fileName.endsWith(".markdown", true)

    override fun render(context: Context, raw: String, widthPx: Int): RenderedDoc {
        val spanned = buildMarkwon(context, widthPx).toMarkdown(raw)
        return RenderedDoc(spanned, parseToc(raw, spanned))
    }

    private fun buildMarkwon(context: Context, widthPx: Int): Markwon {
        return Markwon.builder(context)
            .usePlugin(
                GlideImagesPlugin.create(
                    Glide.with(context)
                        .applyDefaultRequestOptions(
                            RequestOptions().override(widthPx).encodeQuality(86)
                        )
                )
            )
            .usePlugin(HtmlPlugin.create())
            .usePlugin(TablePlugin.create(context))
            .build()
    }

    /**
     * 解析 ATX 标题(# 开头)与 Setext 标题(下划线), 并在渲染结果中定位
     */
    private fun parseToc(raw: String, spanned: Spanned): List<TocItem> {
        val text = spanned.toString()
        val result = mutableListOf<TocItem>()
        var searchFrom = 0
        val lines = raw.split("\n")
        var inFence = false

        for (i in lines.indices) {
            val line = lines[i]
            val trimmed = line.trim()
            // 代码块里的 # 不是标题
            if (trimmed.startsWith("```")) {
                inFence = !inFence
                continue
            }
            if (inFence) continue

            var level = 0
            var title: String? = null
            val atx = Regex("^(#{1,6})\\s+(.+?)\\s*#*\\s*$").find(trimmed)
            if (atx != null) {
                level = atx.groupValues[1].length
                title = atx.groupValues[2].trim()
            } else if (i + 1 < lines.size) {
                // Setext: 标题下一行是 === 或 ---
                val next = lines[i + 1].trim()
                if (trimmed.isNotEmpty() && Regex("^=+$").matches(next)) {
                    level = 1
                    title = trimmed
                } else if (trimmed.isNotEmpty() && Regex("^-{2,}$").matches(next)) {
                    level = 2
                    title = trimmed
                }
            }
            if (title.isNullOrBlank()) continue
            if (title.length > 80) continue

            val offset = text.indexOf(title, searchFrom)
            if (offset < 0) continue
            searchFrom = offset + title.length
            result.add(TocItem(level, title, offset))
        }
        return result
    }
}