package com.github.tvbox.osc.util.purify

import com.blankj.utilcode.util.AppUtils
import com.github.tvbox.osc.player.api.PlayConfig
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 自定义过滤规则的单文件格式（导入 / 导出 / 局域网 purify.json 共用）。
 *
 * <p>格式固定为 `{schema, category, createdAt, app, count, items}`，`items` 里是**存储值**
 * （含 `domain:` / `path:` 前缀，存量 `extinf:`），与 prefs 中的形态完全一致；导入同时兼容裸数组与纯文本
 * （每行一条，`//` 开头为注释，不能拿 `#` 当注释 —— 规则本身可能是 `#EXTINF:...`）。
 *
 * <p>本类只做格式转换与格式级校验，不读写配置：合并落盘由
 * {@link PlayConfig#mergeVideoPurifyCustomFragments} 负责。
 */
object PurifyRuleFile {
    const val SCHEMA = 1
    const val CATEGORY = "purify"

    /** 读取上限：规则最多 50 条 × 128 字，256 KB 足够，超出直接报错不截断。 */
    const val MAX_BYTES = 256 * 1024

    const val JSON_MIME = "application/json"

    /**
     * 解析结果。
     *
     * @property rules 通过格式校验、已按文件内去重的规则（尚未与现有规则合并）
     * @property duplicate 文件内重复条数
     * @property tooLong 超过单条字数上限、已丢弃的条数
     * @property invalid 非字符串元素或含换行的值
     * @property json 是否按 JSON 解析（false = 纯文本）
     */
    data class ParseResult(
        val rules: List<String>,
        val duplicate: Int,
        val tooLong: Int,
        val invalid: Int,
        val json: Boolean
    )

    /** 默认导出文件名：`mbox-purify-yyyy-MM-dd-HH-mm.json`。 */
    @JvmStatic
    @JvmOverloads
    fun defaultFileName(now: Long = System.currentTimeMillis()): String =
        "mbox-purify-" + SimpleDateFormat("yyyy-MM-dd-HH-mm", Locale.US).format(Date(now)) + ".json"

    /** 生成规则文件对象（局域网条目与导出文件同一份实现）。 */
    @JvmStatic
    fun toJsonObject(rules: Collection<String>?): JsonObject {
        val cleaned = LinkedHashSet<String>()
        val maxLength = PlayConfig.getVideoPurifyMaxRuleLength()
        for (item in rules.orEmpty()) {
            val value = item.trim()
            if (value.isEmpty() || value.length > maxLength) continue
            if (cleaned.any { it.equals(value, ignoreCase = true) }) continue
            cleaned.add(value)
        }
        val data = JsonObject()
        data.addProperty("schema", SCHEMA)
        data.addProperty("category", CATEGORY)
        data.addProperty("createdAt", System.currentTimeMillis())
        data.addProperty("app", appVersion())
        data.addProperty("count", cleaned.size)
        val items = JsonArray()
        for (rule in cleaned) items.add(rule)
        data.add("items", items)
        return data
    }

    @JvmStatic
    fun toJsonText(rules: Collection<String>?): String = toJsonObject(rules).toString()

    /**
     * 解析规则文件。
     *
     * @throws IOException JSON 结构损坏、类别不符或版本过新
     */
    @JvmStatic
    fun parse(text: String?): ParseResult {
        val content = (text ?: "").removePrefix("\uFEFF").trim()
        if (content.isEmpty()) return ParseResult(emptyList(), 0, 0, 0, false)

        val raw = ArrayList<String>()
        var invalid = 0
        val json = content.startsWith("{") || content.startsWith("[")
        if (json) {
            val element = try {
                JsonParser.parseString(content)
            } catch (error: RuntimeException) {
                throw IOException("规则文件不是有效的 JSON", error)
            }
            val items: JsonArray = when {
                element.isJsonArray -> element.asJsonArray
                element.isJsonObject -> {
                    val data = element.asJsonObject
                    val schema = data.intOrNull("schema")
                    if (schema != null && schema > SCHEMA) {
                        throw IOException("规则文件版本过新，请先升级应用")
                    }
                    val category = data.stringOrNull("category")
                    if (category != null && category != CATEGORY) throw IOException("这不是过滤片段文件")
                    data.arrayOrNull("items") ?: data.arrayOrNull("fragments") ?: JsonArray()
                }
                else -> throw IOException("规则文件格式无效")
            }
            for (item in items) {
                if (item.isJsonPrimitive && item.asJsonPrimitive.isString) {
                    raw.add(item.asString)
                } else {
                    invalid++
                }
            }
        } else {
            for (line in content.split('\n')) {
                val value = line.trimEnd('\r').trim()
                // 用 // 当注释：规则本身可能是 #EXTINF:，不能拿 # 开头判注释
                if (value.isEmpty() || value.startsWith("//")) continue
                raw.add(value)
            }
        }

        val maxLength = PlayConfig.getVideoPurifyMaxRuleLength()
        val rules = ArrayList<String>()
        var duplicate = 0
        var tooLong = 0
        for (item in raw) {
            val value = item.trim()
            if (value.isEmpty()) continue
            // 一条规则里混进换行会在落盘时被拆成两条，直接判无效
            if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
                invalid++
                continue
            }
            if (value.length > maxLength) {
                tooLong++
                continue
            }
            if (rules.any { it.equals(value, ignoreCase = true) }) {
                duplicate++
                continue
            }
            rules.add(value)
        }
        return ParseResult(rules, duplicate, tooLong, invalid, json)
    }

    /** 按上限读取输入流；超出上限抛 IOException（不静默截断）。 */
    @JvmStatic
    @JvmOverloads
    fun readBounded(input: InputStream, limit: Long = MAX_BYTES.toLong()): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > limit) throw IOException("规则文件超过 " + (limit / 1024) + " KB")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun JsonObject.intOrNull(name: String): Int? {
        val element = get(name) ?: return null
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) return null
        return try {
            element.asInt
        } catch (error: RuntimeException) {
            null
        }
    }

    private fun JsonObject.stringOrNull(name: String): String? {
        val element = get(name) ?: return null
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) return null
        return try {
            element.asString
        } catch (error: RuntimeException) {
            null
        }
    }

    private fun JsonObject.arrayOrNull(name: String): JsonArray? {
        val element = get(name) ?: return null
        return if (element.isJsonArray) element.asJsonArray else null
    }

    private fun appVersion(): String = try {
        AppUtils.getAppVersionName().orEmpty()
    } catch (error: Throwable) {
        ""
    }
}
