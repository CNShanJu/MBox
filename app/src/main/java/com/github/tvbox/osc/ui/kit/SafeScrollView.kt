package com.github.tvbox.osc.ui.kit

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.ScrollView

/**
 * 防御 AOSP [ScrollView] 的焦点失效崩溃。
 *
 * Android 16(及若干低版本)的 ScrollView.onSizeChanged 会在宽度变化时,对
 * `findFocus()` 命中的 view 调 `offsetDescendantRectToMyCoords` 计算"把焦点滚进
 * 可视区"的偏移。若该 view 正从视图树移除(典型:TV 端 RecyclerView 的 item 持有
 * 焦点时被回收、弹窗关闭过程中焦点尚未转移),它的 parent 链已断开,framework
 * 直接抛 `IllegalArgumentException: parameter must be a descendant of this view`
 * 并把 Activity 打崩 —— 堆栈全在 framework,业务层无法拦截。
 *
 * 这里在调用 super 前先检查焦点 view 是否仍在本视图树内,不在就主动清焦点;
 * 再用 try/catch 兜住极端竞态(焦点在 super 执行期间才失效)。被忽略的只是一次
 * "把焦点滚进可视区"的修正,下次尺寸变化会重算,不影响布局与滚动正确性。
 */
open class SafeScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ScrollView(context, attrs, defStyleAttr) {

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        dropStaleFocus()
        try {
            super.onSizeChanged(w, h, oldw, oldh)
        } catch (ignored: IllegalArgumentException) {
            // 见类注释:framework 焦点失效竞态,跳过这一次焦点滚动修正
        }
    }

    /** 焦点 view 的 parent 链已断开时清掉它,避免 framework 拿它换算坐标。 */
    private fun dropStaleFocus() {
        val focused = findFocus() ?: return
        if (focused === this) return
        var node: View? = focused
        while (node != null) {
            if (node === this) return // 仍在本视图树内,是合法焦点
            node = node.parent as? View
        }
        focused.clearFocus()
    }
}
