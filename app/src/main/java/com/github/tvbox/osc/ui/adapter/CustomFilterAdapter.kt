package com.github.tvbox.osc.ui.adapter

import com.chad.library.adapter.base.BaseQuickAdapter
import com.chad.library.adapter.base.BaseViewHolder
import com.github.tvbox.osc.R
import com.github.tvbox.osc.util.M3u8Purifier

/** 自定义过滤规则列表：整行点击=编辑，右侧按钮=编辑/删除；按规则类型显示标签。 */
class CustomFilterAdapter :
    BaseQuickAdapter<String, BaseViewHolder>(R.layout.item_custom_filter, ArrayList()) {

    override fun convert(helper: BaseViewHolder, item: String) {
        val label = when (M3u8Purifier.ruleMode(item)) {
            M3u8Purifier.RULE_PATH -> "精准"
            M3u8Purifier.RULE_EXTINF -> "EXTINF"
            else -> "关键词"
        }
        helper.setText(R.id.tv_type, label)
        helper.setText(R.id.tv_fragment, M3u8Purifier.ruleValue(item))
        helper.addOnClickListener(R.id.tv_edit)
        helper.addOnClickListener(R.id.tv_delete)
    }
}
