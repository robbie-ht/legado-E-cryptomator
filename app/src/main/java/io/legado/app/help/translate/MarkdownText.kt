package io.legado.app.help.translate

/**
 * Markdown → 纯文本
 *
 * 阅读界面是自绘文本，不能渲染富文本；这里把 Markdown 标记去掉、
 * 保留结构与代码内容，让 md 文件、AI 对话记录读起来像排版过的正文。
 */
object MarkdownText {

    private val fencedCode = Regex("```[ \\t]*([\\w+-]*)[ \\t]*\\n([\\s\\S]*?)```")
    private val atxHeading = Regex("^[ \\t]{0,3}#{1,6}[ \\t]+(.+?)[ \\t]*#*[ \\t]*$", RegexOption.MULTILINE)
    private val image = Regex("!\\[([^\\]]*)]\\([^)]*\\)")
    private val link = Regex("\\[([^\\]]+)]\\([^)]*\\)")
    private val boldStar = Regex("\\*\\*(.+?)\\*\\*", RegexOption.DOT_MATCHES_ALL)
    private val boldUnderscore = Regex("__(.+?)__", RegexOption.DOT_MATCHES_ALL)
    private val italicStar = Regex("(?<!\\*)\\*(?!\\*)([^*\\n]+?)\\*(?!\\*)")
    private val italicUnderscore = Regex("(?<!_)_(?!_)([^_\\n]+?)_(?!_)")
    private val strike = Regex("~~(.+?)~~", RegexOption.DOT_MATCHES_ALL)
    private val inlineCode = Regex("`([^`\\n]+)`")
    private val blockQuote = Regex("^[ \\t]{0,3}>[ \\t]?", RegexOption.MULTILINE)
    private val horizontalRule = Regex("^[ \\t]{0,3}([-*_][ \\t]{0,2}){3,}[ \\t]*$", RegexOption.MULTILINE)
    private val orderedList = Regex("^[ \\t]{0,3}\\d+[.)][ \\t]+", RegexOption.MULTILINE)
    private val bulletList = Regex("^[ \\t]{0,3}[-*+][ \\t]+", RegexOption.MULTILINE)
    private val htmlTag = Regex("</?[A-Za-z][^>]*>")
    private val tableSeparator = Regex("^[ \\t]*\\|?[ \\t]*:?-{2,}:?[ \\t]*(\\|[ \\t]*:?-{2,}:?[ \\t]*)+\\|?[ \\t]*$", RegexOption.MULTILINE)

    fun toPlainText(markdown: String): String {
        if (markdown.isBlank()) return ""
        var text = markdown.replace("\r\n", "\n")

        // 1) 围栏代码块: 去掉围栏行, 代码内容原样保留
        text = fencedCode.replace(text) { m ->
            val lang = m.groupValues[1]
            val code = m.groupValues[2]
            val header = if (lang.isNotBlank()) "[$lang]\n" else ""
            "\n$header$code\n"
        }

        // 2) 标题: 去掉 #, 前后留空行(便于 txt 目录规则识别)
        text = atxHeading.replace(text) { m ->
            "\n" + toArabicChapter(m.groupValues[1].trim()) + "\n"
        }

        // 3) 表格分隔行(|---|---|)没有阅读价值, 去掉
        text = tableSeparator.replace(text, "")

        // 4) 图片 -> alt 文本; 链接 -> 链接文字
        text = image.replace(text) { it.groupValues[1] }
        text = link.replace(text) { it.groupValues[1] }

        // 5) 行内样式
        text = boldStar.replace(text) { it.groupValues[1] }
        text = boldUnderscore.replace(text) { it.groupValues[1] }
        text = strike.replace(text) { it.groupValues[1] }
        text = inlineCode.replace(text) { it.groupValues[1] }
        // 斜体放在最后, 避免把 ** 拆坏
        text = italicStar.replace(text) { it.groupValues[1] }
        text = italicUnderscore.replace(text) { it.groupValues[1] }

        // 6) 块级标记
        text = blockQuote.replace(text, "")
        text = horizontalRule.replace(text, "")
        // 无序列表统一成「· 」, 有序列表保留原编号(1. 2. 更清楚)
        text = bulletList.replace(text, "· ")

        // 7) 残留的简单 HTML 标签
        text = htmlTag.replace(text, "")

        // 8) 清理多余空行
        return text
            .replace(Regex("[ \\t]+\\n"), "\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    private val chineseChapter = Regex("第([零一二三四五六七八九十百千]+)([章节回卷])")

    /** 「第一章」-> 「第1章」, 让 txt 目录规则能识别 */
    private fun toArabicChapter(title: String): String {
        return chineseChapter.replace(title) { m ->
            val n = chineseToInt(m.groupValues[1])
            if (n > 0) "第${n}${m.groupValues[2]}" else m.value
        }
    }

    private fun chineseToInt(s: String): Int {
        val digits = mapOf(
            '零' to 0, '一' to 1, '二' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
        )
        var result = 0
        var section = 0
        for (c in s) {
            when (c) {
                '十' -> {
                    section = if (section == 0) 1 else section
                    result += section * 10
                    section = 0
                }

                '百' -> {
                    section = if (section == 0) 1 else section
                    result += section * 100
                    section = 0
                }

                '千' -> {
                    section = if (section == 0) 1 else section
                    result += section * 1000
                    section = 0
                }

                else -> digits[c]?.let { section = it }
            }
        }
        return result + section
    }

    /**
     * 判断文本是否像 Markdown(用于决定要不要处理)
     */
    fun looksLikeMarkdown(text: String): Boolean {
        if (text.length < 20) return false
        var hits = 0
        if (fencedCode.containsMatchIn(text)) hits += 3
        if (atxHeading.containsMatchIn(text)) hits += 2
        if (boldStar.containsMatchIn(text)) hits += 1
        if (link.containsMatchIn(text)) hits += 1
        if (bulletList.containsMatchIn(text)) hits += 1
        return hits >= 3
    }
}