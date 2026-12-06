package io.legado.app.help.book

/**
 * 富文本阅读引擎的两种模式，存在 [io.legado.app.constant.PreferKey.mdEngine] 里，
 * 下次打开同一本书时沿用上次的选择。
 */
object MdEngine {

    /** 富文本渲染视图：目录、书签、排版设置 */
    const val RENDER = "render"

    /** 普通文本阅读：分章、朗读、划词翻译、导出正文 */
    const val TEXT = "text"
}