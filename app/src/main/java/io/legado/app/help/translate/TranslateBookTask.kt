package io.legado.app.help.translate

import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.help.book.BookHelp
import io.legado.app.model.localBook.LocalBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext

/**
 * 一键整本翻译: 逐章翻译后生成一本本地 txt 译文书
 *
 * 只翻译已经有正文内容的章节(缓存过/本地书), 没内容的章节跳过并在结果里提示。
 */
object TranslateBookTask {

    private const val MAX_CHAPTERS = 2000
    private const val CHUNK_SIZE = 1200

    data class Progress(
        val current: Int,
        val total: Int,
        val chapterTitle: String,
        val finished: Boolean = false,
        val message: String? = null
    )

    data class Result(
        val book: Book?,
        val translatedChapters: Int,
        val skippedChapters: Int
    )

    /**
     * @param onProgress 进度回调(主线程之外的线程调用, UI 需切主线程)
     */
    suspend fun translateWholeBook(
        book: Book,
        targetLang: String,
        translateChapter: suspend (String) -> String,
        onProgress: (Progress) -> Unit
    ): Result = withContext(IO) {
        val chapters = appDb.bookChapterDao.getChapterList(book.bookUrl)
            .take(MAX_CHAPTERS)
        if (chapters.isEmpty()) {
            return@withContext Result(null, 0, 0)
        }
        val langLabel = TranslateHelper.labelOf(targetLang)
        val sb = StringBuilder()
        sb.append(book.name).append("（").append(langLabel).append("）\n\n")
        var translated = 0
        var skipped = 0
        chapters.forEachIndexed { index, chapter ->
            try {
                onProgress(
                    Progress(index + 1, chapters.size, chapter.title)
                )
                val content = BookHelp.getContent(book, chapter)
                if (content.isNullOrBlank()) {
                    skipped++
                    return@forEachIndexed
                }
                val plain = stripHtml(content)
                if (plain.isBlank()) {
                    skipped++
                    return@forEachIndexed
                }
                val translatedText = translateChunks(plain, translateChapter)
                // 重新组织成 txt 章节: "第N章 标题"
                sb.append("第").append(index + 1).append("章 ").append(chapter.title).append("\n\n")
                sb.append(translatedText).append("\n\n")
                translated++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                skipped++
                AppLog.put("翻译章节失败 ${chapter.title}", e)
            }
        }
        if (translated == 0) {
            return@withContext Result(null, 0, skipped)
        }
        val fileName = "${book.name}-$langLabel.txt"
        val uniqueKey = "translate:${book.bookUrl}:$targetLang"
        val newBook = LocalBook.importVaultFile(
            sb.toString().byteInputStream(),
            fileName,
            uniqueKey
        )
        onProgress(
            Progress(chapters.size, chapters.size, "", finished = true)
        )
        Result(newBook, translated, skipped)
    }

    /**
     * 长章节按段落切块, 控制单次请求长度
     */
    private suspend fun translateChunks(
        text: String,
        translate: suspend (String) -> String
    ): String {
        if (text.length <= CHUNK_SIZE) {
            return translate(text)
        }
        val sb = StringBuilder()
        var buffer = StringBuilder()
        for (paragraph in text.split("\n")) {
            if (buffer.length + paragraph.length > CHUNK_SIZE && buffer.isNotEmpty()) {
                sb.append(translate(buffer.toString())).append("\n")
                buffer = StringBuilder()
            }
            buffer.append(paragraph).append("\n")
        }
        if (buffer.isNotBlank()) {
            sb.append(translate(buffer.toString()))
        }
        return sb.toString().trim()
    }

    private fun stripHtml(content: String): String {
        if (!content.contains('<')) return content
        return content
            .replace(Regex("(?is)<script.*?</script>"), "")
            .replace(Regex("(?is)<style.*?</style>"), "")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</(p|div|h\\d|li|tr)>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }
}