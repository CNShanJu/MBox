package com.github.tvbox.osc.ui.adapter

import com.chad.library.adapter.base.BaseQuickAdapter
import com.chad.library.adapter.base.BaseViewHolder
import com.github.tvbox.osc.R
import com.github.tvbox.osc.util.M3u8Purifier

/**
 * 自定义过滤规则列表。
 * 普通态：整行点击 = 编辑，右侧按钮 = 编辑/删除，长按由页面弹菜单。
 * 多选态（页面长按「多选」进入）：类型标签的位置换成勾选框，点条目 = 勾选/取消，供批量导出与删除。
 */
class CustomFilterAdapter :
    BaseQuickAdapter<String, BaseViewHolder>(R.layout.item_custom_filter, ArrayList()) {

    private var selectMode = false

    /** 多选态下已勾选的规则(按存储值,与列表位置解耦) */
    private val selected = LinkedHashSet<String>()

    /** 勾选数变化:页面据此刷新标题「已选 N 项」与操作键的可用态 */
    var onSelectCountListener: ((Int) -> Unit)? = null

    fun inSelectMode(): Boolean = selectMode

    override fun convert(helper: BaseViewHolder, item: String) {
        // 标签写「规则比的是哪一部分」，与编辑弹窗的匹配方式同名：关键词 / 域名 / 分片。
        // 存量无前缀规则靠值的样子区分：形如 ads.example.com 的标「域名」（匹配行为仍是地址子串，等价）。
        val label = when (M3u8Purifier.ruleMode(item)) {
            M3u8Purifier.RULE_PATH, M3u8Purifier.RULE_EXTINF -> "分片"
            M3u8Purifier.RULE_DOMAIN -> "域名"
            M3u8Purifier.RULE_REGEX -> "正则"
            else -> if (M3u8Purifier.looksLikeDomain(item)) "域名" else "关键词"
        }
        helper.setText(R.id.tv_type, label)
            .setText(R.id.tv_fragment, M3u8Purifier.ruleValue(item))
        // 注意 BRVAH 的 setGone(viewId, visible) 第二个参数是"是否可见"(不是"是否隐藏")!
        // RecyclerView 复用会保留上次的显隐,两个分支的每个控件都必须显式置
        helper.setGone(R.id.cb, selectMode)
        helper.setGone(R.id.tv_type, !selectMode)
        helper.setGone(R.id.tv_edit, !selectMode)
        helper.setGone(R.id.tv_delete, !selectMode)
        if (selectMode) {
            helper.setChecked(R.id.cb, selected.contains(item))
        } else {
            helper.addOnClickListener(R.id.tv_edit)
            helper.addOnClickListener(R.id.tv_delete)
        }
    }

    /** 页面刷新入口:换数据后,已不存在的规则不能继续算在勾选里 */
    fun submit(rules: List<String>) {
        setNewData(rules)
        selected.retainAll(rules.toSet())
        notifySelectCount()
    }

    // ------------------------------------------------------------------
    // 多选(导出 / 删除共用同一套勾选)
    // ------------------------------------------------------------------

    /** 进入/退出多选态;切换时清空勾选 */
    fun setSelectMode(on: Boolean) {
        if (selectMode == on) return
        selectMode = on
        selected.clear()
        notifyDataSetChanged()
        notifySelectCount()
    }

    /** 勾选/取消一条 */
    fun toggleSelection(value: String) {
        if (!selected.remove(value)) selected.add(value)
        notifyDataSetChanged()
        notifySelectCount()
    }

    /** 全选 / 全不选 */
    fun setSelectAll(all: Boolean) {
        selected.clear()
        if (all) selected.addAll(data.orEmpty())
        notifyDataSetChanged()
        notifySelectCount()
    }

    val isAllSelected: Boolean
        get() = !data.isNullOrEmpty() && data!!.all { selected.contains(it) }

    /** 已勾选的规则(按列表顺序) */
    fun selection(): List<String> = data.orEmpty().filter { selected.contains(it) }

    private fun notifySelectCount() {
        onSelectCountListener?.invoke(selected.size)
    }
}
