package com.github.tvbox.osc.ui.activity

import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.github.tvbox.osc.R
import com.github.tvbox.osc.base.BaseVbActivity
import com.github.tvbox.osc.databinding.ActivityCustomFilterBinding
import com.github.tvbox.osc.player.api.PlayConfig
import com.github.tvbox.osc.ui.adapter.CustomFilterAdapter
import com.github.tvbox.osc.ui.dialog.AttachActionDialog
import com.github.tvbox.osc.ui.dialog.ConfirmDialog
import com.github.tvbox.osc.ui.dialog.CustomFilterEditDialog
import com.github.tvbox.osc.ui.dialog.DialogCoordinator
import com.github.tvbox.osc.ui.dialog.LoadingDialog
import com.github.tvbox.osc.ui.dialog.TextTipDialog
import com.github.tvbox.osc.util.AppBubble
import com.github.tvbox.osc.util.FastClickCheckUtil
import com.github.tvbox.osc.util.purify.PurifyRuleFile
import com.github.tvbox.osc.util.purify.PurifyTransferCoordinator

/**
 * 自定义过滤片段管理：新增 / 编辑 / 删除 / 导入 / 导出。
 *
 * <p>规则变更即时写入 PlayConfig；说明收在标题栏「说明」图标里，导入导出走系统文件选择器（SAF），
 * 读写与统计在 [PurifyTransferCoordinator] 里，页面只绑视图与生命周期。
 * 局域网传输不在此页，统一走「设置 → 局域网服务」的类别勾选。
 */
class CustomFilterActivity : BaseVbActivity<ActivityCustomFilterBinding>() {

    private companion object {
        /** 标题栏「说明」的统一文案：页面不再常驻大段说明，保持列表空间。 */
        val TIP = """
            支持三种规则，命中的分片会从 HLS 清单移除：
            · 关键词：匹配分片地址中的任意文字（不区分大小写）
            · 精准地址：只按地址路径匹配，忽略域名和 ? 后的参数；同一片段换域名、换签名也能命中
            · EXTINF：匹配分片自己的 #EXTINF 标题行（如 #EXTINF:5,广告 中的「广告」）

            仅「自定义过滤」档生效；最多 50 条、每条 128 字。加密、fMP4、多码率等结构的清单会跳过过滤，避免删错分片。

            规则随「设置 → 数据备份还原」一起保存；也可用右上角导入/导出单独留存。局域网传输请到「设置 → 局域网服务」按类别勾选。
        """.trimIndent()
    }

    private val adapter = CustomFilterAdapter()
    private var busy = false
    private var progress: LoadingDialog? = null

    private val transferHost = object : PurifyTransferCoordinator.Host {
        override fun isPageActive(): Boolean = !isFinishing && !isDestroyed &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

        override fun showLoading(hint: String) {
            if (isFinishing || isDestroyed) return
            val dialog = progress ?: run {
                val created = DialogCoordinator.loading(this@CustomFilterActivity) as LoadingDialog
                progress = created
                created
            }
            dialog.setHint(hint)
            if (!dialog.isShow) dialog.show()
        }

        override fun dismissLoading() {
            busy = false
            if (isFinishing || isDestroyed) return
            progress?.let { dialog ->
                try {
                    if (dialog.isShow) dialog.dismiss()
                } catch (ignored: Throwable) {
                    // 页面已不可见时 XPopup 可能已自行回收,这里不再追着关
                }
            }
        }

        override fun showToast(message: String) = AppBubble.toast(message)

        override fun showDetail(title: String, message: String) {
            if (isFinishing || isDestroyed) return
            TextTipDialog(this@CustomFilterActivity, title, message).show()
        }

        override fun onRulesChanged() = render()
    }

    private val transferCoordinator by lazy {
        PurifyTransferCoordinator(this, transferHost)
    }

    private val createRuleFile = registerForActivityResult(
        ActivityResultContracts.CreateDocument(PurifyRuleFile.JSON_MIME)
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        busy = true
        transferCoordinator.exportTo(uri)
    }

    private val openRuleFile = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        busy = true
        transferCoordinator.importFrom(uri)
    }

    override fun init() {
        // 出厂默认片段只在第一次进入本页时并入列表,之后与用户自己新增的条目等价
        PlayConfig.seedVideoPurifyDefaultFragmentsOnce()
        mBinding.titleBar.setOnBackClickListener { onBackPressed() }
        mBinding.rvFragments.layoutManager = LinearLayoutManager(this)
        mBinding.rvFragments.adapter = adapter

        mBinding.btnAdd.setOnClickListener { view: View? ->
            FastClickCheckUtil.check(view)
            showEditor(null)
        }
        mBinding.ivUseTip.setOnClickListener { view: View? ->
            FastClickCheckUtil.check(view)
            if (isFinishing || isDestroyed) return@setOnClickListener
            TextTipDialog(this, "自定义过滤片段", TIP).show()
        }
        mBinding.ivImportRule.setOnClickListener { view: View? ->
            FastClickCheckUtil.check(view)
            if (busy) return@setOnClickListener
            runCatching {
                openRuleFile.launch(arrayOf(
                    PurifyRuleFile.JSON_MIME, "text/plain", "text/*", "application/octet-stream"))
            }.onFailure { AppBubble.toast("没有可用的文件选择入口，无法导入") }
        }
        mBinding.ivExportRule.setOnClickListener { view: View? ->
            FastClickCheckUtil.check(view)
            if (busy) return@setOnClickListener
            if (PlayConfig.getVideoPurifyCustomFragments().isEmpty()) {
                AppBubble.toast("暂无可导出的规则")
                return@setOnClickListener
            }
            runCatching { createRuleFile.launch(PurifyRuleFile.defaultFileName()) }
                .onFailure { AppBubble.toast("没有可用的文件保存入口，无法导出") }
        }
        mBinding.btnSwitchCustom.setOnClickListener { view: View? ->
            FastClickCheckUtil.check(view)
            PlayConfig.setVideoPurifyMode(PlayConfig.VIDEO_PURIFY_CUSTOM)
            renderMode()
            AppBubble.toast("已切换为自定义过滤，下次起播生效")
        }
        adapter.setOnItemClickListener { _, _, position ->
            adapter.data.getOrNull(position)?.let { showEditor(it) }
        }
        adapter.setOnItemChildClickListener { _, view, position ->
            val value = adapter.data.getOrNull(position) ?: return@setOnItemChildClickListener
            when (view.id) {
                R.id.tv_edit -> showEditor(value)
                R.id.tv_delete -> confirmDelete(value)
            }
        }
        adapter.setOnItemLongClickListener { _, view, position ->
            val value = adapter.data.getOrNull(position) ?: return@setOnItemLongClickListener true
            AttachActionDialog.show(
                view.findViewById(R.id.tv_fragment),
                arrayOf("编辑", "删除"),
                intArrayOf(AttachActionDialog.NORMAL, AttachActionDialog.DANGER)
            ) { index ->
                if (index == 0) showEditor(value) else confirmDelete(value)
            }
            true
        }
        render()
    }

    override fun onResume() {
        super.onResume()
        // 后台结束的传输已收加载框；没有加载框说明没有进行中的动作,解除按钮锁
        if (progress?.isShow != true) busy = false
        render()
    }

    private fun render() {
        val fragments = PlayConfig.getVideoPurifyCustomFragments()
        adapter.setNewData(fragments)
        mBinding.tvEmpty.visibility = if (fragments.isEmpty()) View.VISIBLE else View.GONE
        renderMode()
    }

    /** 档位不是「自定义过滤」时规则不生效，必须在本页直接提示并给出切换入口。 */
    private fun renderMode() {
        val mode = PlayConfig.getVideoPurifyMode()
        if (mode == PlayConfig.VIDEO_PURIFY_CUSTOM) {
            mBinding.llModeHint.visibility = View.GONE
            return
        }
        val name = when (mode) {
            PlayConfig.VIDEO_PURIFY_OFF -> "关闭"
            PlayConfig.VIDEO_PURIFY_FILTER -> "过滤"
            else -> "自定义过滤"
        }
        mBinding.llModeHint.visibility = View.VISIBLE
        mBinding.tvModeHint.text = "当前档位：$name，本页规则暂不生效"
    }

    private fun showEditor(initial: String?) {
        DialogCoordinator.center(this, CustomFilterEditDialog(
            this,
            initial,
            validate = { value ->
                val current = PlayConfig.getVideoPurifyCustomFragments()
                val others = if (initial == null) current else current.filter { it != initial }
                val maxRules = PlayConfig.getVideoPurifyMaxRules()
                // 存储层对第 51 条是静默丢弃的,新增前先在这里拦住,否则提示"已新增"却没写进去
                if (initial == null && current.size >= maxRules) {
                    "最多 $maxRules 条，请先删除不需要的规则"
                } else if (others.any { it.equals(value, ignoreCase = true) }) {
                    "与已有规则重复"
                } else {
                    null
                }
            }
        ) { value ->
            val current = PlayConfig.getVideoPurifyCustomFragments().toMutableList()
            val index = if (initial == null) -1 else current.indexOf(initial)
            if (index >= 0) {
                current[index] = value
            } else {
                current.add(value)
            }
            PlayConfig.setVideoPurifyCustomFragments(current)
            render()
            AppBubble.toast(if (initial == null) "已新增过滤片段" else "已保存")
        }).show()
    }

    private fun confirmDelete(value: String) {
        ConfirmDialog.showDanger(this, "删除过滤片段", "确定删除「$value」吗？", "删除") {
            val current = PlayConfig.getVideoPurifyCustomFragments().toMutableList()
            current.remove(value)
            PlayConfig.setVideoPurifyCustomFragments(current)
            render()
            AppBubble.toast("已删除")
        }
    }
}
