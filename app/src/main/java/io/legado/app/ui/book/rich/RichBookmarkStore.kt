package io.legado.app.ui.book.rich

import android.content.Context
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString
import org.json.JSONArray
import org.json.JSONObject

/**
 * 富文本阅读器的书签 / 进度存储
 *
 * 按书籍分键存 JSON。富文本没有章节概念, 用"字符偏移 + 摘要"定位。
 */
object RichBookmarkStore {

    data class RichBookmark(
        val bookUrl: String,
        val offset: Int,
        val title: String,
        val snippet: String,
        val time: Long
    )

    private fun key(bookUrl: String) = "richBookmark_${bookUrl.hashCode()}"

    private fun progressKey(bookUrl: String) = "richProgress_${bookUrl.hashCode()}"

    fun list(context: Context, bookUrl: String): List<RichBookmark> {
        val raw = context.getPrefString(key(bookUrl)).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                RichBookmark(
                    bookUrl = bookUrl,
                    offset = o.optInt("offset"),
                    title = o.optString("title"),
                    snippet = o.optString("snippet"),
                    time = o.optLong("time")
                )
            }
        }.getOrDefault(emptyList())
    }

    /** 添加书签; 同一位置重复添加会被忽略 */
    fun add(context: Context, bookmark: RichBookmark): Boolean {
        val current = list(context, bookmark.bookUrl).toMutableList()
        if (current.any { kotlin.math.abs(it.offset - bookmark.offset) < 80 }) {
            return false
        }
        current.add(0, bookmark)
        save(context, bookmark.bookUrl, current)
        return true
    }

    fun remove(context: Context, bookUrl: String, offset: Int) {
        val current = list(context, bookUrl).filterNot {
            kotlin.math.abs(it.offset - offset) < 80
        }
        save(context, bookUrl, current)
    }

    private fun save(context: Context, bookUrl: String, items: List<RichBookmark>) {
        val arr = JSONArray()
        items.forEach { b ->
            arr.put(
                JSONObject()
                    .put("offset", b.offset)
                    .put("title", b.title)
                    .put("snippet", b.snippet)
                    .put("time", b.time)
            )
        }
        context.putPrefString(key(bookUrl), arr.toString())
    }

    /** 上次阅读位置 */
    fun progress(context: Context, bookUrl: String): Int =
        context.getPrefString(progressKey(bookUrl))?.toIntOrNull() ?: 0

    fun saveProgress(context: Context, bookUrl: String, offset: Int) {
        context.putPrefString(progressKey(bookUrl), offset.toString())
    }
}