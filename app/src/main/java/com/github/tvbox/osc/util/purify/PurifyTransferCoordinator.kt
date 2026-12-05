package com.github.tvbox.osc.util.purify

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.github.tvbox.osc.log.Category
import com.github.tvbox.osc.log.LogStore
import com.github.tvbox.osc.player.api.PlayConfig
import com.github.tvbox.osc.player.api.PurifyMergeResult
import com.github.tvbox.osc.util.HCallBack
import com.github.tvbox.osc.util.HeavyTaskUtil
import com.github.tvbox.osc.util.HttpClient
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

    private companion object {
        const val IMPORT_TAG = "purify-rule-import"
    }

    /**
     * 导出规则到用户选定的文件（SAF CreateDocument 的 Uri）。
     * [rules] 默认导出全部；多选态导出时传勾选的那几条，顺序与列表一致。
     */
    fun exportTo(uri: Uri, rules: List<String> = PlayConfig.getVideoPurifyCustomFragments()) {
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
            var text: String? = null
            var readError: String? = null
            try {
                text = appContext.contentResolver.openInputStream(uri)?.use { input ->
                    String(PurifyRuleFile.readBounded(input), StandardCharsets.UTF_8)
                } ?: throw IOException("无法读取所选文件")
            } catch (failure: Throwable) {
                readError = messageOf(failure)
                LogStore.fail(Category.SYSTEM, "过滤片段: 导入失败 (${failure.javaClass.simpleName})")
            }
            val content = text
            if (content == null) {
                val reason = readError
                main.post {
                    host.dismissLoading()
                    if (host.isPageActive()) host.showToast("导入失败：$reason")
                }
                return@execute
            }
            applyText(content, "文件")
        }
    }

    /**
     * 从线上地址（http/https）拉取规则并合并导入；支持纯文本（每行一条）与 JSON。
     *
     * <p>下载在 HttpClient 的主线程回调里只做长度检查，解析与合并仍丢进后台线程，
     * 避免大文件解析卡住界面。
     */
    fun importFromUrl(url: String) {
        host.showLoading("正在获取线上规则…")
        HttpClient.get(url, IMPORT_TAG, object : HCallBack {
            override fun onSuccess(content: String) {
                if (content.isBlank()) {
                    main.post {
                        host.dismissLoading()
                        if (host.isPageActive()) host.showToast("线上规则是空的")
                    }
                    return
                }
                // 与本地文件同一个上限，避免有人拿一个几 MB 的全网广告库来撞
                if (content.length > PurifyRuleFile.MAX_BYTES) {
                    main.post {
                        host.dismissLoading()
                        if (host.isPageActive()) {
                            host.showToast("规则文件超过 ${PurifyRuleFile.MAX_BYTES / 1024} KB，未导入")
                        }
                    }
                    return
                }
                HeavyTaskUtil.getBigTaskExecutorService().execute { applyText(content, "线上规则") }
            }

            override fun onError(e: Throwable) {
                val reason = messageOf(e)
                LogStore.fail(Category.SYSTEM, "过滤片段: 线上规则获取失败 (${e.javaClass.simpleName})")
                main.post {
                    host.dismissLoading()
                    if (host.isPageActive()) host.showToast("获取失败：$reason")
                }
            }
        })
    }

    /** 解析并合并一段规则文本（后台线程调用；结果统一切回主线程反馈）。 */
    private fun applyText(text: String, source: String) {
        var parsed: PurifyRuleFile.ParseResult? = null
        var merged: PurifyMergeResult? = null
        var error: String? = null
        try {
            val result = PurifyRuleFile.parse(text)
            if (result.rules.isEmpty()) {
                error = emptyReason(result)
            } else {
                parsed = result
                val outcome = PlayConfig.mergeVideoPurifyCustomFragments(result.rules)
                merged = outcome
                LogStore.log(Category.SYSTEM,
                    "过滤片段: $source 导入 新增${outcome.added} 已存在${outcome.duplicated} 超限${outcome.overflow}")
            }
        } catch (failure: Throwable) {
            error = messageOf(failure)
            LogStore.fail(Category.SYSTEM, "过滤片段: $source 导入失败 (${failure.javaClass.simpleName})")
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
