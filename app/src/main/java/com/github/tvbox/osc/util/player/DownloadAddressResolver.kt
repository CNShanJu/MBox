package com.github.tvbox.osc.util.player

import com.google.gson.JsonParser
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * 把源给出的播放地址转成"外部下载器可以独立下载的地址"。
 *
 * 第三方源(jar / js / py)常把播放地址包一层**本机代理**:
 * `http://127.0.0.1:9978/proxy?url=<源站地址>&header={...}`。
 * 这种链接只在 App 自己的本地 HTTP 服务活着时有效 —— 息屏、退后台被系统掐掉以后,
 * 交到 1DM+ 手里的就是死链(用户口径 2026-12-08:关掉内置下载走外部下载器,
 * 拿到的是 proxy 地址,息屏后 proxy 没了,下载全失败)。
 *
 * 所以交给外部下载器之前必须剥掉本机代理,取回源站地址,并把代理 query 里的
 * `header` 参数(源要求的 Referer/UA 等)一起带到下载器请求头里。
 *
 * 判定口径:
 * - 远端 http/https、magnet/ftp/thunder/ed2k 等:原样返回(下载器自己能处理);
 * - 本机回环地址:
 *   - `/proxy?...` 且 query 里有可解码的源站地址 → 剥一层继续看(最多 [MAX_HOPS] 层);
 *   - 其它本机地址(本地临时清单、`do=py` 剥不出源站等)→ 返回 null,
 *     调用方应回退到重新解析,绝不把回环死链丢给下载器。
 *
 * 纯 URI/字符串解析,不碰 Android API,JVM 单测可直接跑。
 */
object DownloadAddressResolver {

    /** 嵌套代理最多剥几层(源把同一地址包了两三次的见过,再多就不猜了)。 */
    private const val MAX_HOPS = 3

    /** 代理地址里可能放源站地址的参数名(第三方源各不相同,按常见约定逐个试)。 */
    private val REAL_URL_PARAMS = listOf(
        "url", "u", "src", "link", "play", "target", "origin", "real", "address", "addr",
    )

    private val REMOTE_SCHEMES = setOf("http", "https")

    /** 非 http 但下载器能直接吃的协议,原样交出去。 */
    private val DOWNLOAD_SCHEMES = setOf("magnet", "ftp", "ftps", "thunder", "ed2k")

    /** 还原结果:[headers] 是从代理 `header` 参数解析出的请求头(没有则为 null)。 */
    class Result(@JvmField val url: String, @JvmField val headers: Map<String, String>?)

    /**
     * @return 可交给外部下载器的地址;null 表示这条地址离不开本机服务(或根本不是地址),
     *         调用方应换一条候选、重新解析,而不是把原地址交出去。
     */
    @JvmStatic
    fun originOf(rawUrl: String?): Result? {
        var url = rawUrl?.trim().orEmpty()
        if (url.isEmpty()) return null
        var headers: MutableMap<String, String>? = null
        for (hop in 0..MAX_HOPS) {
            // 先按前缀判协议:ed2k/thunder 链接里带 `|`,URI 解析会直接抛异常
            val scheme = schemeOf(url) ?: return null
            if (scheme !in REMOTE_SCHEMES) {
                return if (scheme in DOWNLOAD_SCHEMES) Result(url, headers) else null
            }
            val uri = parse(url)
            // 含未编码字符的远端地址(空格/中文)解析不了,但下载器能自己转义,照样放行;
            // 解析不了的本机地址一律拒绝,不能赌它。
            if (uri == null) {
                return if (isLoopbackHost(looseHost(url))) null else Result(url, headers)
            }
            // 远端地址:不管路径长什么样都原样给,下载器自己会跟跳转
            if (!isLoopbackHost(uri.host)) return Result(url, headers)
            // 本机地址:还能往下剥就剥,剥不动说明离不开本机服务
            if (hop == MAX_HOPS) return null
            val query = parseQuery(uri.rawQuery) ?: return null
            val target = REAL_URL_PARAMS.asSequence()
                .mapNotNull { query[it] }
                .firstOrNull { isRemoteAddress(it) } ?: return null
            query["header"]?.let { parseHeaderJson(it)?.let { extra -> headers = merge(headers, extra) } }
            url = target
        }
        return null
    }

    /** 地址的协议名(小写);不是 `scheme:` 形式时返回 null。 */
    private fun schemeOf(url: String): String? {
        val colon = url.indexOf(':')
        if (colon <= 0) return null
        val scheme = url.substring(0, colon)
        if (!scheme.first().isLetter()) return null
        if (scheme.any { !(it.isLetterOrDigit() || it == '+' || it == '-' || it == '.') }) return null
        return scheme.lowercase(Locale.ROOT)
    }

    private fun parse(url: String): URI? = try {
        URI.create(url)
    } catch (error: IllegalArgumentException) {
        null
    }

    private fun isRemoteAddress(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    /** URI 解析失败时用的宽松 host 提取(去掉 userinfo 与端口,IPv6 保留括号段)。 */
    private fun looseHost(url: String): String? {
        val start = url.indexOf("//")
        if (start < 0) return null
        var rest = url.substring(start + 2)
        val end = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        if (end >= 0) rest = rest.substring(0, end)
        rest = rest.substringAfterLast('@')
        if (rest.startsWith("[")) return rest.substringBefore(']') + "]"
        return rest.substringBefore(':')
    }

    /** 回环主机名;IPv6 在 URI 里带方括号,映射地址 `[::ffff:127.0.0.1]` 同样算本机。 */
    private fun isLoopbackHost(host: String?): Boolean {
        if (host == null) return false
        var value = host.lowercase(Locale.ROOT)
        if (value.startsWith("[") && value.endsWith("]")) value = value.substring(1, value.length - 1)
        return value == "127.0.0.1" || value == "localhost" || value == "::1"
                || value == "::ffff:127.0.0.1" || value.startsWith("127.")
    }

    private fun parseQuery(rawQuery: String?): Map<String, String>? {
        if (rawQuery.isNullOrEmpty()) return null
        val result = LinkedHashMap<String, String>()
        for (part in rawQuery.split('&')) {
            if (part.isEmpty()) continue
            val separator = part.indexOf('=')
            val key = decode(if (separator < 0) part else part.substring(0, separator))
                .lowercase(Locale.ROOT)
            val value = if (separator < 0) "" else decode(part.substring(separator + 1))
            result.putIfAbsent(key, value)
        }
        return if (result.isEmpty()) null else result
    }

    private fun decode(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (error: IllegalArgumentException) {
        value
    }

    /** 代理 `header` 参数是 JSON 对象(键值均为字符串);不是就忽略,不让来源的脏数据挡下载。 */
    private fun parseHeaderJson(value: String): Map<String, String>? {
        if (value.isBlank()) return null
        return try {
            val parsed = JsonParser.parseString(value)
            if (!parsed.isJsonObject) return null
            val result = LinkedHashMap<String, String>()
            for ((key, element) in parsed.asJsonObject.entrySet()) {
                if (key.isBlank() || !element.isJsonPrimitive) continue
                result[key] = element.asString
            }
            if (result.isEmpty()) null else result
        } catch (error: RuntimeException) {
            null
        }
    }

    private fun merge(base: Map<String, String>?, extra: Map<String, String>): MutableMap<String, String> {
        val result = LinkedHashMap<String, String>()
        base?.let { result.putAll(it) }
        result.putAll(extra)
        return result
    }
}
