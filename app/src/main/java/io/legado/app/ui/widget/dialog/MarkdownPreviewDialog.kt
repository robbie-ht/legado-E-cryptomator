package io.legado.app.ui.widget.dialog

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.data.entities.Book
import io.legado.app.databinding.DialogMarkdownPreviewBinding
import io.legado.app.model.localBook.LocalBook
import io.legado.app.utils.LogUtils
import io.legado.app.utils.setMarkdown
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
 * Markdown 渲染预览
 *
 * 用 Markwon 把书籍内容按 Markdown 真正渲染出来: 标题层级、粗体斜体、
 * 代码块、列表、引用、表格、图片都按语义显示, 而不是把标记当普通文字。
 */
class MarkdownPreviewDialog() : BaseDialogFragment(R.layout.dialog_markdown_preview) {

    constructor(book: Book) : this() {
        arguments = Bundle().apply {
            putString("bookUrl", book.bookUrl)
            putString("name", book.name)
            putString("author", book.author)
        }
    }

    private val binding by viewBinding(DialogMarkdownPreviewBinding::bind)

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val bookUrl = arguments?.getString("bookUrl") ?: return dismiss()
        val name = arguments?.getString("name").orEmpty()
        val author = arguments?.getString("author").orEmpty()
        binding.titleBar.title = name
        binding.titleBar.subtitle = author.takeIf { it.isNotBlank() }
                ?: getString(R.string.markdown_preview)
        load(bookUrl)
    }

    private fun load(bookUrl: String) {
        lifecycleScope.launch {
            val raw = withContext(IO) {
                kotlin.runCatching {
                    val book = io.legado.app.data.appDb.bookDao.getBook(bookUrl)
                        ?: return@runCatching ""
                    LocalBook.getBookInputStream(book).use { input ->
                        String(input.readBytes(), Charsets.UTF_8)
                    }
                }.getOrElse {
                    return@withContext it.localizedMessage
                        ?: getString(R.string.markdown_load_failed)
                }
            }
            LogUtils.d("MdPreview", "raw length=${raw.length}")
            if (raw.isBlank()) {
                binding.tvMarkdown.text = getString(R.string.markdown_load_failed)
                return@launch
            }
            runCatching {
                val markwon = buildMarkwon()
                val spanned = markwon.toMarkdown(raw)
                withContext(Main) {
                    binding.tvMarkdown.setMarkdown(markwon, spanned) { }
                }
                LogUtils.d("MdPreview", "rendered=${spanned.length}")
            }.onFailure { e ->
                e.printStackTrace()
                LogUtils.d("MdPreview", "render failed: ${e.message}")
                binding.tvMarkdown.text =
                    getString(R.string.markdown_load_failed) + "\n" + e.localizedMessage
            }
        }
    }

    private fun buildMarkwon(): Markwon {
        val density = resources.displayMetrics.density
        val width = (resources.displayMetrics.widthPixels - density * 36).toInt()
        return Markwon.builder(requireContext())
            .usePlugin(
                GlideImagesPlugin.create(
                    Glide.with(requireContext())
                        .applyDefaultRequestOptions(
                            RequestOptions().override(width).encodeQuality(86)
                        )
                )
            )
            .usePlugin(HtmlPlugin.create())
            .usePlugin(TablePlugin.create(requireContext()))
            .build()
    }
}