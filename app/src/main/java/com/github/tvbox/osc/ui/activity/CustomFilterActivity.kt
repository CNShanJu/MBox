package com.github.tvbox.osc.ui.activity

import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.github.tvbox.osc.R
import com.github.tvbox.osc.base.BaseVbActivity
import com.github.tvbox.osc.databinding.ActivityCustomFilterBinding
import com.github.tvbox.osc.player.api.PlayConfig
import com.github.tvbox.osc.ui.adapter.CustomFilterAdapter
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter
import com.github.tvbox.osc.ui.dialog.AttachActionDialog
import com.github.tvbox.osc.ui.dialog.ConfirmDialog
import com.github.tvbox.osc.ui.dialog.CustomFilterEditDialog
import com.github.tvbox.osc.ui.dialog.DialogCoordinator
import com.github.tvbox.osc.ui.dialog.ImportRuleUrlDialog
import com.github.tvbox.osc.ui.dialog.LoadingDialog
import com.github.tvbox.osc.ui.dialog.SelectDialog
import com.github.tvbox.osc.ui.dialog.TextTipDialog
import com.github.tvbox.osc.ui.kit.SelectActionBar
import com.github.tvbox.osc.util.AppBubble
import com.github.tvbox.osc.util.FastClickCheckUtil
import com.github.tvbox.osc.util.purify.PurifyRuleFile
import com.github.tvbox.osc.util.purify.PurifyTransferCoordinator

/**
 * 自定义过滤片段管理。
 *
 * <p>标题栏只有「说明 / 添加」：点 + 打开新增弹窗，「导入」入口在弹窗标题行里；导出走长按「多选」。
 * 多选态（公共组件 [SelectActionBar]）底部一条操作栏：全选 / 导出 / 删除 / 取消，标题改成「已选 N 项」。
 * 规则变更即时写入 PlayConfig；SAF 读写与统计在 [PurifyTransferCoordinator] 里，页面只绑视图与生命周期。
 * 局域网传输不在此页，统一走「设置 → 局域网服务」的类别勾选。
 */
class CustomFilterActivity : BaseVbActivity<ActivityCustomFilterBinding>() {

    private companion object {
        private const val TITLE = "自定义过滤"

        /** 标题栏「说明」的统一文案：页面与弹窗都不常驻说明，用法的详细口径收在这里，与编辑弹窗的匹配方式同名。 */
        val TIP = """
            支持三种匹配方式，命中的分片会从 HLS 清单移除：
            · 关键词：分片地址里包含这段文字就命中（不区分大小写）；以 regex: 开头则按正则匹配分片路径，如 regex:ad\d+\.ts$
            · 域名：只比地址的域名，同一域名及其子域名命中；忽略路径与 ? 后的参数
            · 分片：只比地址的路径部分，忽略域名和 ? 后的参数，按路径结尾匹配；同一片段换域名、换签名都能命中

            播放时切到「自定义过滤」，控制栏右侧锁定键上方会出现「标记广告」键：按当前播放位置解析出可选规则，可切换三种方式、也可以改，点「标记」即加入列表。

            仅「自定义过滤」档生效；最多 50 条、每条 128 字。加密、fMP4、多码率等结构的清单会跳过过滤，避免删错分片。

            长按规则可多选，批量导出或删除。规则随「设置 → 数据备份还原」一起保存；局域网传输请到「设置 → 局域网服务」按类别勾选。
        """.trimIndent()
    }

    private val adapter = CustomFilterAdapter()
    private var busy = false
    private var progress: LoadingDialog? = null

    /** 多选态点「导出」时勾选的规则：拉起文件选择器前就退出多选，先把要导出的内容定下来 */
    private var pendingExport: List<String>? = null

    private lateinit var selectAllAction: TextView
    private lateinit var exportAction: TextView
    private lateinit var deleteAction: TextView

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
        val rules = pendingExport
        pendingExport = null
        if (uri == null || rules.isNullOrEmpty()) return@registerForActivityResult
        busy = true
        transferCoordinator.exportTo(uri, rules)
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

        // 标题栏「添加」:新增弹窗,弹窗标题行里带「导入」入口
        mBinding.ivAdd.setOnClickListener { view: View? ->
            FastClickCheckUtil.check(view)
            showEditor(null)
        }
        mBinding.ivUseTip.setOnClickListener { view: View? ->
            FastClickCheckUtil.check(view)
            if (isFinishing || isDestroyed) return@setOnClickListener
            TextTipDialog(this, "自定义过滤片段", TIP).show()
        }
        mBinding.btnRestoreDefaults.setOnClickListener { view: View? ->
            FastClickCheckUtil.check(view)
            restoreDefaultRules()
        }
        mBinding.btnSwitchCustom.setOnClickListener { view: View? ->
            FastClickCheckUtil.check(view)
            PlayConfig.setVideoPurifyMode(PlayConfig.VIDEO_PURIFY_CUSTOM)
            renderMode()
            AppBubble.toast("已切换为自定义过滤，下次起播生效")
        }

        adapter.setOnItemClickListener { _, _, position ->
            val value = adapter.data.getOrNull(position) ?: return@setOnItemClickListener
            if (adapter.inSelectMode()) {
                // 多选态:点条目 = 勾选/取消
                adapter.toggleSelection(value)
                return@setOnItemClickListener
            }
            showEditor(value)
        }
        adapter.setOnItemChildClickListener { _, view, position ->
            if (adapter.inSelectMode()) return@setOnItemChildClickListener
            val value = adapter.data.getOrNull(position) ?: return@setOnItemChildClickListener
            when (view.id) {
                R.id.tv_edit -> showEditor(value)
                R.id.tv_delete -> confirmDelete(value)
            }
        }
        adapter.setOnItemLongClickListener { _, view, position ->
            val value = adapter.data.getOrNull(position) ?: return@setOnItemLongClickListener true
            if (adapter.inSelectMode()) return@setOnItemLongClickListener true //多选态不弹长按菜单
            AttachActionDialog.show(
                view.findViewById(R.id.tv_fragment),
                arrayOf("编辑", "多选"),
                intArrayOf(AttachActionDialog.NORMAL, AttachActionDialog.NORMAL)
            ) { index ->
                if (index == 0) showEditor(value) else enterSelectMode()
            }
            true
        }
        setupSelectActionBar()
        render()
    }

    override fun onResume() {
        super.onResume()
        // 后台结束的传输已收加载框；没有加载框说明没有进行中的动作,解除按钮锁
        if (progress?.isShow != true) busy = false
        render()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (adapter.inSelectMode()) { //多选态:返回键先退出多选(不删)
            exitSelectMode()
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    // ------------------------------------------------------------------
    // 渲染
    // ------------------------------------------------------------------

    private fun render() {
        val fragments = PlayConfig.getVideoPurifyCustomFragments()
        adapter.submit(fragments)
        val empty = fragments.isEmpty()
        mBinding.llEmpty.visibility = if (empty) View.VISIBLE else View.GONE
        if (empty) {
            // 通用空态视图(其他页面也在用)在本页换成可操作的文案,别只说"暂无数据"
            mBinding.empty.tvEmptyText.text = "暂无过滤片段\n点右上角 + 添加或导入"
        }
        if (empty && adapter.inSelectMode()) exitSelectMode()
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

    // ------------------------------------------------------------------
    // 新增 / 编辑 / 导入
    // ------------------------------------------------------------------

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
            },
            onConfirm = { value ->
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
            },
            // 「导入」入口只在新增弹窗里给:点它先关弹窗,再由用户选来源(线上规则 / 本地文件)
            onImport = if (initial == null) ({ pickImportSource() }) else null
        )).show()
    }

    /**
     * 把出厂内置规则整份并回列表(已有的跳过):内置规则只在首次/升级时自动并入一次,
     * 删光后不会因为覆盖安装而回来(安装保留应用数据,"已并入"的标记也还在),靠这个入口找回。
     */
    private fun restoreDefaultRules() {
        val outcome = PlayConfig.restoreVideoPurifyDefaultFragments()
        render()
        AppBubble.toast(if (outcome.added > 0) "已恢复 ${outcome.added} 条内置规则" else "内置规则都在列表里")
    }

    /**
     * 导入第一步:先让用户选来源。两种来源区别只在"规则从哪来"，
     * 支持的文件格式完全一样(txt 每行一条 / json)，所以用动作列表而不是带说明的长卡片。
     */
    private fun pickImportSource() {
        if (busy) {
            AppBubble.toast("正在处理上一个操作，请稍候")
            return
        }
        val dialog = SelectDialog<String>(this)
        dialog.setTip("导入规则")
        dialog.setAdapter(object : SelectDialogAdapter.SelectDialogInterface<String> {
            override fun click(value: String?, pos: Int) {
                dialog.dismiss()
                if (pos == 0) {
                    pickOnlineRule()
                } else {
                    pickRuleFile()
                }
            }

            override fun getDisplay(val_: String?): CharSequence = val_.orEmpty()
        }, SelectDialogAdapter.stringDiff, listOf("从网址导入", "从本地文件导入"), -1)
        DialogCoordinator.centerInHostView(this, dialog).show()
    }

    /** 导入第二步(线上规则):收地址 → 交给 coordinator 下载、解析、合并。 */
    private fun pickOnlineRule() {
        DialogCoordinator.center(this, ImportRuleUrlDialog(this) { url ->
            transferCoordinator.importFromUrl(url)
        }).show()
    }

    private fun pickRuleFile() {
        if (busy) {
            AppBubble.toast("正在处理上一个操作，请稍候")
            return
        }
        runCatching {
            openRuleFile.launch(arrayOf(
                PurifyRuleFile.JSON_MIME, "text/plain", "text/*", "application/octet-stream"))
        }.onFailure { AppBubble.toast("没有可用的文件选择入口，无法导入") }
    }

    // ------------------------------------------------------------------
    // 删除:单条(行内按钮) / 多选勾选的
    // ------------------------------------------------------------------

    private fun confirmDelete(value: String) {
        ConfirmDialog.showDanger(this, "删除过滤片段", "确定删除「$value」吗？", "删除") {
            val current = PlayConfig.getVideoPurifyCustomFragments().toMutableList()
            current.remove(value)
            PlayConfig.setVideoPurifyCustomFragments(current)
            render()
            AppBubble.toast("已删除")
        }
    }

    private fun confirmDeleteSelection() {
        val targets = adapter.selection()
        if (targets.isEmpty()) {
            AppBubble.toast("请先勾选要删除的规则")
            return
        }
        ConfirmDialog.showDanger(
            this, "删除过滤片段",
            "确定删除所选的 ${targets.size} 条规则吗？", "删除"
        ) {
            val current = PlayConfig.getVideoPurifyCustomFragments().toMutableList()
            current.removeAll(targets.toSet())
            PlayConfig.setVideoPurifyCustomFragments(current)
            exitSelectMode()
            render()
            AppBubble.toast("已删除 ${targets.size} 条规则")
        }
    }

    // ------------------------------------------------------------------
    // 长按 →「多选」:批量导出 / 删除
    // ------------------------------------------------------------------

    /**
     * 底部多选操作栏:全选(已全选时变「全不选」)/ 导出 / 删除 / 取消,四个等宽动作键。
     * 键色/背景全部由组件按主题取(普通键=文字主色、危险键=text_danger),页面不自己 setTextColor。
     */
    private fun setupSelectActionBar() {
        selectAllAction = mBinding.selectActionBar.addAction("全选", SelectActionBar.Kind.NORMAL) { view: View? ->
            FastClickCheckUtil.check(view)
            adapter.setSelectAll(!adapter.isAllSelected)
        }
        exportAction = mBinding.selectActionBar.addAction("导出", SelectActionBar.Kind.NORMAL) { view: View? ->
            FastClickCheckUtil.check(view)
            exportSelection()
        }
        deleteAction = mBinding.selectActionBar.addAction("删除", SelectActionBar.Kind.DANGER) { view: View? ->
            FastClickCheckUtil.check(view)
            confirmDeleteSelection()
        }
        mBinding.selectActionBar.addAction("取消", SelectActionBar.Kind.NORMAL) { view: View? ->
            FastClickCheckUtil.check(view)
            exitSelectMode()
        }
        // 勾选数变化 → 标题「已选 N 项」+ 导出/删除键的可用态(颜色由组件按 Kind 决定)
        adapter.onSelectCountListener = { count -> renderSelectState(count) }
        renderSelectState(0)
    }

    private fun renderSelectState(count: Int) {
        val selecting = adapter.inSelectMode()
        mBinding.titleBar.setTitle(if (selecting) "已选 $count 项" else TITLE)
        // 多选态标题栏只留返回键:添加与说明在勾选时没有意义
        mBinding.ivAdd.visibility = if (selecting) View.GONE else View.VISIBLE
        mBinding.ivUseTip.visibility = if (selecting) View.GONE else View.VISIBLE
        mBinding.selectActionBar.setActionEnabled(exportAction, selecting && count > 0)
        mBinding.selectActionBar.setActionEnabled(deleteAction, selecting && count > 0)
        selectAllAction.text = if (adapter.isAllSelected) "全不选" else "全选"
    }

    private fun enterSelectMode() {
        mBinding.selectActionBar.visibility = View.VISIBLE
        adapter.setSelectMode(true)
    }

    /** 退出多选态(取消 / 删完 / 返回键 / 列表删空) */
    private fun exitSelectMode() {
        adapter.setSelectMode(false)
        mBinding.selectActionBar.visibility = View.GONE
    }

    private fun exportSelection() {
        val rules = adapter.selection()
        if (rules.isEmpty()) {
            AppBubble.toast("请先勾选要导出的规则")
            return
        }
        pendingExport = rules
        // 文件选择器盖在本页上面,回来就是普通态;要导出的内容已在 pendingExport 里
        exitSelectMode()
        runCatching { createRuleFile.launch(PurifyRuleFile.defaultFileName()) }
            .onFailure {
                pendingExport = null
                AppBubble.toast("没有可用的文件保存入口，无法导出")
            }
    }
}
