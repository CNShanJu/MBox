package com.github.tvbox.osc.config

import java.util.LinkedHashSet

/**
 * 广告过滤的共享配置(播放与下载共用)。
 *
 * <p>自定义过滤规则有三种匹配方式，命中任一分片都会把它从 HLS 清单剔除：
 * <ul>
 *   <li>关键词(无前缀)：分片 URL 的子串匹配；以 {@code regex:} 开头则按正则匹配分片路径
 *       （界面同属「关键词」一档），用于 {@code \d{2}s\.ts$} 这类按时长命名的广告切片；</li>
 *   <li>域名({@code domain:} 前缀)：只按 URL 的 host 匹配，含子域名，忽略路径与 query；</li>
 *   <li>分片({@code path:} 前缀)：只按 URL 的 path 匹配，忽略域名与 query 参数，
 *       同一个片段换域名/换签名都命中。前缀常量见 M3u8Purifier.PATH_RULE_PREFIX。</li>
 * </ul>
 * 存量 {@code extinf:}（分片标题）规则继续按分片自己的 {@code #EXTINF:...} 行匹配，
 * 但界面已并入「分片」一档，不再单独提供。前缀常量见 M3u8Purifier.EXTINF_RULE_PREFIX。
 * 内置出厂规则统一维护在 `assets/purify/defaults.txt`，格式与「导入纯文本」一致
 * (每行一条，`//` 开头为注释)，`[seed-vN]` 标记该节规则的出厂版本；升级时只把更高版本
 * 的节补进用户列表，用户手动删掉的旧条目不会复活。这里只负责「归一化 + 持久化」，
 * 不引用任何播放器/下载实现；纯匹配逻辑在 :common 的 M3u8Purifier。
 */
object PurifyConfig {
    /** 模式键与 PlayConfig 共用，下载侧据此判断是否启用自定义过滤。 */
    const val KEY_VIDEO_PURIFY_MODE = "video_purify_mode"
    const val KEY_CUSTOM_FRAGMENTS = "video_purify_custom_fragments"

    /** 模式值 2 历史上是「增强过滤」，现改为「自定义过滤」；值保持不变以兼容存量配置与备份。 */
    const val VIDEO_PURIFY_CUSTOM = 2

    const val MAX_FRAGMENT_LENGTH = 128
    const val MAX_FRAGMENT_COUNT = 50

    /** 内置过滤规则文件(assets)；与「导入」的纯文本格式一致，可直接导入。 */
    private const val DEFAULT_FRAGMENTS_ASSET = "purify/defaults.txt"

    private const val KEY_DEFAULT_FRAGMENTS_SEEDED = "video_purify_defaults_seeded_v1"
    private const val KEY_DEFAULT_FRAGMENTS_SEED_VERSION = "video_purify_defaults_seed_version"

    private val SEED_SECTION = Regex("""\[seed-v(\d+)]""")

    @Volatile
    private var cachedSections: Map<Int, List<String>>? = null

    /** 内置片段（只读副本，测试/展示用；JVM 无 Context 时为空，单测直接解析文件）。 */
    @JvmStatic
    fun defaultFragments(): List<String> = builtInSections().values.flatten()

    /**
     * 首次使用或版本升级时把内置片段并入列表；之后完全交给用户编辑。
     * 已并入过旧版的用户只补文件中更高版本节的条目，用户删掉的历史条目不会被塞回。
     */
    @JvmStatic
    fun seedDefaultFragmentsOnce() {
        val sections = builtInSections()
        val latest = sections.keys.maxOrNull() ?: return
        val seeded = seededVersion()
        if (seeded >= latest) return
        val pending = sections.filterKeys { it > seeded }.values.flatten()
        if (pending.isEmpty()) return
        val current = customFragments()
        val merged = seedMerge(current, pending)
        // 先写列表、后写标记：列表写失败时下次还能补，不会出现"标记已置位但默认片段没进来"。
        if (merged.size > current.size) {
            PrefsDataStore.put(KEY_CUSTOM_FRAGMENTS, merged.joinToString("\n"))
        }
        PrefsDataStore.put(KEY_DEFAULT_FRAGMENTS_SEED_VERSION, latest)
        // 旧版只认这个布尔标记；保留它可安全回退到不识别版本键的旧包。
        PrefsDataStore.put(KEY_DEFAULT_FRAGMENTS_SEEDED, true)
    }

    /** 已并入的内置规则版本：没有版本键时按旧布尔标记视为 v1。 */
    private fun seededVersion(): Int {
        if (PrefsDataStore.contains(KEY_DEFAULT_FRAGMENTS_SEED_VERSION)) {
            return PrefsDataStore.getInt(KEY_DEFAULT_FRAGMENTS_SEED_VERSION, 0)
        }
        return if (PrefsDataStore.getBoolean(KEY_DEFAULT_FRAGMENTS_SEEDED, false)) 1 else 0
    }

    private fun builtInSections(): Map<Int, List<String>> {
        cachedSections?.let { return it }
        val context = PrefsDataStore.getAppContext() ?: return emptyMap()
        val text = runCatching {
            context.assets.open(DEFAULT_FRAGMENTS_ASSET)
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return emptyMap()
        val parsed = parseDefaultFragments(text)
        cachedSections = parsed
        return parsed
    }

    /**
     * 解析内置规则文件（纯函数，供单测）：`[seed-vN]` 分节，`//` 注释，空行忽略。
     * 节标记之前的条目忽略（文件必须显式声明所属版本）；节内去重、限长、限条数与读取口径一致。
     */
    @JvmStatic
    fun parseDefaultFragments(text: String): Map<Int, List<String>> {
        val sections = linkedMapOf<Int, MutableList<String>>()
        var current: MutableList<String>? = null
        for (raw in text.split('\n')) {
            val line = raw.trim().trimEnd('\r')
            if (line.isEmpty() || line.startsWith("//")) continue
            val header = SEED_SECTION.matchEntire(line)
            if (header != null) {
                current = sections.getOrPut(header.groupValues[1].toInt()) { mutableListOf() }
                continue
            }
            current?.add(line)
        }
        return sections.mapValues { (_, rules) -> normalize(rules) }
    }

    /**
     * 出厂片段合并规则（纯函数，供单测）：用户已有条目优先保留，默认片段只补空位。
     * 上限与 [customFragments] 读取时一致，避免"写 53 条、读 50 条"把用户规则挤掉。
     */
    @JvmStatic
    @JvmOverloads
    fun seedMerge(current: List<String>, pending: List<String> = defaultFragments()): List<String> =
        normalize(current + pending, MAX_FRAGMENT_COUNT)

    /** 配置门面读到的是已归一化的列表；大小写保留展示原样，匹配时统一转小写。 */
    @JvmStatic
    fun customFragments(): List<String> = normalize(split(PrefsDataStore.getString(KEY_CUSTOM_FRAGMENTS, "")))

    @JvmStatic
    fun setCustomFragments(fragments: Collection<String>?) {
        PrefsDataStore.put(KEY_CUSTOM_FRAGMENTS, normalize(fragments.orEmpty()).joinToString("\n"))
    }

    /** 下载侧不能依赖 :player，直接读同一份模式键。 */
    @JvmStatic
    fun isCustomMode(): Boolean =
        PrefsDataStore.getInt(KEY_VIDEO_PURIFY_MODE, -1) == VIDEO_PURIFY_CUSTOM

    /**
     * 去重(大小写不敏感)、去空行、限制条数。
     * 超长条目**整条跳过、不截断**，与 [merge] 同口径：截断后的 path 规则可能变成另一条路径，删错分片比不过滤更糟。
     * 超出 [limit] 的条目丢弃（手工新增的上限校验在界面做，见 CustomFilterActivity）。
     */
    @JvmStatic
    @JvmOverloads
    fun normalize(fragments: Collection<String>, limit: Int = MAX_FRAGMENT_COUNT): List<String> {
        val result = LinkedHashSet<String>()
        for (item in fragments) {
            val value = item.trim()
            if (value.isEmpty() || value.length > MAX_FRAGMENT_LENGTH) continue
            if (result.any { it.equals(value, ignoreCase = true) }) continue
            result.add(value)
            if (result.size >= limit) break
        }
        return result.toList()
    }

    /** 导入备份/读取旧格式：换行分隔，兼容 Windows 的 \r\n。 */
    @JvmStatic
    fun fromJoined(value: String?): List<String> =
        normalize(value?.split('\n')?.map { it.trimEnd('\r') } ?: emptyList())

    /**
     * 合并导入结果：merged = 合并后的完整列表，added = 本次新增，
     * duplicated = 与现有规则重复，overflow = 总量达到 [MAX_FRAGMENT_COUNT] 未写入。
     */
    data class MergeOutcome(
        val merged: List<String>,
        val added: Int,
        val duplicated: Int,
        val overflow: Int
    )

    /**
     * 把导入的规则并入现有列表（不落盘，由调用方决定）。
     *
     * <p>顺序稳定：现有规则在前、本次新增按导入顺序追加。超长条目直接跳过（不截断）——
     * 截断后的 path 规则可能变成另一条路径，删错分片比不过滤更糟。
     */
    @JvmStatic
    fun merge(existing: Collection<String>?, incoming: Collection<String>?): MergeOutcome {
        val result = LinkedHashSet<String>()
        result.addAll(normalize(existing.orEmpty()))
        var added = 0
        var duplicated = 0
        var overflow = 0
        for (item in incoming.orEmpty()) {
            val value = item.trim()
            if (value.isEmpty()) continue
            if (value.length > MAX_FRAGMENT_LENGTH) continue
            if (result.any { it.equals(value, ignoreCase = true) }) {
                duplicated++
                continue
            }
            if (result.size >= MAX_FRAGMENT_COUNT) {
                overflow++
                continue
            }
            result.add(value)
            added++
        }
        return MergeOutcome(result.toList(), added, duplicated, overflow)
    }

    private fun split(value: String?): List<String> =
        value?.split('\n')?.map { it.trimEnd('\r') } ?: emptyList()
}