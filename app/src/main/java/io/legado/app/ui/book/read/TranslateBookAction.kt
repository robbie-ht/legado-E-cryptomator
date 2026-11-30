package io.legado.app.ui.book.read

import android.app.ProgressDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.data.appDb
import io.legado.app.help.book.isLocal
import io.legado.app.help.translate.TranslateBookTask
import io.legado.app.help.translate.TranslateHelper
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.dialogs.selector
import io.legado.app.model.ReadBook
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 一键整本翻译
 */
object TranslateBookAction {

    private var job: Job? = null

    fun start(activity: AppCompatActivity) {
        val book = ReadBook.book ?: return
        val ctx = activity
        val labels = TranslateHelper.languages.map { it.label }
        val currentTarget = ctx.getPrefString("translateTargetLang", "zh-CN")
        var index = TranslateHelper.languages.indexOfFirst { it.code == currentTarget }
        if (index < 0) index = 0
        // 直接弹目标语言选择, 选完开始翻译
        ctx.selector(ctx.getString(R.string.translate_book_pick_lang), labels) { _, picked ->
            val lang = TranslateHelper.languages.getOrNull(picked)?.code ?: return@selector
            ctx.putPrefString("translateTargetLang", lang)
            run(activity, lang)
        }
    }

    private fun run(activity: AppCompatActivity, targetLang: String) {
        val book = ReadBook.book ?: return
        if (job?.isActive == true) {
            activity.toastOnUi(R.string.translate_busy)
            return
        }
        val hasChapter = appDb.bookChapterDao.getChapterList(book.bookUrl).isNotEmpty()
        if (!hasChapter) {
            activity.toastOnUi(R.string.translate_no_chapter)
            return
        }
        // 整本翻译请求量大, 免费接口配额不够用, 先提醒配置 AI
        if (!io.legado.app.help.translate.AiTranslate.isConfigured) {
            activity.alert(
                activity.getString(R.string.translate_book),
                activity.getString(R.string.translate_need_ai)
            ) {
                positiveButton(activity.getString(R.string.translate_go_config)) {
                    val intent = android.content.Intent(
                        activity,
                        io.legado.app.ui.config.ConfigActivity::class.java
                    )
                    intent.putExtra("tag", io.legado.app.ui.config.ConfigTag.OTHER_CONFIG)
                    activity.startActivity(intent)
                }
                negativeButton(activity.getString(R.string.translate_continue)) {
                    startTranslate(activity, book, targetLang)
                }
            }
            return
        }
        startTranslate(activity, book, targetLang)
    }

    private fun startTranslate(
        activity: AppCompatActivity,
        book: io.legado.app.data.entities.Book,
        targetLang: String
    ) {
        val dialog = ProgressDialog(activity).apply {
            setTitle(R.string.translate_book)
            setMessage(activity.getString(R.string.translate_doing))
            setCancelable(true)
            setButton(ProgressDialog.BUTTON_NEGATIVE, activity.getString(R.string.cancel)) { _, _ ->
                job?.cancel()
            }
            setOnCancelListener { job?.cancel() }
        }
        dialog.show()
        job = activity.lifecycleScope.launch {
            try {
                // 预检: 先翻一句, 接口不通就别让用户等几分钟
                val probe = withContext(IO) {
                    TranslateHelper.translate("hello", targetLang)
                }
                if (probe.isFailure) {
                    throw IllegalStateException(
                        probe.exceptionOrNull()?.localizedMessage ?: "翻译接口不可用"
                    )
                }
                val result = TranslateBookTask.translateWholeBook(
                    book = book,
                    targetLang = targetLang,
                    translateChapter = { text ->
                        TranslateHelper.translate(text, targetLang).getOrThrow()
                    },
                    onProgress = { p ->
                        activity.runOnUiThread {
                            if (!p.finished) {
                                dialog.setMessage(
                                    activity.getString(
                                        R.string.translate_progress,
                                        p.current,
                                        p.total,
                                        p.chapterTitle
                                    )
                                )
                            }
                        }
                    }
                )
                withContext(IO) { }
                dialog.dismiss()
                if (result.book == null) {
                    activity.toastOnUi(
                        activity.getString(R.string.translate_book_failed, result.skippedChapters)
                    )
                } else {
                    activity.toastOnUi(
                        activity.getString(
                            R.string.translate_book_done,
                            result.translatedChapters,
                            result.book.name
                        )
                    )
                }
            } catch (e: CancellationException) {
                dialog.dismiss()
                activity.toastOnUi(R.string.translate_canceled)
            } catch (e: Exception) {
                dialog.dismiss()
                activity.toastOnUi(e.localizedMessage ?: "翻译失败")
            }
        }
    }
}