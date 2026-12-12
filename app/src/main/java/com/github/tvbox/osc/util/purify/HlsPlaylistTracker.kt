package com.github.tvbox.osc.util.purify

/**
 * 记录「播放器此刻实际在播的那份 HLS 清单」，供播放中「标记广告」按进度找到当前分片。
 *
 * 净化链路在 [com.github.tvbox.osc.util.M3u8Purifier.removeCustomFragments] 之后才产出这份清单
 * （净化成功 = 净化后的；净化未生效 = 只补全绝对地址的原清单），两份的分片顺序都与播放进度一致。
 * 按播放代数（generation）对账：换集/重播后代数变化，旧清单自动失效，不需要谁记得来清。
 * 进程内只留最近一份，清单文本通常几十 KB 以内。
 */
object HlsPlaylistTracker {

    class Entry(val generation: Long, val content: String, val purifyApplied: Boolean)

    @Volatile
    private var entry: Entry? = null

    /** 记录本次播放实际交给内核的清单；[content] 为 null 表示这一轮没有可标记的清单。 */
    @JvmStatic
    fun record(generation: Long, content: String?, purifyApplied: Boolean) {
        entry = content?.let { Entry(generation, it, purifyApplied) }
    }

    /** 取当前代数的清单；对不上（已换集/重播/非 HLS）返回 null。 */
    @JvmStatic
    fun get(generation: Long): Entry? = entry?.takeIf { it.generation == generation }

    @JvmStatic
    fun clear() {
        entry = null
    }
}
