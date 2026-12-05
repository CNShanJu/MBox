package com.github.tvbox.osc.ui.dialog

import android.content.Context
import android.view.View
import com.github.tvbox.osc.R
import com.github.tvbox.osc.databinding.DialogImportRuleUrlBinding
import com.github.tvbox.osc.util.purify.PurifyRuleSource

/**
 * 从网址导入过滤规则。
 *
 * <p>只负责收地址与校验，真正的下载合并交给 {@code PurifyTransferCoordinator}：
 * 弹窗先关掉再开始请求，加载遮罩挂在页面上，避免"弹窗里转圈 + 下面还挂着弹窗"的叠加。
 */
class ImportRuleUrlDialog(
    context: Context,
    private val onConfirm: (String) -> Unit
) : AppCenterPopupView(context) {

    override fun getImplLayoutId(): Int = R.layout.dialog_import_rule_url

    private val binding by lazy { DialogImportRuleUrlBinding.bind(popupImplView) }

    override fun onCreate() {
        super.onCreate()
        binding.btnCancel.setOnClickListener { dismiss() }
        binding.btnConfirm.setOnClickListener {
            val url = binding.etUrl.text?.toString()?.trim().orEmpty()
            val error = PurifyRuleSource.urlError(url)
            if (error != null) {
                // 就地报错，不用 toast 再打断一次
                binding.tilUrl.error = error
                return@setOnClickListener
            }
            binding.tilUrl.error = null
            dismiss()
            onConfirm(url)
        }
        binding.etUrl.requestFocus()
        binding.etUrl.post { showKeyboardSafely() }
    }

    private fun showKeyboardSafely() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
                as? android.view.inputmethod.InputMethodManager ?: return
        if (binding.etUrl.visibility != View.VISIBLE) return
        runCatching { imm.showSoftInput(binding.etUrl, 0) }
    }
}
