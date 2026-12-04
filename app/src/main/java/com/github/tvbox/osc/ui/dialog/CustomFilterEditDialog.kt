package com.github.tvbox.osc.ui.dialog

import android.content.Context
import android.text.InputFilter
import com.github.tvbox.osc.R
import com.github.tvbox.osc.databinding.DialogCustomFilterEditBinding
import com.github.tvbox.osc.player.api.PlayConfig
import com.github.tvbox.osc.util.AppBubble
import com.github.tvbox.osc.util.M3u8Purifier

/**
 * 自定义过滤规则的输入弹窗：纯 UI，只把打包后的规则值回传给调用方，不读配置。
 * 三种模式分别是关键词（原样）、精准地址（path: 前缀）、EXTINF 标题（extinf: 前缀），
 * 统一用 M3u8Purifier.buildRule 打包 / ruleMode 反推。
 *
 * @param validate 可选校验：入参是打包后的存储值，返回错误文案表示不通过（弹窗不关闭）
 */
class CustomFilterEditDialog(
    context: Context,
    private val initial: String? = null,
    private val validate: ((String) -> String?)? = null,
    private val onConfirm: (String) -> Unit
) : AppCenterPopupView(context) {

    override fun getImplLayoutId(): Int = R.layout.dialog_custom_filter_edit

    /** onCreate 时才绑定(popupImplView 那时才存在);供限长逻辑在模式切换时复用。 */
    private val binding by lazy { DialogCustomFilterEditBinding.bind(popupImplView) }

    override fun onCreate() {
        super.onCreate()
        binding.tvTitle.text = if (initial == null) "新增过滤片段" else "编辑过滤片段"
        // 上限按「存储值」算(含 path:/extinf: 前缀),输入框只填原文,所以要把前缀长度让出来;
        // 超长规则不截断(截断后的 path 规则可能误伤正片),输入阶段就挡住
        applyLengthLimit()

        // 编辑时用前缀反推原模式,输入框只显示去掉前缀后的原文
        when (M3u8Purifier.ruleMode(initial)) {
            M3u8Purifier.RULE_PATH -> binding.rbPath.isChecked = true
            M3u8Purifier.RULE_EXTINF -> binding.rbExtinf.isChecked = true
            else -> binding.rbKeyword.isChecked = true
        }
        binding.etFragment.setText(initial?.let { M3u8Purifier.ruleValue(it) }.orEmpty())
        binding.etFragment.setSelection(binding.etFragment.text?.length ?: 0)

        fun refreshHint() {
            binding.tvModeHint.text = when {
                binding.rbExtinf.isChecked ->
                    "EXTINF：匹配分片自己的 #EXTINF 行（含标题，不区分大小写）。广告标记只写在标题里时用这个。例：广告"
                binding.rbPath.isChecked ->
                    "精准地址：只按分片地址的路径匹配，忽略域名和 ? 后的参数。同一个片段换域名、换签名都能命中。例：/ads/segment.ts"
                else ->
                    "关键词：匹配分片地址中的任意一段文字（不区分大小写）。例：/ads/ 或 ad_"
            }
        }
        refreshHint()
        binding.rgMode.setOnCheckedChangeListener { _, _ ->
            applyLengthLimit()
            refreshHint()
        }

        binding.btnCancel.setOnClickListener { dismiss() }
        binding.btnConfirm.setOnClickListener {
            val value = binding.etFragment.text.toString().trim()
            if (value.isEmpty()) {
                AppBubble.toast("请输入过滤规则")
                return@setOnClickListener
            }
            val mode = when {
                binding.rbExtinf.isChecked -> M3u8Purifier.RULE_EXTINF
                binding.rbPath.isChecked -> M3u8Purifier.RULE_PATH
                else -> M3u8Purifier.RULE_KEYWORD
            }
            val rule = M3u8Purifier.buildRule(value, mode)
            // 存储层对超长规则是整条丢弃的;这里再兜一次,保证"提示成功"就一定写进去了
            if (rule.length > PlayConfig.getVideoPurifyMaxRuleLength()) {
                AppBubble.toast("规则最多 ${PlayConfig.getVideoPurifyMaxRuleLength()} 字")
                return@setOnClickListener
            }
            val error = validate?.invoke(rule)
            if (error != null) {
                AppBubble.toast(error)
                return@setOnClickListener
            }
            onConfirm(rule)
            dismiss()
        }
    }

    /** 当前模式允许输入的原文字数 = 存储上限 - 前缀长度；切换模式后已输入的超长部分同步裁掉。 */
    private fun applyLengthLimit() {
        val prefixLength = when {
            binding.rbExtinf.isChecked -> M3u8Purifier.EXTINF_RULE_PREFIX.length
            binding.rbPath.isChecked -> M3u8Purifier.PATH_RULE_PREFIX.length
            else -> 0
        }
        val limit = PlayConfig.getVideoPurifyMaxRuleLength() - prefixLength
        binding.etFragment.filters = arrayOf(InputFilter.LengthFilter(limit))
        val text = binding.etFragment.text
        if (text != null && text.length > limit) {
            binding.etFragment.setText(text.subSequence(0, limit))
            binding.etFragment.setSelection(limit)
        }
    }
}
