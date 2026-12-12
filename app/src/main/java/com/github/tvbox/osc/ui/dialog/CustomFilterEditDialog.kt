package com.github.tvbox.osc.ui.dialog

import android.content.Context
import android.text.InputFilter
import android.view.View
import android.widget.TextView
import com.github.tvbox.osc.R
import com.github.tvbox.osc.databinding.DialogCustomFilterEditBinding
import com.github.tvbox.osc.player.api.PlayConfig
import com.github.tvbox.osc.util.AppBubble
import com.github.tvbox.osc.util.FastClickCheckUtil
import com.github.tvbox.osc.util.M3u8Purifier

/**
 * 自定义过滤规则的输入弹窗：纯 UI，只把打包后的规则值回传给调用方，不读配置。
 * 三种匹配方式（关键词 / 域名 / 分片）分别对应存储值的原样、`domain:` 前缀、`path:` 前缀，
 * 统一用 M3u8Purifier.buildRule 打包 / ruleMode 反推。
 *
 * 存量 `extinf:`（分片标题）规则不再单列一档：打开时落在「分片」上、输入框显示标题文字，
 * 只要用户没主动切换方式就按原前缀保存，避免把标题规则悄悄改成路径规则。
 *
 * 弹窗不放说明文本：方式名即含义，当前方式的示例作输入框占位。
 *
 * @param validate 可选校验：入参是打包后的存储值，返回错误文案表示不通过（弹窗不关闭）
 * @param onImport 「从文件导入」入口（仅新增时显示）：点击后先关弹窗再回调，由调用方拉起文件选择器
 */
class CustomFilterEditDialog(
    context: Context,
    private val initial: String? = null,
    private val validate: ((String) -> String?)? = null,
    private val onConfirm: (String) -> Unit,
    private val onImport: (() -> Unit)? = null
) : AppCenterPopupView(context) {

    override fun getImplLayoutId(): Int = R.layout.dialog_custom_filter_edit

    /** onCreate 时才绑定(popupImplView 那时才存在);供限长逻辑在模式切换时复用。 */
    private val binding by lazy { DialogCustomFilterEditBinding.bind(popupImplView) }

    /** 一种匹配方式：规则模式、存储值前缀长度(输入上限要让出来)、输入框占位示例。 */
    private class ModeSpec(val rule: Int, val prefixLength: Int, val example: String)

    private val modes = mapOf(
        R.id.chip_keyword to ModeSpec(
            M3u8Purifier.RULE_KEYWORD, 0, "如 /ads/ 或 regex:ad\\d+\\.ts$"),
        R.id.chip_domain to ModeSpec(
            M3u8Purifier.RULE_DOMAIN, M3u8Purifier.DOMAIN_RULE_PREFIX.length, "如 ads.example.com"),
        R.id.chip_path to ModeSpec(
            M3u8Purifier.RULE_PATH, M3u8Purifier.PATH_RULE_PREFIX.length, "如 /ads/segment.ts"),
    )

    private lateinit var chips: List<Pair<TextView, ModeSpec>>

    private lateinit var mode: ModeSpec

    /** 用户主动点过方式键：此时才把「分片」当路径，否则存量 extinf 规则保持标题口径。 */
    private var modePickedByUser = false

    override fun onCreate() {
        super.onCreate()
        binding.tvTitle.text = if (initial == null) "新增过滤片段" else "编辑过滤片段"
        // 「导入」只在新增时给:编辑已有规则时导入会往列表里追加,与这一格无关
        if (initial == null && onImport != null) {
            binding.tvImport.visibility = View.VISIBLE
            binding.tvImport.setOnClickListener {
                FastClickCheckUtil.check(it)
                dismiss()
                onImport.invoke()
            }
        } else {
            binding.tvImport.visibility = View.GONE
        }

        chips = listOf(
            binding.chipKeyword to modes.getValue(R.id.chip_keyword),
            binding.chipDomain to modes.getValue(R.id.chip_domain),
            binding.chipPath to modes.getValue(R.id.chip_path),
        )

        // 编辑时用前缀反推原模式,输入框只显示去掉前缀后的原文;extinf 归到「分片」这一档
        val initialChip = when (M3u8Purifier.ruleMode(initial)) {
            M3u8Purifier.RULE_DOMAIN -> R.id.chip_domain
            M3u8Purifier.RULE_PATH, M3u8Purifier.RULE_EXTINF -> R.id.chip_path
            else -> R.id.chip_keyword
        }
        selectMode(chips.first { it.first.id == initialChip }.second)
        binding.etFragment.setText(initial?.let { M3u8Purifier.ruleValue(it) }.orEmpty())
        binding.etFragment.setSelection(binding.etFragment.text?.length ?: 0)

        chips.forEach { (chip, spec) ->
            chip.setOnClickListener {
                FastClickCheckUtil.check(it)
                modePickedByUser = true
                selectMode(spec)
            }
        }

        binding.btnCancel.setOnClickListener { dismiss() }
        binding.btnConfirm.setOnClickListener {
            val value = binding.etFragment.text.toString().trim()
            if (value.isEmpty()) {
                AppBubble.toast("请输入过滤规则")
                return@setOnClickListener
            }
            val rule = M3u8Purifier.buildRule(value, saveMode())
            // 正则当场编译一次：语法错的规则存进去只会静默失效，不如在这里拦住
            if (M3u8Purifier.isRegexRule(rule) && M3u8Purifier.compileRegexRule(rule) == null) {
                AppBubble.toast("正则表达式无效")
                return@setOnClickListener
            }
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

    /** 实际写入的前缀：未主动切换时，存量规则保持原前缀，不静默换口径。 */
    private fun saveMode(): Int {
        val original = M3u8Purifier.ruleMode(initial)
        if (!modePickedByUser && original == M3u8Purifier.RULE_EXTINF
            && mode.rule == M3u8Purifier.RULE_PATH) {
            return M3u8Purifier.RULE_EXTINF
        }
        // 正则规则挂在「关键词」档下编辑：没主动切档就继续按正则保存
        if (!modePickedByUser && original == M3u8Purifier.RULE_REGEX
            && mode.rule == M3u8Purifier.RULE_KEYWORD) {
            return M3u8Purifier.RULE_REGEX
        }
        return mode.rule
    }

    /**
     * 选中某个匹配方式:选择键只切 isSelected(底与字由 WidgetBtn 那对选择器给);
     * 输入框的悬浮标签 = 该方式的名字,占位 = 该方式的示例(标签与示例不同,空框聚焦时不会重复同一句)。
     */
    private fun selectMode(spec: ModeSpec) {
        mode = spec
        chips.forEach { (chip, current) -> chip.isSelected = current === spec }
        binding.tilFragment.hint = chips.firstOrNull { it.second === spec }?.first?.text
        // 存量标题规则落在「分片」档时,示例给标题的样子,不给路径示例
        val legacyTitle = !modePickedByUser && spec.rule == M3u8Purifier.RULE_PATH
                && M3u8Purifier.ruleMode(initial) == M3u8Purifier.RULE_EXTINF
        binding.etFragment.hint = if (legacyTitle) "如 广告" else spec.example
        applyLengthLimit()
    }

    /** 当前模式允许输入的原文字数 = 存储上限 - 前缀长度；关键词档额外让出 regex: 的位置。 */
    private fun applyLengthLimit() {
        val reserved = if (mode.rule == M3u8Purifier.RULE_KEYWORD) {
            M3u8Purifier.REGEX_RULE_PREFIX.length
        } else {
            mode.prefixLength
        }
        val limit = PlayConfig.getVideoPurifyMaxRuleLength() - reserved
        binding.etFragment.filters = arrayOf(InputFilter.LengthFilter(limit))
        val text = binding.etFragment.text
        if (text != null && text.length > limit) {
            binding.etFragment.setText(text.subSequence(0, limit))
            binding.etFragment.setSelection(limit)
        }
    }
}
