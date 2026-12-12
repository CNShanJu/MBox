package com.github.tvbox.osc.ui.dialog

import android.content.Context
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import com.github.tvbox.osc.R
import com.github.tvbox.osc.databinding.DialogMarkAdBinding
import com.github.tvbox.osc.player.api.PlayConfig
import com.github.tvbox.osc.util.AppBubble
import com.github.tvbox.osc.util.FastClickCheckUtil
import com.github.tvbox.osc.util.M3u8Purifier
import com.github.tvbox.osc.util.purify.AdRuleCandidate
import com.github.tvbox.osc.util.purify.AdRuleKind

/**
 * 播放中「标记为广告」：选定匹配方式（关键词 / 域名 / 分片），输入框自动填上该方式解析出来的值，
 * 也可自己改；点「标记」由宿主写入过滤列表。
 *
 * 三种方式始终都在（解析不出的只是输入框为空、占位给示例），切换方式即重新填该方式的解析结果。
 *
 * @param segmentUrl 当前分片的地址（已是源站地址；本机代理地址会先还原），只用于让用户确认标的是哪一片
 * @param candidates 自动解析出的候选，按「分片 → 域名 → 关键词」排列，可能为空（此时也能手填）
 * @param onClosed 弹窗关闭（取消 / 点外部 / 标记后自动关）时回调，宿主据此恢复被暂停的播放
 */
class MarkAdDialog(
    context: Context,
    private val segmentUrl: String,
    private val candidates: List<AdRuleCandidate>,
    private val onConfirm: OnConfirmListener,
    private val onClosed: OnClosedListener? = null
) : AppCenterPopupView(context) {

    /** 弹窗关闭（取消 / 点外部 / 标记后自动关）时回调，宿主据此恢复被暂停的播放。 */
    fun interface OnClosedListener {
        fun onClosed()
    }

    override fun onDismiss() {
        super.onDismiss()
        onClosed?.onClosed()
    }

    /** 确认一条规则：入参是可直接写入过滤列表的存储值（带 `domain:` / `path:` 前缀）。 */
    fun interface OnConfirmListener {
        fun onConfirm(rule: String)
    }

    override fun getImplLayoutId(): Int = R.layout.dialog_mark_ad

    private val binding by lazy { DialogMarkAdBinding.bind(popupImplView) }

    /** 一种匹配方式：对应的候选种类、存储值前缀长度（输入上限要让出来）、输入框占位示例。 */
    private class ModeSpec(val kind: AdRuleKind, val prefixLength: Int, val example: String)

    private val modes = linkedMapOf(
        R.id.chip_keyword to ModeSpec(AdRuleKind.KEYWORD, 0, "如 /ads/"),
        R.id.chip_domain to ModeSpec(
            AdRuleKind.DOMAIN, M3u8Purifier.DOMAIN_RULE_PREFIX.length, "如 ads.example.com"),
        R.id.chip_path to ModeSpec(
            AdRuleKind.PATH, M3u8Purifier.PATH_RULE_PREFIX.length, "如 /ads/segment.ts"),
    )

    private lateinit var mode: ModeSpec

    override fun onCreate() {
        super.onCreate()
        binding.tvSegment.text = segmentUrl
        // 地址单行中间省略、看不全：点整行（或右侧复制图标）开卡片看全文并复制
        binding.rowSegment.setOnClickListener {
            (context as? android.app.Activity)?.let { host ->
                TextCopyDialog.showInHostView(host, "分片地址", segmentUrl)
            }
        }
        val chips = listOf(
            binding.chipKeyword to modes.getValue(R.id.chip_keyword),
            binding.chipDomain to modes.getValue(R.id.chip_domain),
            binding.chipPath to modes.getValue(R.id.chip_path),
        )
        chips.forEach { (chip, spec) ->
            chip.setOnClickListener { view ->
                FastClickCheckUtil.check(view)
                // 切换方式 = 重新填该方式的解析结果（用户手改的内容按主动切换处理）
                selectMode(chip, spec, chips, prefill = true)
            }
        }
        // 默认落在最精确、且有解析结果的那一档；一条都没解析出来就用关键词（最通用的手填方式）
        val first = candidates.firstOrNull()
        val defaultChip = when (first?.kind) {
            AdRuleKind.PATH -> binding.chipPath to modes.getValue(R.id.chip_path)
            AdRuleKind.DOMAIN -> binding.chipDomain to modes.getValue(R.id.chip_domain)
            else -> binding.chipKeyword to modes.getValue(R.id.chip_keyword)
        }
        selectMode(defaultChip.first, defaultChip.second, chips, prefill = true)

        binding.etRule.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(editable: Editable?) = renderFeedback()
        })

        binding.btnCancel.setOnClickListener { dismiss() }
        binding.btnConfirm.setOnClickListener { view ->
            FastClickCheckUtil.check(view)
            val value = binding.etRule.text.toString().trim()
            if (value.isEmpty()) {
                AppBubble.toast("请输入过滤规则")
                return@setOnClickListener
            }
            val rule = M3u8Purifier.buildRule(value, mode.kind.ruleMode)
            // 域名档兜底显示的是"整条视频的域名"，直接用它会删掉所有分片：这里拦住，提示换方式
            if (mode.kind == AdRuleKind.DOMAIN
                && candidates.none { it.kind == AdRuleKind.DOMAIN }
                && value.equals(currentHost, true)
            ) {
                AppBubble.toast("这个域名会删掉整条视频，请换关键词或分片")
                return@setOnClickListener
            }
            // 存储层对超长规则是整条丢弃的；先兜住，保证"提示成功"就一定写进去了
            if (rule.length > PlayConfig.getVideoPurifyMaxRuleLength()) {
                AppBubble.toast("规则最多 ${PlayConfig.getVideoPurifyMaxRuleLength()} 字")
                return@setOnClickListener
            }
            onConfirm.onConfirm(rule)
            dismiss()
        }
    }

    /**
     * 选中某个匹配方式：选择键只切 isSelected（底与字由 WidgetBtn 的选择器给）；
     * 输入框的悬浮标签 = 该方式的名字，占位 = 该方式的示例，内容 = 该方式的解析结果。
     */
    private fun selectMode(
        chip: android.widget.TextView,
        spec: ModeSpec,
        chips: List<Pair<android.widget.TextView, ModeSpec>>,
        prefill: Boolean
    ) {
        mode = spec
        chips.forEach { (current, currentSpec) -> current.isSelected = currentSpec === spec }
        binding.tilRule.hint = chip.text
        binding.etRule.hint = spec.example
        if (prefill) {
            val candidate = candidates.firstOrNull { it.kind == spec.kind }
            val fallback = if (spec.kind == AdRuleKind.DOMAIN) currentHost else ""
            binding.etRule.setText(candidate?.let { M3u8Purifier.ruleValue(it.rule) } ?: fallback)
        }
        applyLengthLimit()
        renderFeedback()
    }

    /**
     * 当前分片所在域名：域名这一档即使按安全口径不给候选，也应把域名显示出来——
     * 用户需要知道这条广告出自哪个域名才判断得了怎么标（能不能标由保存那一步把关）。
     */
    private val currentHost: String by lazy {
        M3u8Purifier.normalizeDomain(M3u8Purifier.hostOf(segmentUrl))
    }

    /** 当前模式允许输入的原文字数 = 存储上限 - 前缀长度；切换模式后已输入的超长部分同步裁掉。 */
    private fun applyLengthLimit() {
        val limit = PlayConfig.getVideoPurifyMaxRuleLength() - mode.prefixLength
        binding.etRule.filters = arrayOf(InputFilter.LengthFilter(limit))
        val text = binding.etRule.text
        if (text != null && text.length > limit) {
            binding.etRule.setText(text.subSequence(0, limit))
            binding.etRule.setSelection(limit)
        }
    }

    /**
     * 输入框下面那一行：解析结果原样时给命中数（选之前就知道波及范围）；
     * 该方式没有解析出候选时给一句就地说明，避免"点了没反应"的错觉（不是常驻说明文本，属当前操作结果）。
     * 用户手改过就不再有意义，直接收起。
     */
    private fun renderFeedback() {
        val value = binding.etRule.text?.toString()?.trim().orEmpty()
        val candidate = candidates.firstOrNull {
            it.kind == mode.kind && it.value.equals(value, ignoreCase = true)
        }
        when {
            candidate != null -> {
                binding.tvHits.text = if (candidate.hits <= 1) "仅此 1 片" else "命中 ${candidate.hits} 片"
                binding.tvHits.visibility = android.view.View.VISIBLE
            }
            value.isEmpty() -> {
                // 不写"可手动填写"：这种空多半是"会命中整条视频"，手填反而容易误删
                binding.tvHits.text = "这种规则会命中过多分片，不适合标记"
                binding.tvHits.visibility = android.view.View.VISIBLE
            }
            mode.kind == AdRuleKind.DOMAIN && value.equals(currentHost, true) -> {
                binding.tvHits.text = "这个域名会命中整条视频，换个方式标记"
                binding.tvHits.visibility = android.view.View.VISIBLE
            }
            else -> binding.tvHits.visibility = android.view.View.GONE
        }
    }
}
