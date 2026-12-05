package com.github.tvbox.osc.util.purify

import com.github.tvbox.osc.config.PurifyConfig
import com.github.tvbox.osc.util.M3u8Purifier
import java.net.URLDecoder
import java.util.Locale

/**
 * 一个分片：序号、地址（清单里经本机回环播放时已是绝对地址）、`#EXTINF:` 逗号后的标题（没有则空）、时长（秒）。
 *
 * @property realUrl 分片地址是本机代理（`127.0.0.1/proxy?...`）时，从代理参数里还原出的源站地址；
 *                   还原不出或本来就不是代理地址时为 null。
 */
data class AdSegment(
    val index: Int,
    val url: String,
    val title: String,
    val durationSec: Double,
    val realUrl: String? = null,
) {
    /** 给用户看/给规则计算用的地址：能还原就用源站地址，否则用清单里的原地址。 */
    val displayUrl: String get() = realUrl ?: url
}

/** 候选规则的种类；[label] 与编辑弹窗的匹配方式同名（关键词 / 域名 / 分片）。 */
enum class AdRuleKind(val label: String, val ruleMode: Int) {
    KEYWORD("关键词", M3u8Purifier.RULE_KEYWORD),
    DOMAIN("域名", M3u8Purifier.RULE_DOMAIN),
    PATH("分片", M3u8Purifier.RULE_PATH),
}

/**
 * 一条自动解析出来的候选：[value] 是给用户看的原文，[rule] 是可直接写入过滤列表的存储值，
 * [hits] 是这条规则在本清单里会命中的分片数（让用户选之前就知道波及范围）。
 */
data class AdRuleCandidate(
    val kind: AdRuleKind,
    val value: String,
    val rule: String,
    val hits: Int,
)

/**
 * 播放中「标记广告」的纯逻辑：按播放位置找到当前分片，并从它的地址/标题解析出可选规则。
 * 纯 Kotlin、不依赖 Android，可 JVM 单测；清单须是分片地址已补全为绝对地址的那一份。
 *
 * 候选口径：只给「不会波及正片」的候选——命中数达到一半的分片就不算广告特征，不提供。
 * 分片地址是本机代理（第三方源常把分片写成 `http://127.0.0.1:端口/proxy?...`）时，
 * 先按代理参数还原源站地址再解析；还原不出时不再拿 `/proxy` 当路径规则，改用 query 里的区分片段。
 */
object AdSegmentLocator {

    /** 单条规则字数上限（与过滤列表同一约束），超长的候选存不进去，直接不给。 */
    private const val MAX_RULE_LENGTH = PurifyConfig.MAX_FRAGMENT_LENGTH

    /**
     * 图片扩展名：片头/中插的图片轮播广告就是这批分片。
     * 正片是 ts/m4s，所以这类扩展名本身就是广告特征，不必受"命中少于一半"的限制
     * （只保留"不能删空清单"的底线）。`.image` 是字节图床的图片资源后缀，同样是图片。
     */
    private val IMAGE_EXTENSIONS = setOf(
        ".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".avif", ".image", ".heic", ".svg",
    )

    /** 代理地址里可能放源站地址的参数名（第三方源各不相同，按常见约定逐个试）。 */
    private val REAL_URL_PARAMS = arrayOf(
        "url", "u", "src", "link", "play", "target", "origin", "real", "address", "addr",
    )

    /** 解析清单：每个非 `#` 行是一个分片，时长与标题取它前面最近的 `#EXTINF:`。 */
    @JvmStatic
    fun segments(playlist: String?): List<AdSegment> {
        if (playlist.isNullOrBlank()) return emptyList()
        val result = ArrayList<AdSegment>()
        var duration = 0.0
        var title = ""
        for (raw in playlist.split("\r\n", "\n")) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                if (line.regionMatches(0, "#EXTINF:", 0, 8, ignoreCase = true)) {
                    val body = line.substring(8)
                    val comma = body.indexOf(',')
                    duration = (if (comma >= 0) body.substring(0, comma) else body)
                        .trim().toDoubleOrNull() ?: 0.0
                    title = if (comma >= 0) body.substring(comma + 1).trim() else ""
                }
                continue
            }
            result.add(AdSegment(result.size, line, title, duration, realUrlOf(line)))
            duration = 0.0
            title = ""
        }
        return result
    }

    /** 播放进度落在哪一片（按时长累加）；超出总时长取最后一片。 */
    @JvmStatic
    fun segmentAt(playlist: String?, positionMs: Long): AdSegment? {
        val all = segments(playlist)
        if (all.isEmpty()) return null
        var position = positionMs.coerceAtLeast(0L) / 1000.0
        for (segment in all) {
            if (position < segment.durationSec) return segment
            position -= segment.durationSec
        }
        return all.last()
    }

    /**
     * 当前分片的可选规则，固定按「分片 → 域名 → 关键词」排列，解析不出安全候选的种类不出现：
     * - 分片：这一片自己的完整路径，只命中它（及其它集里同路径的分片）；本机代理路径（`/proxy`）不给；
     * - 域名：分片所在域名（含子域名），用于广告走独立域名的源；
     * - 关键词：从地址里挑出最能代表这批广告的一个词（域名 / 目录名 / 文件名前缀 / 代理参数），
     *   在「命中数最少 → 词最长 → 含字母」里选。
     */
    @JvmStatic
    fun candidates(playlist: String?, segment: AdSegment): List<AdRuleCandidate> {
        val all = segments(playlist)
        if (all.isEmpty()) return emptyList()
        val result = ArrayList<AdRuleCandidate>()

        val target = segment.displayUrl
        // 分片走本机代理且还原不出源站地址：路径/域名都没有区分度，只能从 query 找特征。
        val proxied = segment.realUrl == null && isLoopback(segment.url)
        val lowerUrls = all.map { it.displayUrl.lowercase(Locale.ROOT) }

        /** 命中数够不上"少数派"就不算广告特征；也不能命中全部分片（清单被删空会被放弃改写）。 */
        fun safe(hits: Int): Boolean = hits in 1 until all.size && (hits == 1 || hits * 2 < all.size)

        if (!proxied) {
            val pathLimit = MAX_RULE_LENGTH - M3u8Purifier.PATH_RULE_PREFIX.length
            // 路径超过规则上限时取尾部：path 规则按 endsWith 匹配,从某个 / 开始的尾部同样只命中这一片
            val path = tailPath(pathOf(target), pathLimit)
            val pathRule = M3u8Purifier.buildRule(path, M3u8Purifier.RULE_PATH)
            if (path.isNotEmpty() && pathRule.length <= MAX_RULE_LENGTH) {
                val needle = path.lowercase(Locale.ROOT)
                val hits = all.count { pathOf(it.displayUrl).lowercase(Locale.ROOT).let { p ->
                    p == needle || p.endsWith(needle)
                } }
                if (safe(hits)) result.add(AdRuleCandidate(AdRuleKind.PATH, path, pathRule, hits))
            }

            val host = M3u8Purifier.hostOf(target)
            val domain = M3u8Purifier.normalizeDomain(host)
            // 纯 IP / localhost 当不了域名规则：正片与广告常在同一主机，别的源也会撞
            if (domain.isNotEmpty() && domain.any(Char::isLetter) && domain != "localhost") {
                val hits = all.count { it.displayUrl.let { url ->
                    val other = M3u8Purifier.hostOf(url)
                    other == host || other.endsWith(".$domain")
                } }
                if (safe(hits)) {
                    result.add(AdRuleCandidate(
                        AdRuleKind.DOMAIN, domain,
                        M3u8Purifier.buildRule(domain, M3u8Purifier.RULE_DOMAIN), hits,
                    ))
                }
            }
        }

        val tokens = ArrayList<String>()
        tokens.addAll(keywordTokens(target))
        if (proxied) tokens.addAll(proxyQueryTokens(segment.url))
        // 图片轮播广告：片头/中插常用 png(jpg/webp) 当分片、每帧一个独立地址，
        // 目录与文件名逐帧都不同，只有扩展名是共同特征 —— 命中一小撮片的扩展名能一条规则删掉整组。
        val extension = extensionOf(target)
        val extensionHits = if (extension.isEmpty()) 0
        else lowerUrls.count { it.substringBefore('?').endsWith(extension) }
        if (extension.isNotEmpty() && extensionHits in 1 until all.size &&
            (extension in IMAGE_EXTENSIONS || (extensionHits > 1 && safe(extensionHits)))
        ) {
            result.add(AdRuleCandidate(AdRuleKind.KEYWORD, extension, extension, extensionHits))
        } else {
            tokens.filter { it.length <= MAX_RULE_LENGTH }
                .distinct()
                .map { token -> token to lowerUrls.count { it.contains(token) } }
                .filter { safe(it.second) }
                .minWithOrNull(compareBy(
                    { it.second },
                    // 命中数相同时优先没用编码的那条：可读、也好在列表里认出来
                    { if (it.first.indexOf('%') >= 0) 1 else 0 },
                    { -it.first.length },
                    { if (it.first.any(Char::isLetter)) 0 else 1 },
                ))
                ?.let { (token, hits) ->
                    result.add(AdRuleCandidate(AdRuleKind.KEYWORD, token, token, hits))
                }
        }
        return result
    }

    /** 地址里的路径（去掉协议、域名、`?` 后的参数与 `#`），以 `/` 开头。 */
    private fun pathOf(url: String): String {
        val clean = url.trim().substringBefore('#').substringBefore('?')
        val scheme = clean.indexOf("://")
        var path = clean
        if (scheme >= 0) {
            val hostStart = scheme + 3
            var hostEnd = hostStart
            while (hostEnd < clean.length && clean[hostEnd] != '/') hostEnd++
            path = clean.substring(hostEnd)
        }
        if (path.isEmpty()) return ""
        return if (path.startsWith("/")) path else "/$path"
    }

    /**
     * 路径超长时截成"从某个 `/` 开始的尾部"：path 规则按 `endsWith` 匹配，
     * 尾部仍然只命中这一片，比整条规则被 128 字上限丢掉更有用。
     * 找不到可用的路径段边界（或只剩文件名一半）时返回空串，宁可不给也不给错。
     */
    private fun tailPath(path: String, limit: Int): String {
        if (path.length <= limit) return path
        val cut = path.length - limit
        val slash = path.indexOf('/', cut)
        if (slash <= 0 || slash >= path.length - 1) return ""
        return path.substring(slash)
    }

    /**
     * 分片地址的文件扩展名（小写、带点）：图片轮播广告唯一逐帧相同的地方。
     * 没有扩展名、或不像扩展名（太长/带符号）时返回空串。
     */
    private fun extensionOf(url: String): String {
        val name = url.trim().substringBefore('#').substringBefore('?').substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return ""
        val ext = name.substring(dot).lowercase(Locale.ROOT)
        if (ext.length !in 3..6) return ""
        if (ext.drop(1).any { !it.isLetterOrDigit() }) return ""
        return ext
    }

    /** 是否指向本机回环（源把自己包了一层代理时，清单里的分片都会长这样）。 */
    private fun isLoopback(url: String): Boolean {
        val host = M3u8Purifier.hostOf(url)
        return host == "localhost" || host == "[::1]" || host == "127.0.0.1" || host.startsWith("127.")
    }

    /** 本机代理地址里能还原出源站地址就返回它（参数值需以 http/https 开头且能解码）。 */
    private fun realUrlOf(url: String): String? {
        val query = queryOf(url)
        if (query.isEmpty() || !isLoopback(url)) return null
        for (pair in query.split('&')) {
            val name = pair.substringBefore('=').lowercase(Locale.ROOT)
            if (name !in REAL_URL_PARAMS) continue
            val value = decode(pair.substringAfter('=', ""))
            if (value.startsWith("http://") || value.startsWith("https://")) return value
        }
        return null
    }

    /**
     * 本机代理地址的 query 里可当关键词的片段（还原不出源站地址时的兜底）：
     * 第三方源把分片 id / 地址放在 query 里，同一个值才对应同一个分片，比统一的 `/proxy` 有区分度。
     */
    private fun proxyQueryTokens(url: String): List<String> {
        val query = queryOf(url)
        if (query.isEmpty()) return emptyList()
        val tokens = ArrayList<String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val raw = pair.substringAfter('=', "")
            if (raw.length < 4) continue
            if (raw.all { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }) {
                val lower = raw.lowercase(Locale.ROOT)
                if (lower != "proxy" && lower != "localhost" && !lower.contains("127.0.0.1")) {
                    tokens.add(lower)
                }
            }
            // 编码过的一整段参数（如已编码的源地址）也能当区分特征
            if (raw.indexOf('%') >= 0 && raw.length >= 12) tokens.add(raw.lowercase(Locale.ROOT))
        }
        return tokens
    }

    private fun queryOf(url: String): String =
        url.trim().substringAfter('?', "").substringBefore('#')

    private fun decode(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (error: IllegalArgumentException) {
        value
    }

    /** 地址里可以当关键词的词：域名、每一级目录（带两侧斜杠，按目录段匹配）、文件名在首个数字之前的前缀。 */
    private fun keywordTokens(url: String): List<String> {
        val clean = url.trim().substringBefore('#').substringBefore('?').lowercase(Locale.ROOT)
        val tokens = ArrayList<String>()
        var path = clean
        val scheme = clean.indexOf("://")
        if (scheme >= 0) {
            val hostStart = scheme + 3
            var hostEnd = hostStart
            while (hostEnd < clean.length && clean[hostEnd] != '/') hostEnd++
            val host = clean.substring(hostStart, hostEnd).substringAfterLast('@').substringBefore(':')
            // 纯 IP / localhost 当不了关键词：正片与广告常在同一主机，而且别的源也会撞
            if (host.length >= 4 && host.any(Char::isLetter) && host != "localhost") tokens.add(host)
            path = clean.substring(hostEnd)
        }
        val parts = path.split('/').filter { it.isNotEmpty() }
        for (i in 0 until parts.size - 1) tokens.add("/${parts[i]}/")
        val prefix = (parts.lastOrNull() ?: "").substringBefore('.').takeWhile { !it.isDigit() }
        if (prefix.length >= 2 && prefix.any(Char::isLetter)) tokens.add(prefix)
        return tokens.distinct()
    }
}
