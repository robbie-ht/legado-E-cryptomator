package io.legado.app.ui.book.read

import android.os.Bundle
import android.view.ViewGroup
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.databinding.ActivityMarkdownReaderBinding
import io.legado.app.model.localBook.LocalBook
import io.legado.app.utils.LogUtils
import io.legado.app.utils.putPrefString
import io.legado.app.utils.setMarkdown
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.noties.markwon.Markwon
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.html.HtmlPlugin
import io.noties.markwon.image.glide.GlideImagesPlugin
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Markdown 阅读引擎
 *
 * .md / .markdown 文件打开时直接走这里, 用 Markwon 按语义渲染:
 * 标题层级、粗体斜体、代码块、列表、引用、表格、图片。
 * 不再先落到纯文本阅读界面。
 */
class MarkdownReaderActivity : BaseActivity<ActivityMarkdownReaderBinding>() {

    companion object {
        const val ENGINE_RENDER = "render"
        const val ENGINE_TEXT = "text"
    }

    override val binding by viewBinding(ActivityMarkdownReaderBinding::inflate)

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        val bookUrl = intent.getStringExtra("bookUrl")
        if (bookUrl.isNullOrBlank()) {
            finish()
            return
        }
        val book = appDb.bookDao.getBook(bookUrl)
        if (book == null) {
            toastOnUi(R.string.markdown_book_missing)
            finish()
            return
        }
        binding.titleBar.title = book.name
        // 双向切换: 渲染视图 <-> 文本阅读(分章/朗读)
        binding.btnTextMode.setOnClickListener {
            putPrefString(PreferKey.mdEngine, ENGINE_TEXT)
            startActivity<ReadBookActivity> {
                putExtra("bookUrl", bookUrl)
            }
            finish()
        }
        binding.titleBar.subtitle = book.author.takeIf { it.isNotBlank() }
            ?: getString(R.string.markdown_preview)
        lifecycleScope.launch {
            val raw = withContext(IO) {
                kotlin.runCatching {
                    LocalBook.getBookInputStream(book).use { input ->
                        String(input.readBytes(), Charsets.UTF_8)
                    }
                }.getOrElse {
                    it.localizedMessage ?: getString(R.string.markdown_load_failed)
                }
            }
            LogUtils.d("MdReader", "raw=${raw.length}")
            if (raw.isBlank()) {
                binding.tvMarkdown.text = getString(R.string.markdown_load_failed)
                return@launch
            }
            runCatching {
                val markwon = buildMarkwon()
                val spanned = markwon.toMarkdown(raw)
                withContext(Main) {
                    binding.tvMarkdown.setMarkdown(markwon, spanned) { }
                    binding.scrollView.scrollTo(0, 0)
                }
                LogUtils.d("MdReader", "rendered=${spanned.length}")
            }.onFailure { e ->
                LogUtils.d("MdReader", "render failed: ${e.message}")
                binding.tvMarkdown.text =
                    getString(R.string.markdown_load_failed) + "\n" + e.localizedMessage
            }
        }
    }

    private fun buildMarkwon(): Markwon {
        val density = resources.displayMetrics.density
        val width = (resources.displayMetrics.widthPixels - density * 36).toInt()
        return Markwon.builder(this)
            .usePlugin(
                GlideImagesPlugin.create(
                    Glide.with(this)
                        .applyDefaultRequestOptions(
                            RequestOptions().override(width).encodeQuality(86)
                        )
                )
            )
            .usePlugin(HtmlPlugin.create())
            .usePlugin(TablePlugin.create(this))
            .build()
    }
}
