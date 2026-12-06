package io.legado.app.ui.book.rich

import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import io.legado.app.help.book.MdEngine
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.databinding.ActivityRichReaderBinding
import io.legado.app.databinding.DialogRichStyleBinding
import io.legado.app.model.localBook.LocalBook
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.utils.LogUtils
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString
import io.legado.app.utils.setMarkdown
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import androidx.appcompat.app.AlertDialog
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 通用富文本阅读器
 *
 * 格式由 [RichFormatRegistry] 决定, 阅读器本身只负责:
 * 渲染显示 / 目录跳转 / 书签 / 排版设置 / 阅读进度。
 * 新增格式无需改动这个类。
 */
class RichReaderActivity : BaseActivity<ActivityRichReaderBinding>() {

    override val binding by viewBinding(ActivityRichReaderBinding::inflate)

    private var book: Book? = null
    private var doc: RenderedDoc? = null
    private var renderedWidth = 0

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        val bookUrl = intent.getStringExtra("bookUrl")
        if (bookUrl.isNullOrBlank()) return finish()
        val loaded = appDb.bookDao.getBook(bookUrl)
        if (loaded == null) {
            toastOnUi(R.string.markdown_book_missing)
            return finish()
        }
        book = loaded
        binding.titleBar.title = loaded.name
        binding.titleBar.subtitle = loaded.author.takeIf { it.isNotBlank() }
            ?: RichFormatRegistry.handlerFor(loaded.originName)?.name
        setupButtons()
        applyStyle()
        setupProgressIndicator()
        loadContent(loaded)
    }

    /** 滚动时在标题栏显示阅读进度, 12% 这样的粒度够了, 避免过度刷新 */
    private fun setupProgressIndicator() {
        binding.scrollView.setOnScrollChangeListener { _, _, _, _, _ ->
            updateProgressLabel()
        }
    }

    private var lastProgress = -1

    private fun updateProgressLabel() {
        val book = book ?: return
        val total = binding.tvContent.text?.length ?: return
        if (total <= 0) return
        val percent = (currentOffset() * 100 / total).coerceIn(0, 100)
        if (percent == lastProgress) return
        lastProgress = percent
        val author = book.author.takeIf { it.isNotBlank() }.orEmpty()
        binding.titleBar.subtitle = if (author.isEmpty()) "$percent%·已读" else "$author · $percent%"
    }

    private fun setupButtons() {
        binding.btnToc.setOnClickListener { showToc() }
        binding.btnBookmarkList.setOnClickListener { showBookmarks() }
        binding.btnBookmarkAdd.setOnClickListener { addBookmark() }
        binding.btnStyle.setOnClickListener { showStyleDialog() }
        binding.btnTextMode.setOnClickListener {
            val b = book ?: return@setOnClickListener
            MdEngine.put(this, b.bookUrl, MdEngine.TEXT)
            startActivity<ReadBookActivity> { putExtra("bookUrl", b.bookUrl) }
            finish()
        }
    }

    // ------------------------------------------------------------ 内容

    private fun loadContent(book: Book) {
        lifecycleScope.launch {
            val raw = withContext(IO) {
                kotlin.runCatching {
                    LocalBook.getBookInputStream(book).use {
                        String(it.readBytes(), Charsets.UTF_8)
                    }
                }.getOrElse {
                    it.localizedMessage ?: getString(R.string.markdown_load_failed)
                }
            }
            if (raw.isBlank()) {
                binding.tvContent.text = getString(R.string.markdown_load_failed)
                return@launch
            }
            val handler = RichFormatRegistry.handlerFor(book.originName) ?: run {
                binding.tvContent.text = getString(R.string.rich_unsupported_format)
                return@launch
            }
            LogUtils.d("RichReader", "handler=${handler.name} raw=${raw.length}")
            val width = withContext(Main) {
                val w = binding.scrollView.width
                if (w > 0) w else resources.displayMetrics.widthPixels
            }
            val result = withContext(IO) {
                runCatching { handler.render(this@RichReaderActivity, raw, width - 80) }
                    .getOrElse {
                        LogUtils.d("RichReader", "render failed: ${it.message}")
                        null
                    }
            }
            if (result == null) {
                binding.tvContent.text = getString(R.string.markdown_load_failed)
                return@launch
            }
            doc = result
            renderedWidth = width
            withContext(Main) {
                applyStyle()
                binding.tvContent.setMarkdown(buildMarkwonForRender(), result.content) { }
                LogUtils.d(
                    "RichReader",
                    "rendered=${result.content.length} toc=${result.toc.size}"
                )
                restoreProgress()
                binding.btnToc.isEnabled = result.hasToc
            }
        }
    }

    /**
     * setMarkdown 需要一个 Markwon 实例处理图片点击; 这里复用手柄里的构建逻辑
     * (保持一致的图片加载配置)
     */
    private fun buildMarkwonForRender(): io.noties.markwon.Markwon {
        val width = if (renderedWidth > 80) renderedWidth - 80 else 800
        return io.noties.markwon.Markwon.builder(this)
            .usePlugin(
                io.noties.markwon.image.glide.GlideImagesPlugin.create(
                    com.bumptech.glide.Glide.with(this)
                        .applyDefaultRequestOptions(
                            com.bumptech.glide.request.RequestOptions()
                                .override(width).encodeQuality(86)
                        )
                )
            )
            .usePlugin(io.noties.markwon.html.HtmlPlugin.create())
            .usePlugin(io.noties.markwon.ext.tables.TablePlugin.create(this))
            .build()
    }

    // ------------------------------------------------------------ 排版

    private fun applyStyle() {
        // 改字号/边距会触发重新布局, 先记下位置, 布局完再滚回去
        val keepOffset = if (binding.tvContent.text?.isNotEmpty() == true) currentOffset() else 0
        val bg = RichReaderPrefs.backgroundColor(this)
        val fg = RichReaderPrefs.textColor(this)
        binding.root.setBackgroundColor(bg)
        binding.bottomBar.setBackgroundColor(bg)
        binding.tvContent.setTextColor(fg)
        // 标题栏与底部按钮也要跟随配色: 否则浅色背景配深色主题会变成白字看不见
        binding.titleBar.setTextColor(fg)
        tintBottomButtons(fg)
        binding.tvContent.setTextSize(RichReaderPrefs.fontSize(this).toFloat())
        binding.tvContent.setLineSpacing(
            RichReaderPrefs.lineSpacing(this).toFloat(), 1f
        )
        val pad = dp(RichReaderPrefs.padding(this))
        binding.tvContent.setPadding(pad, pad, pad, pad * 2)
        if (keepOffset > 0) {
            binding.tvContent.post { scrollToOffset(keepOffset) }
        }
    }

    /**
     * 底部按钮文字跟随前景色。
     * 禁用态(比如没有目录时的「目录」按钮)用同色半透明，避免和背景糊成一片。
     */
    private fun tintBottomButtons(fg: Int) {
        val disabled = (fg and 0x00FFFFFF) or (0x66 shl 24)
        val states = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(disabled, fg)
        )
        listOf(
            binding.btnToc,
            binding.btnBookmarkList,
            binding.btnBookmarkAdd,
            binding.btnStyle,
            binding.btnTextMode
        ).forEach { it.setTextColor(states) }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun showStyleDialog() {
        val dialogBinding = DialogRichStyleBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.rich_style)
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.close, null)
            .create()

        dialogBinding.sbFontSize.max = 20
        dialogBinding.sbFontSize.progress = RichReaderPrefs.fontSize(this) - 12
        dialogBinding.sbFontSize.setOnSeekBarChangeListener(onSeek { v ->
            RichReaderPrefs.setFontSize(this, v + 12)
            applyStyle()
        })

        dialogBinding.sbLineSpacing.progress = RichReaderPrefs.lineSpacing(this)
        dialogBinding.sbLineSpacing.setOnSeekBarChangeListener(onSeek { v ->
            RichReaderPrefs.setLineSpacing(this, v)
            applyStyle()
        })

        dialogBinding.sbPadding.progress = RichReaderPrefs.padding(this) - 8
        dialogBinding.sbPadding.setOnSeekBarChangeListener(onSeek { v ->
            RichReaderPrefs.setPadding(this, v + 8)
            applyStyle()
        })

        fillPalette(dialogBinding.llBgPalette, RichReaderPrefs.backgroundPalette) { color ->
            RichReaderPrefs.setBackgroundColor(this, color)
            applyStyle()
            dialog.dismiss()
        }
        fillPalette(dialogBinding.llTextPalette, RichReaderPrefs.textPalette) { color ->
            RichReaderPrefs.setTextColor(this, color)
            applyStyle()
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun onSeek(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) onChange(progress)
        }

        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
    }

    private fun fillPalette(parent: LinearLayout, colors: List<Int>, onPick: (Int) -> Unit) {
        parent.removeAllViews()
        val size = dp(30)
        colors.forEach { color ->
            val view = View(this)
            val lp = LinearLayout.LayoutParams(size, size)
            lp.marginEnd = dp(8)
            view.layoutParams = lp
            view.background = GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1), 0x33000000)
            }
            view.setOnClickListener { onPick(color) }
            parent.addView(view)
        }
    }

    // ------------------------------------------------------------ 目录

    private fun showToc() {
        val items = doc?.toc.orEmpty()
        if (items.isEmpty()) {
            toastOnUi(R.string.rich_toc_empty)
            return
        }
        val titles = items.map { it.displayTitle() }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.rich_toc)
            .setItems(titles) { _, which ->
                scrollToOffset(items[which].offset)
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun scrollToOffset(offset: Int) {
        val tv = binding.tvContent
        val layout = tv.layout ?: return
        val line = layout.getLineForOffset(offset.coerceIn(0, tv.text.length))
        // TextView 是 ScrollView 的唯一子项, 其 top 已包含内边距,
        // 再加一次会多滚一段, 这里只按行位置算
        binding.scrollView.smoothScrollTo(0, layout.getLineTop(line))
        updateProgressLabel()
    }

    // ------------------------------------------------------------ 书签

    private fun currentOffset(): Int {
        val tv = binding.tvContent
        val scrollY = binding.scrollView.scrollY - tv.top
        val layout = tv.layout ?: return 0
        val line = layout.getLineForVertical(scrollY.coerceAtLeast(0))
        return layout.getLineStart(line).coerceIn(0, tv.text.length)
    }

    private fun addBookmark() {
        val b = book ?: return
        val offset = currentOffset()
        val text = binding.tvContent.text?.toString().orEmpty()
        val snippet = text.substring(offset.coerceIn(0, text.length))
            .lineSequence().firstOrNull { it.isNotBlank() }?.take(40)
            ?: getString(R.string.rich_bookmark_unnamed)
        val saved = RichBookmarkStore.add(
            this,
            RichBookmarkStore.RichBookmark(
                bookUrl = b.bookUrl,
                offset = offset,
                title = snippet,
                snippet = snippet,
                time = System.currentTimeMillis()
            )
        )
        toastOnUi(if (saved) R.string.rich_bookmark_added else R.string.rich_bookmark_exists)
    }

    private fun showBookmarks() {
        val b = book ?: return
        val items = RichBookmarkStore.list(this, b.bookUrl)
        if (items.isEmpty()) {
            toastOnUi(R.string.rich_bookmark_none)
            return
        }
        val titles = items.map { "${it.title}  ·  ${formatTime(it.time)}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.rich_bookmark_list)
            .setItems(titles) { _, which ->
                scrollToOffset(items[which].offset)
            }
            .setNeutralButton(R.string.rich_bookmark_clear) { _, _ ->
                RichBookmarkStore.list(this, b.bookUrl).forEach {
                    RichBookmarkStore.remove(this, b.bookUrl, it.offset)
                }
                toastOnUi(R.string.rich_bookmark_cleared)
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun formatTime(time: Long): String {
        val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
        return fmt.format(java.util.Date(time))
    }

    // ------------------------------------------------------------ 进度

    private fun restoreProgress() {
        val b = book ?: return
        val offset = RichBookmarkStore.progress(this, b.bookUrl)
        if (offset > 0) {
            binding.scrollView.post { scrollToOffset(offset) }
        }
    }

    override fun onStop() {
        super.onStop()
        book?.let { RichBookmarkStore.saveProgress(this, it.bookUrl, currentOffset()) }
    }
}