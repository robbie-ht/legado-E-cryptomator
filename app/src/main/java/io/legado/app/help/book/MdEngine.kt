package io.legado.app.help.book

import android.content.Context
import io.legado.app.constant.PreferKey
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString

/**
 * 富文本阅读引擎的两种模式。
 *
 * 选择**按书记忆**：同一本书下次打开沿用上次的选择，不影响其它书。
 * 早先只存了一个全局偏好，导致在某本书里点过「文本阅读」后，
 * 所有 md 书都进文本引擎，看起来像"渲染视图没有目录/书签/排版了"。
 */
object MdEngine {

    /** 富文本渲染视图：目录、书签、排版设置 */
    const val RENDER = "render"

    /** 普通文本阅读：分章、朗读、划词翻译、导出正文 */
    const val TEXT = "text"

    /** 读取某本书上次用的引擎；没有记录时用全局默认（兼容旧数据），默认渲染 */
    fun of(context: Context, bookUrl: String): String {
        if (bookUrl.isNotBlank()) {
            context.getPrefString(keyOf(bookUrl))
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        return context.getPrefString(PreferKey.mdEngine)
            ?.takeIf { it.isNotBlank() && it != TEXT }
            ?: RENDER
    }

    /** 记住某本书的引擎选择 */
    fun put(context: Context, bookUrl: String, engine: String) {
        if (bookUrl.isNotBlank()) {
            context.putPrefString(keyOf(bookUrl), engine)
        }
        // 同步更新全局默认，新书首次打开时沿用最近一次的选择
        context.putPrefString(PreferKey.mdEngine, engine)
    }

    private fun keyOf(bookUrl: String): String =
        "mdEngine@" + bookUrl.hashCode().toUInt().toString(16)
}