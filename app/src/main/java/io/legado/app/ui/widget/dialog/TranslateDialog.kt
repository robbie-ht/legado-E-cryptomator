package io.legado.app.ui.widget.dialog

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.databinding.DialogTranslateBinding
import io.legado.app.help.translate.TranslateHelper
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefString
import io.legado.app.utils.sendToClip
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.launch

/**
 * 划词翻译对话框
 */
class TranslateDialog() : BaseDialogFragment(R.layout.dialog_translate) {

    constructor(text: String) : this() {
        arguments = Bundle().apply {
            putString("text", text)
        }
    }

    private val binding by viewBinding(DialogTranslateBinding::bind)

    private val sourceText: String
        get() = arguments?.getString("text").orEmpty()

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        binding.tvSource.text = sourceText
        val labels = TranslateHelper.languages.map { it.label }
        val adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spLang.adapter = adapter
        var targetIndex = TranslateHelper.languages.indexOfFirst {
            it.code == requireContext().getPrefString("translateTargetLang", "zh-CN")
        }
        if (targetIndex < 0) targetIndex = 0
        binding.spLang.setSelection(targetIndex)
        binding.spLang.onItemSelectedListener = object :
            android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long
            ) {
                requireContext().putPrefString(
                    "translateTargetLang",
                    TranslateHelper.languages[position].code
                )
                doTranslate()
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        binding.btnCopy.setOnClickListener {
            val text = binding.tvResult.text?.toString().orEmpty()
            if (text.isNotBlank()) requireContext().sendToClip(text)
        }
        binding.btnRefresh.setOnClickListener { doTranslate() }
        doTranslate()
    }

    private fun doTranslate() {
        val context = context ?: return
        if (sourceText.isBlank()) {
            binding.tvResult.setText(R.string.translate_empty)
            return
        }
        val lang = TranslateHelper.languages[binding.spLang.selectedItemPosition].code
        binding.tvResult.setText(R.string.translate_doing)
        lifecycleScope.launch {
            val result = TranslateHelper.translate(sourceText, lang)
            result.onSuccess {
                if (isAdded) {
                    binding.tvResult.text = it.ifBlank { getString(R.string.translate_empty) }
                }
            }.onFailure {
                if (isAdded) {
                    // 接口报错可能很长(英文大写), 截断显示
                    binding.tvResult.text = it.localizedMessage?.take(160)
                }
            }
        }
    }

    companion object {
        fun show(fragmentManager: FragmentManager, text: String) {
            TranslateDialog(text).show(fragmentManager, "translate")
        }
    }
}