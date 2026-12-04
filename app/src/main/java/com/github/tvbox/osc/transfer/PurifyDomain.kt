package com.github.tvbox.osc.transfer

import com.github.tvbox.osc.player.api.PlayConfig
import com.github.tvbox.osc.share.domain.DataDomain
import com.github.tvbox.osc.util.purify.PurifyRuleFile
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * 自定义过滤片段的数据域（局域网配置导入导出 / 统一调度）。
 *
 * <p>领域逻辑仍在 `PurifyConfig` / `PlayConfig`：本类只做 File ↔ 规则列表的适配，
 * 导入按「合并」语义（保留本机已有规则），清空只清规则、不动过滤档位。
 */
class PurifyDomain : DataDomain {

    override fun id(): String = "purify"

    override fun label(): String = "过滤片段"

    override fun entryName(): String = "purify.json"

    override fun maxBytes(): Long = PurifyRuleFile.MAX_BYTES.toLong()

    override fun hasData(): Boolean = PlayConfig.getVideoPurifyCustomFragments().isNotEmpty()

    override fun exportTo(target: File) {
        target.writeText(
            PurifyRuleFile.toJsonText(PlayConfig.getVideoPurifyCustomFragments()),
            StandardCharsets.UTF_8
        )
    }

    override fun mergeFrom(source: File): Int {
        if (!source.isFile) throw IOException("过滤片段数据缺失")
        val text = source.inputStream().use { input ->
            String(PurifyRuleFile.readBounded(input), StandardCharsets.UTF_8)
        }
        val parsed = PurifyRuleFile.parse(text)
        if (parsed.rules.isEmpty()) return 0
        return PlayConfig.mergeVideoPurifyCustomFragments(parsed.rules).added
    }

    override fun clearData() {
        PlayConfig.setVideoPurifyCustomFragments(emptyList())
    }
}
