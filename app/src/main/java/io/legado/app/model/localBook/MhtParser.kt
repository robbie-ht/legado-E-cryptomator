package io.legado.app.model.localBook

import io.legado.app.utils.LogUtils
import org.apache.james.mime4j.dom.Entity
import org.apache.james.mime4j.dom.Multipart
import org.apache.james.mime4j.dom.TextBody
import org.apache.james.mime4j.message.DefaultMessageBuilder
import org.apache.james.mime4j.stream.MimeConfig
import org.jsoup.Jsoup
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * MHT / MHTML 单文件网页解析
 *
 * MIME 结构交给成熟的 apache-mime4j 处理(兼容 quoted-printable / base64 /
 * 畸形 boundary / GBK 等 charset), 这里只负责:
 * 1. 找出 text/html 分段
 * 2. 用 Jsoup 把 HTML 转成纯文本
 * 3. mime4j 解析失败时按纯文本兜底
 */
object MhtParser {

    private const val TAG = "MhtParser"

    fun isMht(fileName: String): Boolean =
        fileName.endsWith(".mht", true) || fileName.endsWith(".mhtml", true)

    /**
     * 聊天记录/长网页通常没有「第X章」标题, 转成 txt 后只会切出 1 章, 阅读体验很差.
     * 这里在没有任何章节标记且内容较长时, 按段落自动分节, 插入「第N部分」。
     */
    fun autoSectionIfNeeded(text: String): String {
        if (text.length < AUTO_SECTION_MIN_LEN) return text
        // 已经有章节标记就不动
        val chapterMarks = Regex("第[0-9零一二三四五六七八九十百千]+[章节回卷]").findAll(text).count()
        if (chapterMarks >= 2) return text
        val paragraphs = text.split(Regex("\n{2,}")).map { it.trim() }.filter { it.isNotEmpty() }
        if (paragraphs.size < 6) return text
        val sb = StringBuilder()
        var buffer = StringBuilder()
        var section = 1
        fun flush() {
            if (buffer.isEmpty()) return
            // 标题带上一小段首行, 更符合 txt 目录规则(「第N章 标题」)
            val firstLine = buffer.lineSequence().firstOrNull { it.isNotBlank() }
                ?.trim()?.take(16).orEmpty()
            sb.append("\n第").append(section).append("章 ").append(firstLine).append("\n\n")
            sb.append(buffer.toString().trim()).append("\n\n")
            section++
            buffer = StringBuilder()
        }
        for (p in paragraphs) {
            buffer.append(p).append("\n\n")
            if (buffer.length >= AUTO_SECTION_SIZE) flush()
        }
        flush()
        LogUtils.d(TAG, "autoSection: ${paragraphs.size} paragraphs -> ${section - 1} sections")
        return sb.toString().trim()
    }

    fun toPlainText(input: InputStream): String {
        val startAt = System.currentTimeMillis()
        val bytes = input.use { it.readBytes() }
        if (bytes.isEmpty()) return ""
        var source = "mime4j"
        var text = parseWithMime4j(bytes)
        if (text == null) {
            source = "fallback"
            text = fallback(bytes)
        }
        LogUtils.d(
            TAG,
            "source=$source, size=${bytes.size / 1024}KB, " +
                    "cost=${System.currentTimeMillis() - startAt}ms, chars=${text.length}"
        )
        // 正文内容不进日志, 只记长度
        LogUtils.d(TAG, "parsed ${text.length} chars")
        return text
    }

    // ---------------------------------------------------------------- mime4j

    private fun parseWithMime4j(bytes: ByteArray): String? {
        val t0 = System.currentTimeMillis()
        val message = runCatching {
            val builder = DefaultMessageBuilder()
            // PERMISSIVE 的 maxLineLen 仍有限(100KB 量级), Grok/Edge 的页面里
            // 常有几百 KB 的超长内联行(SVG/JSON), 超过就被截断 -> 后面的正文全丢.
            // 这里直接放到最大.
            val config = MimeConfig.Builder()
                .setMaxLineLen(Int.MAX_VALUE)
                .setMaxHeaderLen(1_000_000)
                .setMaxHeaderCount(20_000)
                .setMaxContentLen(Long.MAX_VALUE)
                .setHeadlessParsing(null)
                .build()
            builder.setMimeEntityConfig(config)
            builder.parseMessage(ByteArrayInputStream(bytes))
        }.getOrElse {
            LogUtils.d(TAG, "mime4j parse failed: ${it.message}")
            return null
        }
        val mimeCost = System.currentTimeMillis() - t0
        val htmlParts = arrayListOf<String>()
        collectHtmlParts(message, htmlParts)
        LogUtils.d(TAG, "htmlParts sizes=${htmlParts.map { it.length }}")
        if (htmlParts.isEmpty()) {
            return findPlainText(message)?.takeIf { it.isNotBlank() }
        }
        val baseUrl = message.subject?.takeIf { it.startsWith("http", true) }
        val t1 = System.currentTimeMillis()
        // 多个 html 分段(frameset/iframe)合并, 避免只取到一小块
        val text = htmlParts
            .take(MAX_HTML_PARTS)
            .mapNotNull { htmlToText(it, baseUrl)?.takeIf { t -> t.isNotBlank() } }
            .distinct()
            .joinToString("\n\n")
            .trim()
        LogUtils.d(
            TAG,
            "mime4j=${mimeCost}ms, html2text=${System.currentTimeMillis() - t1}ms, " +
                    "parts=${htmlParts.size}, html=${htmlParts.sumOf { it.length }} chars"
        )
        return text.takeIf { it.isNotBlank() && !looksLikeMime(it) }
    }

    /** 最多合并几个 html 分段, 防止 frameset 站点拼出超长文本 */
    private const val MAX_HTML_PARTS = 20

    /**
     * 递归收集所有 text/html 分段.
     * 先看类型再取 body: 访问 body 会触发该分段解码, 网页快照常有上百个
     * CSS/图片分段, 逐个解码会非常慢.
     */
    private fun collectHtmlParts(entity: Entity, out: MutableList<String>) {
        if (out.size >= MAX_HTML_PARTS) return
        val mimeType = entity.mimeType.orEmpty()
        if (mimeType.startsWith("multipart/", true)) {
            val body = entity.body as? Multipart ?: return
            body.bodyParts.forEach { part -> collectHtmlParts(part, out) }
            return
        }
        if (!mimeType.contains("text/html", true)) return
        readBodyText(entity.body)?.takeIf { it.isNotBlank() }?.let { out.add(it) }
    }

    /**
     * 读文本分段.
     * 不能直接用 TextBody.reader: mht 的 part 头常常没写 charset, mime4j 会按
     * US-ASCII 解码, 非 ASCII 字节直接变成替换字符, 信息就丢了.
     * 这里取 transfer-encoding 解码后的原始字节, 再自己按 charset 解码:
     * 优先 part 头里的 charset, 其次 HTML meta 里声明的, 最后 UTF-8.
     */
    /**
     * 读取分段正文.
     * 不能只认 TextBody: Grok/Edge 保存的 mht 常用
     * Content-Transfer-Encoding: binary, mime4j 会给出 BinaryBody,
     * 之前直接跳过, 导致正文丢失(只剩个别分段).
     */
    private fun readBodyText(body: org.apache.james.mime4j.dom.Body?): String? {
        val single = body as? org.apache.james.mime4j.dom.SingleBody ?: return null
        val bytes = runCatching {
            val out = java.io.ByteArrayOutputStream()
            single.writeTo(out)
            out.toByteArray()
        }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        val headerCharset = (body as? TextBody)?.mimeCharset
        val charsetName = if (!headerCharset.isNullOrBlank()
            && !headerCharset.equals("us-ascii", true)
            && !headerCharset.equals("iso-8859-1", true)
        ) {
            headerCharset
        } else {
            val head = String(bytes, Charsets.ISO_8859_1).take(4096)
            Regex("(?i)charset\\s*=\\s*[\"']?([\\w-]+)").find(head)?.groupValues?.get(1)
        }
        // 1) 头和 meta 明确声明了 charset, 直接按它解
        if (!charsetName.isNullOrBlank()) {
            runCatching { String(bytes, java.nio.charset.Charset.forName(charsetName)) }
                .getOrNull()?.let { return it }
        }
        // 2) 能按 UTF-8 严格解码就当 UTF-8(最保险, 不会误判)
        runCatching {
            java.nio.charset.Charset.forName("UTF-8").newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes))
                .toString()
        }.getOrNull()?.let { return it }
        // 3) ICU 检测. 注意: 能走到这里说明「严格 UTF-8 解码已经失败」,
        //    所以检测器再报 UTF-8/US-ASCII 一定是误判(短文本很常见), 按 GBK 处理
        var detected = runCatching {
            io.legado.app.utils.EncodingDetect.getEncode(bytes)
        }.getOrNull()
        if (detected.isNullOrBlank()
            || detected.equals("UTF-8", true)
            || detected.equals("US-ASCII", true)
        ) {
            detected = "GBK"
        }
        return runCatching {
            String(bytes, java.nio.charset.Charset.forName(detected))
        }.getOrElse { String(bytes, Charsets.ISO_8859_1) }
    }

    private fun findPlainText(entity: Entity): String? {
        val mimeType = entity.mimeType.orEmpty()
        if (mimeType.startsWith("multipart/", true)) {
            val body = entity.body as? Multipart ?: return null
            body.bodyParts.forEach { part ->
                findPlainText(part)?.let { return it }
            }
            return null
        }
        if (!mimeType.contains("text/plain", true)) return null
        return readBodyText(entity.body)
    }

    // ---------------------------------------------------------------- 兜底

    /**
     * 快速路径: 定位 text/html 分段 -> 按 Transfer-Encoding 解码 -> 转文本
     */
    private fun fastExtract(bytes: ByteArray): String? {
        val raw = String(bytes, Charsets.ISO_8859_1)
        extractRawHtml(raw)?.let { return it }
        return extractHtmlByLooseMime(raw)
    }

    private fun fallback(bytes: ByteArray): String {
        val raw = String(bytes, Charsets.ISO_8859_1)
        // 1) 明文 HTML 直接截取
        extractRawHtml(raw)?.let { return it }
        // 2) 宽松 MIME: 不看 boundary, 直接按行找 text/html 分段并解码
        extractHtmlByLooseMime(raw)?.let { return it }
        // 3) 整个文件当作 quoted-printable 解一次, 再找 HTML
        decodeQuotedPrintable(raw.toByteArray(Charsets.ISO_8859_1)).let { decoded ->
            extractRawHtml(String(decoded, Charsets.ISO_8859_1))?.let { return it }
        }
        // 4) 最后兜底: 清洗成纯文本
        return htmlToText(cleanFallback(String(bytes, Charsets.UTF_8)))
    }

    /**
     * 宽松 MIME 扫描: 逐行找 Content-Type: text/html 的分段头, 取其后的空行到
     * 下一个 boundary / 文件结尾之间的内容, 按 Content-Transfer-Encoding 解码.
     * 不依赖 boundary 参数解析, 兼容 header 折行、畸形分隔符等真实文件.
     */
    private fun extractHtmlByLooseMime(raw: String): String? {
        val boundary = parseBoundaryFromHead(raw)
        val lines = raw.split("\n")
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.startsWith("Content-Type:", true) && line.contains("text/html", true)) {
                // 收集这一段头(含折行续行)
                var cte: String? = null
                var charset: String? = Regex("charset\\s*=\\s*[\"']?([\\w-]+)", RegexOption.IGNORE_CASE)
                    .find(line)?.groupValues?.get(1)
                var j = i + 1
                var headerEnd = -1
                while (j < lines.size) {
                    val l = lines[j]
                    val t = l.trim()
                    if (t.isEmpty()) {
                        headerEnd = j
                        break
                    }
                    // 折行续行(以空白开头)
                    if (l.isNotEmpty() && (l[0] == ' ' || l[0] == '\t')) {
                        if (charset == null) {
                            charset = Regex("charset\\s*=\\s*[\"']?([\\w-]+)", RegexOption.IGNORE_CASE)
                                .find(t)?.groupValues?.get(1)
                        }
                        j++
                        continue
                    }
                    if (t.startsWith("--")) break
                    if (t.startsWith("Content-Transfer-Encoding:", true)) {
                        cte = t.substringAfter(':').trim()
                    } else if (charset == null && t.startsWith("Content-Type:", true)) {
                        charset = Regex("charset\\s*=\\s*[\"']?([\\w-]+)", RegexOption.IGNORE_CASE)
                            .find(t)?.groupValues?.get(1)
                    }
                    j++
                }
                if (headerEnd < 0) return null
                // 取正文直到下一个分隔行
                val bodySb = StringBuilder()
                var k = headerEnd + 1
                while (k < lines.size) {
                    val l = lines[k]
                    val t = l.trimStart()
                    if (t.startsWith("--")) {
                        // 分隔行: "--" + boundary, 或者没有 boundary 时的长分隔串
                        if (boundary != null && t.startsWith("--$boundary")) break
                        if (boundary == null && t.length > 8) break
                    }
                    bodySb.append(l).append('\n')
                    k++
                }
                val bodyBytes = bodySb.toString().toByteArray(Charsets.ISO_8859_1)
                val decoded = when {
                    cte.isNullOrBlank() -> bodyBytes
                    cte.contains("base64", true) -> runCatching {
                        java.util.Base64.getDecoder().decode(
                            String(bodyBytes, Charsets.ISO_8859_1).replace(Regex("[^A-Za-z0-9+/=]"), "")
                        )
                    }.getOrDefault(bodyBytes)

                    cte.contains("quoted-printable", true) -> decodeQuotedPrintable(bodyBytes)
                    else -> bodyBytes
                }
                val text = decodeWithCharsetName(decoded, charset)
                val out = htmlToText(text)
                if (out.isNotBlank() && !looksLikeMime(out) && !looksLikeQpGarbage(out)) {
                    return out
                }
            }
            i++
        }
        return null
    }

    /**
     * 从文件开头解析 multipart boundary(可能折行)
     */
    private fun parseBoundaryFromHead(raw: String): String? {
        val head = raw.take(4096)
        val match = Regex(
            "boundary\\s*=\\s*(?:\"([^\"]+)\"|([^;\\s\r\\n]+))",
            RegexOption.IGNORE_CASE
        ).find(head) ?: return null
        return (match.groupValues[1].ifEmpty { match.groupValues[2] }).trim().ifEmpty { null }
    }

    private fun decodeWithCharsetName(bytes: ByteArray, charsetName: String?): String {
        val name = charsetName?.takeIf { it.isNotBlank() } ?: "utf-8"
        return runCatching {
            String(bytes, java.nio.charset.Charset.forName(name))
        }.getOrElse { String(bytes, Charsets.UTF_8) }
    }

    /**
     * 结果里大量 =XX 转义, 说明 quoted-printable 没解码
     */
    private fun looksLikeQpGarbage(text: String): Boolean {
        val hits = Regex("=[0-9A-Fa-f]{2}").findAll(text).count()
        return hits > 10 && hits * 4 > text.length / 6
    }

    private fun decodeQuotedPrintable(bytes: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(bytes.size)
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            if (b == '='.code) {
                if (i + 2 < bytes.size && bytes[i + 1].toInt() == '\r'.code && bytes[i + 2].toInt() == '\n'.code) {
                    i += 3
                    continue
                }
                if (i + 1 < bytes.size && bytes[i + 1].toInt() == '\n'.code) {
                    i += 2
                    continue
                }
                if (i + 2 < bytes.size) {
                    val hex = String(bytes, i + 1, 2, Charsets.US_ASCII)
                    val value = hex.toIntOrNull(16)
                    if (value != null) {
                        out.write(value)
                        i += 3
                        continue
                    }
                }
            }
            out.write(b)
            i++
        }
        return out.toByteArray()
    }

    private fun extractRawHtml(raw: String): String? {
        val lower = raw.lowercase()
        val start = when {
            lower.contains("<html") -> lower.indexOf("<html")
            lower.contains("<!doctype html") -> lower.indexOf("<!doctype html")
            else -> return null
        }
        val end = lower.lastIndexOf("</html>")
        if (end <= start) return null
        val fragment = raw.substring(start, end + 7)
        val charset = Regex("charset\\s*=\\s*\"?([\\w-]+)", RegexOption.IGNORE_CASE)
            .find(fragment)?.groupValues?.get(1) ?: "utf-8"
        val html = runCatching {
            String(
                fragment.toByteArray(Charsets.ISO_8859_1),
                java.nio.charset.Charset.forName(charset)
            )
        }.getOrDefault(fragment)
        return htmlToText(html).takeIf { it.isNotBlank() && !looksLikeMime(it) }
    }

    private fun looksLikeMime(text: String): Boolean {
        if (text.contains("Content-Transfer-Encoding:", true)) return true
        if (text.contains("Content-Type: multipart", true)) return true
        if (text.contains("MIME-Version:", true)) return true
        return Regex("------=_?NextPart").containsMatchIn(text)
    }

    private fun cleanFallback(text: String): String {
        val out = StringBuilder()
        text.lineSequence().forEach { line ->
            val t = line.trim()
            when {
                t.isEmpty() -> out.append('\n')

                t.startsWith("Content-Type:", true) ||
                        t.startsWith("Content-Transfer-Encoding:", true) ||
                        t.startsWith("Content-Location:", true) ||
                        t.startsWith("Content-Disposition:", true) ||
                        t.startsWith("MIME-Version:", true) ||
                        t.startsWith("boundary=", true) -> Unit

                t.startsWith("------=_") || t.startsWith("----=_") -> Unit

                Regex("^(https?://|file:///|www\\.)\\S+$", RegexOption.IGNORE_CASE).matches(t) -> Unit

                t.length > 60 && t.matches(Regex("[A-Za-z0-9+/=]+")) -> Unit

                else -> out.append(t).append('\n')
            }
        }
        return out.toString()
    }

    /** 超过这个长度改用轻量提取, 避免构建 DOM */
    private const val FAST_TEXT_THRESHOLD = 100_000

    /** readability 结果短于这个长度, 认为没抽到正文 */
    private const val MIN_ARTICLE_LEN = 80

    private const val DEFAULT_BASE_URL = "http://localhost/"

    /** 低于这个长度不自动分节 */
    private const val AUTO_SECTION_MIN_LEN = 2000

    /** 每节大约多少字 */
    private const val AUTO_SECTION_SIZE = 2200

    /**
     * 轻量 HTML 取文本: 只做标签剥离 + 实体解码, 不建 DOM.
     * 网页快照 300KB 量级可省掉大半解析时间.
     */
    private fun htmlToTextFast(html: String): String? {
        return runCatching {
            var t = html
            t = Regex("(?is)<script[^>]*>.*?</script>").replace(t, " ")
            t = Regex("(?is)<style[^>]*>.*?</style>").replace(t, " ")
            t = Regex("(?is)<noscript[^>]*>.*?</noscript>").replace(t, " ")
            t = Regex("(?is)<head[^>]*>.*?</head>").replace(t, " ")
            t = Regex("(?is)<svg[^>]*>.*?</svg>").replace(t, " ")
            t = Regex("(?is)<(script|style|noscript|iframe)\b[^>]*/>").replace(t, " ")
            t = Regex("(?s)<!--.*?-->").replace(t, " ")
            // 块级标签换成换行, 保证标题独立成行
            t = Regex("(?i)<br\\s*/?>").replace(t, "\n")
            t = Regex("(?i)</?(p|div|h[1-6]|li|tr|ul|ol|dl|dt|dd|section|article|blockquote|pre|table|thead|tbody|header|footer|nav)\\b[^>]*>")
                .replace(t, "\n")
            // 其余标签直接去掉
            t = Regex("<[^>]*>").replace(t, "")
            // 实体解码交给 jsoup(不建 DOM, 很快)
            t = org.jsoup.parser.Parser.unescapeEntities(t, false)
            t.replace('\u00a0', ' ')
                .replace(Regex("[ \\t]+\\n"), "\n")
                .replace(Regex("\\n{3,}"), "\n\n")
                .trim()
        }.getOrNull()
    }

    // ---------------------------------------------------------------- HTML 转文本

    /**
     * HTML 转纯文本.
     * 先用 Readability 抽正文(去掉导航/侧栏/广告/"本文地址"这类噪音),
     * 抽不出来再退回整页转文本.
     */
    private fun htmlToText(html: String, baseUrl: String? = null): String {
        if (html.isBlank()) return ""
        val article = extractArticle(html, baseUrl)
        if (article != null && article.length >= MIN_ARTICLE_LEN) {
            // Readability 对聊天/列表类页面常只抓到一小块:
            // 抽出来的内容不到整页的一半时, 认为漏了正文, 用整页结果
            val full = pageToText(html)
            if (article.length * 2 >= full.length || full.length <= MIN_ARTICLE_LEN) {
                return article
            }
            LogUtils.d(
                TAG,
                "readability too short (${article.length}/${full.length}), use full page"
            )
            return full
        }
        return pageToText(html)
    }

    /** Readability 抽正文, 失败返回 null */
    private fun extractArticle(html: String, baseUrl: String?): String? {
        return runCatching {
            val url = baseUrl?.takeIf { it.startsWith("http", true) } ?: DEFAULT_BASE_URL
            val doc = Jsoup.parse(html, url)
            val article = net.dankito.readability4j.Readability4J(url, doc).parse()
            val content = article?.content
            if (content.isNullOrBlank()) return null
            val text = pageToText(content)
            LogUtils.d(TAG, "readability: html=${html.length} -> article=${text.length} chars")
            text.takeIf { it.isNotBlank() }
        }.getOrElse {
            LogUtils.d(TAG, "readability failed: ${it.message}")
            null
        }
    }

    private fun pageToText(html: String): String {
        if (html.isBlank()) return ""
        // 大文档(网页快照常见 300KB+)构建 DOM 很慢, 直接按标签切更快
        if (html.length > FAST_TEXT_THRESHOLD) {
            htmlToTextFast(html)?.let { if (it.isNotBlank()) return it }
        }
        return runCatching {
            val doc = Jsoup.parse(html)
            doc.select("script,style,noscript,iframe,head,svg,canvas,form,button,input,select,textarea")
                .remove()
            doc.outputSettings().prettyPrint(false)
            // 块级元素前后都补换行, 保证标题单独成行, TXT 目录规则才能识别章节
            doc.select("br").after("\n")
            doc.select("p,div,h1,h2,h3,h4,h5,h6,li,tr,section,article,blockquote,pre")
                .prepend("\n")
                .append("\n")
            doc.body().wholeText()
                .replace('\u00a0', ' ')
                .replace(Regex("[ \\t]+\\n"), "\n")
                .replace(Regex("\\n{3,}"), "\n\n")
                .trim()
        }.getOrElse {
            html.replace(Regex("(?is)<script.*?</script>"), "")
                .replace(Regex("(?is)<style.*?</style>"), "")
                .replace(Regex("(?i)<br\\s*/?>"), "\n")
                .replace(Regex("(?i)</(p|div|h\\d|li|tr)>"), "\n")
                .replace(Regex("<[^>]+>"), "")
                .replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&")
                .trim()
        }
    }
}