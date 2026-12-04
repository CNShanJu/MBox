package com.github.tvbox.osc.util.purify

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.github.tvbox.osc.log.Category
import com.github.tvbox.osc.log.LogStore
import com.github.tvbox.osc.player.api.PlayConfig
import com.github.tvbox.osc.player.api.PurifyMergeResult
import com.github.tvbox.osc.util.HeavyTaskUtil
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * 过滤规则文件的导入/导出编排：SAF Uri 读写、后台执行、结果统计与前台反馈。
 *
 * <p>UI 只负责拉起系统文件选择器并把 Uri 交进来；这里不碰布局，也不直读配置存储
 * （规则读写一律经 {@link PlayConfig} 门面）。
 */
class PurifyTransferCoordinator(
    context: Context,
    private val host: Host
) {

    interface Host {
        fun isPageActive(): Boolean
        fun showLoading(hint: String)
        fun dismissLoading()
        fun showToast(message: String)
        fun showDetail(title: String, message: String)
        fun onRulesChanged()
    }

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    /** 导出当前规则到用户选定的文件（SAF CreateDocument 的 Uri）。 */
    fun exportTo(uri: Uri) {
        val rules = PlayConfig.getVideoPurifyCustomFragments()
        if (rules.isEmpty()) {
            host.showToast("暂无可导出的规则")
            return
        }
        host.showLoading("正在导出 ${rules.size} 条规则…")
        HeavyTaskUtil.getBigTaskExecutorService().execute {
            var error: String? = null
            try {
                val bytes = PurifyRuleFile.toJsonText(rules).toByteArray(StandardCharsets.UTF_8)
                val output = appContext.contentResolver.openOutputStream(uri)
                    ?: throw IOException("无法写入所选文件")
                output.use { it.write(bytes) }
                LogStore.log(Category.SYSTEM, "过滤片段: 导出 ${rules.size} 条")
            } catch (failure: Throwable) {
                error = messageOf(failure)
                LogStore.fail(Category.SYSTEM, "过滤片段: 导出失败 (${failure.javaClass.simpleName})")
            }
            main.post {
                // 先收加载框再判页面状态：页面在后台时也要把遮罩收掉,避免回前台一直转圈
                host.dismissLoading()
                if (!host.isPageActive()) return@post
                if (error == null) host.showToast("已导出 ${rules.size} 条规则")
                else host.showToast("导出失败：$error")
            }
        }
    }

    /** 从用户选定的文件合并导入规则（SAF OpenDocument 的 Uri）。 */
    fun importFrom(uri: Uri) {
        host.showLoading("正在读取规则文件…")
        HeavyTaskUtil.getBigTaskExecutorService().execute {
            var parsed: PurifyRuleFile.ParseResult? = null
            var merged: PurifyMergeResult? = null
            var error: String? = null
            try {
                val text = appContext.contentResolver.openInputStream(uri)?.use { input ->
                    String(PurifyRuleFile.readBounded(input), StandardCharsets.UTF_8)
                } ?: throw IOException("无法读取所选文件")
                val result = PurifyRuleFile.parse(text)
                if (result.rules.isEmpty()) {
                    error = emptyReason(result)
                } else {
                    parsed = result
                    val outcome = PlayConfig.mergeVideoPurifyCustomFragments(result.rules)
                    merged = outcome
                    LogStore.log(Category.SYSTEM,
                        "过滤片段: 导入 新增${outcome.added} 已存在${outcome.duplicated} 超限${outcome.overflow}")
                }
            } catch (failure: Throwable) {
                error = messageOf(failure)
                LogStore.fail(Category.SYSTEM, "过滤片段: 导入失败 (${failure.javaClass.simpleName})")
            }
            main.post {
                host.dismissLoading()
                if (!host.isPageActive()) return@post
                val problem = error
                if (problem != null) {
                    host.showToast("导入失败：$problem")
                    return@post
                }
                val result = parsed ?: return@post
                val outcome = merged ?: return@post
                host.onRulesChanged()
                host.showToast(summary(result, outcome))
                detail(result, outcome)?.let { host.showDetail("导入结果", it) }
            }
        }
    }

    private fun summary(result: PurifyRuleFile.ParseResult, outcome: PurifyMergeResult): String {
        val parts = ArrayList<String>()
        parts.add("新增 ${outcome.added} 条")
        if (outcome.duplicated > 0) parts.add("已存在 ${outcome.duplicated} 条")
        if (outcome.overflow > 0) parts.add("超出上限 ${outcome.overflow} 条")
        if (result.duplicate > 0) parts.add("文件内重复 ${result.duplicate} 条")
        if (result.tooLong > 0) parts.add("超长忽略 ${result.tooLong} 条")
        if (result.invalid > 0) parts.add("格式无效 ${result.invalid} 条")
        return "导入完成：" + parts.joinToString("，")
    }

    /** 有忽略项时给一份可读的原因说明；全部成功返回 null（不额外打扰）。 */
    private fun detail(result: PurifyRuleFile.ParseResult, outcome: PurifyMergeResult): String? {
        val maxRules = PlayConfig.getVideoPurifyMaxRules()
        val maxLength = PlayConfig.getVideoPurifyMaxRuleLength()
        val lines = ArrayList<String>()
        if (result.tooLong > 0) lines.add("· 超过 $maxLength 字、已忽略：${result.tooLong} 条")
        if (result.invalid > 0) lines.add("· 格式无效（非字符串或含换行）：${result.invalid} 条")
        if (outcome.overflow > 0) {
            lines.add("· 总数已达 $maxRules 条、未写入：${outcome.overflow} 条")
        }
        if (lines.isEmpty()) return null
        return buildString {
            append("新增 ").append(outcome.added).append(" 条，已存在 ")
            append(outcome.duplicated).append(" 条。\n\n以下内容未导入：\n")
            append(lines.joinToString("\n"))
            append("\n\n规则上限为 ").append(maxRules).append(" 条、每条 ").append(maxLength)
            append(" 字；可先在列表中删除不需要的条目再重试。")
        }
    }

    private fun emptyReason(result: PurifyRuleFile.ParseResult): String {
        val reasons = ArrayList<String>()
        if (result.tooLong > 0) reasons.add("超长 ${result.tooLong} 条")
        if (result.invalid > 0) reasons.add("格式无效 ${result.invalid} 条")
        if (result.duplicate > 0) reasons.add("重复 ${result.duplicate} 条")
        return if (reasons.isEmpty()) "文件里没有规则"
        else "文件里没有可用规则（" + reasons.joinToString("，") + "）"
    }

    private fun messageOf(failure: Throwable): String =
        failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
}
