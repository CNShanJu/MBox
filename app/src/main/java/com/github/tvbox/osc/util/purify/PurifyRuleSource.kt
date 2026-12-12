package com.github.tvbox.osc.util.purify

import java.util.Locale

/**
 * 线上规则地址的校验（纯函数，弹窗与单测共用）。
 *
 * <p>只接受 http/https：`file://` / `content://` 这类要走「本地文件」那条路，
 * 免得把本机私有路径当成"线上规则"去请求。
 */
object PurifyRuleSource {

    const val MAX_URL_LENGTH = 512

    /** 地址可用时返回 null，否则返回给用户看的原因（就地显示在输入框下方）。 */
    fun urlError(raw: String?): String? {
        val url = raw?.trim().orEmpty()
        if (url.isEmpty()) return "请输入规则文件地址"
        if (url.length > MAX_URL_LENGTH) return "地址过长（最多 $MAX_URL_LENGTH 字）"
        val lower = url.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return "地址要以 http:// 或 https:// 开头"
        }
        if (url.any { it.isWhitespace() }) return "地址里不能有空格"
        return null
    }
}
