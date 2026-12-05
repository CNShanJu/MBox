package com.github.tvbox.osc.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 内置过滤规则文件（app/src/main/assets/purify/defaults.txt）的形状与内容约束。
 * JVM 单测直接解析同一份文件，不触达 Context/DataStore。
 */
class DefaultPurifyFragmentsTest {

    private fun sections(): Map<Int, List<String>> =
        PurifyConfig.parseDefaultFragments(File(ASSET_PATH).readText())

    private fun allRules(): List<String> = sections().values.flatten()

    @Test
    fun defaultsAreLowercaseUniqueAndNonEmpty() {
        val list = allRules()
        assertTrue(list.isNotEmpty())
        assertTrue(list.all { it == it.lowercase() })
        assertEquals(list.size, list.toSet().size)
    }

    @Test
    fun defaultsCoverAdHostsSeenInPlayback() {
        val list = allRules()
        assertTrue(list.any { "fqm3u8.cc".contains(it) || it.contains("fqm3u8") })
        assertTrue(list.any { it.contains("fqts5") })
    }

    @Test
    fun defaultsCoverReusedAdResourceDirsSeenInPlayback() {
        // 2026-11 实测：片头 17~26 秒与中插广告复用固定资源目录，与正片 ID 零重叠
        val list = allRules()
        assertTrue(list.contains("eklz2yh9"))
        assertTrue(list.contains("rcp0fqbq"))
        assertTrue(list.contains("5jnnmlg"))
    }

    @Test
    fun defaultsCoverCommunityAdFragmentFeatures() {
        // 2026-12 社区公开广告特征：暴风博彩路径 + 广告流量/伪装域名/赞助词
        val list = allRules()
        assertTrue(list.contains("adjump"))
        assertTrue(list.contains("redtraffic"))
        assertTrue(list.contains("p1ayer"))
        assertTrue(list.contains("sponsor"))
        assertTrue(list.contains("advertisement"))
    }

    @Test
    fun seedV4CoversCommunityAdResourceIds() {
        // 2026-12 社区清洗脚本公开的 8 位广告资源 ID（大小写混合的随机串，正片零重叠）
        val list = allRules()
        assertTrue(list.contains("nwffgf8u"))
        assertTrue(list.contains("cebb1nje"))
        assertTrue(list.contains("jkyp1s2d"))
        // 泛路径与码率目录刻意不收，避免误伤正片
        assertTrue(!list.contains("/stream/"))
        assertTrue(!list.contains("/mov/ad/"))
        assertTrue(!list.contains("10105kb"))
    }

    @Test
    fun rulesAreDeclaredInVersionedSections() {
        val sections = sections()
        assertTrue(sections.containsKey(1))
        assertTrue(sections.containsKey(2))
        assertTrue(sections.containsKey(3))
        assertTrue(sections.containsKey(4))
        // 所有有效规则都必须来自某个 [seed-vN] 节；节外条目会被解析器忽略
        val text = File(ASSET_PATH).readText()
        val outsideLines = text.split('\n')
            .map { it.trim().trimEnd('\r') }
            .filter { it.isNotEmpty() && !it.startsWith("//") && !it.matches(Regex("""\[seed-v\d+]""")) }
        assertEquals(allRules().size, outsideLines.size)
    }

    private companion object {
        const val ASSET_PATH = "src/main/assets/purify/defaults.txt"
    }
}