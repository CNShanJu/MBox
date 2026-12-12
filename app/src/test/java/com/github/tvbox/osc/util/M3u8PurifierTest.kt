package com.github.tvbox.osc.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * m3u8 净化回归(纯 JVM;实现已下沉到 :common 的 `M3u8Purifier`,播放与下载共用)。覆盖过的缺陷:
 *  - 只给第一条 `#EXT-X-KEY` 补绝对地址(多密钥轮换取不到 key → 黑屏);
 *  - `#EXT-X-MAP`(fMP4 init 段)未被补成绝对地址 → 净化后整条 fMP4 放不出来;
 *  - base 没有路径时 `substring(0, -1)` 抛 StringIndexOutOfBoundsException;
 *  - 带 BOM 的清单被 `startsWith("#EXTM3U")` 判否 → 广告过滤静默失效。
 *
 * 注:本类曾以 Java/Kotlin 两份同 FQN 共存(`M3u8CleanerTest.java` + `.kt`),测试运行时只加载其中一个,
 * Java 那份的 6 个用例从未真正执行 —— 已合并到本文件,勿再拆回两份。
 */
class M3u8PurifierTest {

    private val baseDir = "https://cdn.example.com/hls/video/"
    private val playlistUrl = "${baseDir}index.m3u8?token=1"
    private val header = "#EXTM3U\n"
    private val headerCrlf = "#EXTM3U\r\n"

    @Test
    fun absolutizesEveryKeyLine() {
        val content = listOf(
            "#EXTM3U",
            "#EXT-X-VERSION:3",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key1.key\"",
            "#EXTINF:4,",
            "seg_00001.ts",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"/keys/key2.key\"",
            "#EXTINF:4,",
            "seg_00002.ts",
            "#EXTINF:4,",
            "other_00003.ts",
        ).joinToString("\n")

        val out = M3u8Purifier.removeMinorityUrl(baseDir, content)
        assertNotNull(out)
        // 两条 KEY 都要补成绝对地址(相对 → 拼目录;以 / 开头 → 拼站点根)
        assertTrue(out!!.contains("URI=\"https://cdn.example.com/hls/video/key1.key\""))
        assertTrue(out.contains("URI=\"https://cdn.example.com/keys/key2.key\""))
        // 少数派分片(不同前缀)被剔除,正常分片保留
        assertTrue(out.contains("seg_00001.ts"))
        assertTrue(out.contains("seg_00002.ts"))
        assertTrue(!out.contains("other_00003.ts"))
    }

    @Test
    fun absolutizesExtXMapForFmp4() {
        // fMP4:HLS 清单里的 init 段由 #EXT-X-MAP 指定;净化后的清单走本机回环提供,
        // 相对 URI 不补绝对地址就会被播放器按 127.0.0.1 解析 → 取不到 init 段
        val content = listOf(
            "#EXTM3U",
            "#EXT-X-MAP:URI=\"init.mp4\"",
            "#EXTINF:4,",
            "seg_00001.m4s",
            "#EXTINF:4,",
            "seg_00002.m4s",
            "#EXTINF:4,",
            "adblock0000.m4s",
        ).joinToString("\n")

        val out = M3u8Purifier.removeMinorityUrl(baseDir, content)
        assertNotNull(out)
        assertTrue(out!!.contains("URI=\"https://cdn.example.com/hls/video/init.mp4\""))
        assertTrue(!out.contains("adblock0000.m4s"))
    }

    @Test
    fun absolutizesExtXMediaUri() {
        // 备用音轨(#EXT-X-MEDIA)的 URI 同样是清单内相对地址
        val content = listOf(
            "#EXTM3U",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aac\",URI=\"/audio/track1.m3u8\"",
            "#EXTINF:4,",
            "seg_00001.ts",
            "#EXTINF:4,",
            "seg_00002.ts",
            "#EXTINF:4,",
            "adblock0000.ts",
        ).joinToString("\n")

        val out = M3u8Purifier.removeMinorityUrl(baseDir, content)
        assertNotNull(out)
        assertTrue(out!!.contains("URI=\"https://cdn.example.com/audio/track1.m3u8\""))
    }

    @Test
    fun stripBomRemovesBomAndLeadingBlank() {
        assertEquals("#EXTM3U", M3u8Purifier.stripBom("\uFEFF#EXTM3U"))
        assertEquals("#EXTM3U", M3u8Purifier.stripBom("\n#EXTM3U"))
        assertEquals("#EXTM3U", M3u8Purifier.stripBom("#EXTM3U"))
        // 中间/末尾不动
        assertEquals("#EXTM3U\nseg.ts\n", M3u8Purifier.stripBom("#EXTM3U\nseg.ts\n"))
    }

    @Test
    fun bomPlaylistIsStillPurified() {
        // 带 BOM 的清单原来会被 startsWith 判否 → 返回 null(过滤静默失效)
        val content = "\uFEFF" + header +
            "#EXTINF:1,\nsegment0000.ts\n" +
            "#EXTINF:1,\nsegment0001.ts\n" +
            "#EXTINF:1,\nadblock0000.ts\n"
        val out = M3u8Purifier.removeMinorityUrl("http://cdn/x/", content)
        assertNotNull(out)
        assertTrue(out!!.contains("http://cdn/x/segment0000.ts"))
        assertTrue(!out.contains("adblock0000.ts"))
    }

    @Test
    fun absoluteUrlHandlesBaseWithoutPath() {
        // base 是纯站点根(没有路径段):原来 indexOf('/', 9) 为 -1 → substring(0, -1) 抛
        // StringIndexOutOfBoundsException
        assertEquals("https://cdn.example.com/k.key",
            M3u8Purifier.absoluteUrl("https://cdn.example.com", "/k.key"))
        // 目录不带结尾斜杠时按目录语义补上,不要拼成 hostkey.key
        assertEquals("https://cdn.example.com/hls/key.key",
            M3u8Purifier.absoluteUrl("https://cdn.example.com/hls", "key.key"))
        // 已是绝对地址原样返回
        assertEquals("https://other/key.key", M3u8Purifier.absoluteUrl(baseDir, "https://other/key.key"))
    }

    @Test
    fun returnsNullWhenNoAdsIdentified() {
        // 只有一个前缀分组 → 无法判定广告,返回 null 由调用方回退直接播放(下载侧同样回退用原清单)
        val content = listOf(
            "#EXTM3U",
            "#EXTINF:4,",
            "seg_00001.ts",
            "#EXTINF:4,",
            "seg_00002.ts",
        ).joinToString("\n")
        assertNull(M3u8Purifier.removeMinorityUrl(baseDir, content))
    }

    @Test
    fun nonM3u8AndEmptyReturnNull() {
        assertNull(M3u8Purifier.removeMinorityUrl("http://a/", "not a playlist"))
        assertNull(M3u8Purifier.removeMinorityUrl("http://a/", header))
        assertNull(M3u8Purifier.removeMinorityUrl("http://a/", header + "#EXTINF:1,\nhttp://a/segment0000.ts\n"))
    }

    @Test
    fun crlfPlaylistProcessed() {
        val content = headerCrlf +
            "#EXTINF:1,\r\nsegment0000.ts\r\n" +
            "#EXTINF:1,\r\nsegment0001.ts\r\n" +
            "#EXTINF:1,\r\nadblock0000.ts\r\n"
        val out = M3u8Purifier.removeMinorityUrl("http://cdn/x/", content)
        assertNotNull(out)
        assertTrue(out!!.contains("segment0001.ts"))
        assertTrue(!out.contains("adblock0000.ts"))
    }

    @Test
    fun tooManyDistinctUrlsReturnsNull() {
        // 前缀种类 > 5(如按 hash 命名的分片目录):无法判定广告,整体不净化
        val sb = StringBuilder(header)
        for (i in 0 until 8) {
            sb.append("#EXTINF:1,\n").append("http://host").append(i).append("/segment0000.ts\n")
        }
        assertNull(M3u8Purifier.removeMinorityUrl("http://cdn/", sb.toString()))
    }

    @Test
    fun purifiedPlaylistHasContiguousSegments() {
        // 下载侧要按净化后的清单重新编号落盘,所以净化后的清单里不能留下"空条目"或孤儿 #EXTINF,
        // 否则分片序号会与实际内容错位
        val content = listOf(
            "#EXTM3U",
            "#EXTINF:4,",
            "seg_00001.ts",
            "#EXTINF:4,",
            "adblock0000.ts",
            "#EXTINF:4,",
            "seg_00002.ts",
        ).joinToString("\n")
        val out = M3u8Purifier.removeMinorityUrl(baseDir, content)!!
        val nonEmpty = out.split("\n").filter { it.isNotEmpty() }
        // 头部 1 行 + 保留的 2 片各带一条 #EXTINF = 5 行;广告那片的 #EXTINF 必须一并清掉
        assertEquals(5, nonEmpty.size)
        assertEquals(2, nonEmpty.count { it.startsWith("#EXTINF") })
        assertEquals(2, nonEmpty.count { !it.startsWith("#") })
    }

    @Test
    fun customFragmentsRemoveMatchingSegmentsWithTheirExtinf() {
        val content = listOf(
            "#EXTM3U",
            "#EXT-X-TARGETDURATION:4",
            "#EXTINF:4,", "seg_00001.ts",
            "#EXTINF:4,", "ads_00002.ts",
            "#EXTINF:4,", "seg_00003.ts",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        val out = M3u8Purifier.removeCustomFragments(playlistUrl, content, listOf("ADS_"))!!
        assertTrue(out.contains("https://cdn.example.com/hls/video/seg_00001.ts"))
        assertTrue(out.contains("seg_00003.ts"))
        assertTrue(!out.contains("ads_00002.ts"))
        // 被删分片的 #EXTINF 不能留下空条目
        assertEquals(2, out.split("\n").count { it.startsWith("#EXTINF:") })
    }

    @Test
    fun customFragmentsMatchResolvedAbsoluteUrl() {
        val content = listOf(
            "#EXTM3U",
            "#EXTINF:4,", "movie_00001.ts",
            "#EXTINF:4,", "promo/ad_00002.ts",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        val out = M3u8Purifier.removeCustomFragments(playlistUrl, content, listOf("/PROMO/AD_"))!!
        assertTrue(out.contains("movie_00001.ts"))
        assertTrue(!out.contains("promo/ad_00002.ts"))
    }

    @Test
    fun customFragmentsRejectEmptyAllMatchedAndStatefulPlaylists() {
        val content = listOf(
            "#EXTM3U",
            "#EXTINF:4,", "seg_00001.ts",
            "#EXTINF:4,", "seg_00002.ts",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")
        assertNull(M3u8Purifier.removeCustomFragments(playlistUrl, content, emptyList()))
        assertNull(M3u8Purifier.removeCustomFragments(playlistUrl, content, listOf("seg_")))
        assertNull(M3u8Purifier.removeCustomFragments(playlistUrl, content, listOf("not-present")))

        val encrypted = content.replace("#EXTM3U", "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"")
        assertNull(M3u8Purifier.removeCustomFragments(playlistUrl, encrypted, listOf("seg_00001")))
    }

    @Test
    fun customFragmentsRewritePlainPrefixBeforeExplicitIvAesBody() {
        // 实测源:片头 17 秒明文广告(METHOD=NONE) → DISCONTINUITY → AES-128 正片(显式 IV)。
        // 删掉广告段不改变后续解密上下文,应允许改写并保留媒体序号/密钥行。
        val adDir = "/20261119/eklZ2YH9/1000kb/hls"
        val movieDir = "https://tsbfask.com:65/20261127/ZlGQAni3/2000kb/hls"
        val content = listOf(
            "#EXTM3U",
            "#EXT-X-VERSION:3",
            "#EXT-X-TARGETDURATION:6",
            "#EXT-X-PLAYLIST-TYPE:VOD",
            "#EXT-X-MEDIA-SEQUENCE:0",
            "#EXT-X-KEY:METHOD=NONE",
            "#EXTINF:3,", "$adDir/a1.ts",
            "#EXTINF:3,", "$adDir/a2.ts",
            "#EXTINF:0.64,", "$adDir/a3.ts",
            "#EXT-X-DISCONTINUITY",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"$movieDir/key.key\",IV=0x00000000000000000000000000000000",
            "#EXTINF:3,", "$movieDir/m1.ts",
            "#EXTINF:3,", "$movieDir/m2.ts",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        val out = M3u8Purifier.removeCustomFragments(playlistUrl, content, listOf("EKLZ2YH9"))!!
        assertTrue(!out.contains("eklz2yh9", ignoreCase = true))
        assertTrue(out.contains("$movieDir/m1.ts"))
        assertTrue(out.contains("$movieDir/m2.ts"))
        assertEquals(2, out.split("\n").count { it.startsWith("#EXTINF:") })
        assertTrue(out.contains("#EXT-X-MEDIA-SEQUENCE:0"))
        assertTrue(out.contains("METHOD=AES-128"))
    }

    @Test
    fun customFragmentsRewriteMidRollAdsBetweenDiscontinuities() {
        val content = listOf(
            "#EXTM3U",
            "#EXT-X-TARGETDURATION:6",
            "#EXT-X-PLAYLIST-TYPE:VOD",
            "#EXT-X-MEDIA-SEQUENCE:0",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0x00000000000000000000000000000000",
            "#EXTINF:3,", "https://cdn.example.com/m/main1.ts",
            "#EXT-X-DISCONTINUITY",
            "#EXT-X-KEY:METHOD=NONE",
            "#EXTINF:3,", "/20261009/RCP0FQBQ/9622kb/hls/ad1.ts",
            "#EXTINF:3,", "/20261009/RCP0FQBQ/9622kb/hls/ad2.ts",
            "#EXT-X-DISCONTINUITY",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0x00000000000000000000000000000000",
            "#EXTINF:3,", "https://cdn.example.com/m/main2.ts",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        val out = M3u8Purifier.removeCustomFragments(playlistUrl, content, listOf("rcp0fqbq"))!!
        assertTrue(!out.contains("rcp0fqbq", ignoreCase = true))
        assertTrue(out.contains("main1.ts"))
        assertTrue(out.contains("main2.ts"))
        assertEquals(2, out.split("\n").count { it.startsWith("#EXTINF:") })
        // 广告后的分界与 AES 密钥必须留给正片段
        assertEquals(1, out.split("\n").count { it == "#EXT-X-DISCONTINUITY" })
        assertEquals(2, out.split("\n").count { it.contains("METHOD=AES-128") })
    }

    @Test
    fun customFragmentsStillRejectStatefulPlaylists() {
        val base = listOf(
            "#EXTM3U",
            "#EXT-X-TARGETDURATION:6",
            "#EXT-X-PLAYLIST-TYPE:VOD",
            "#EXTINF:3,", "https://cdn.example.com/m/keep.ts",
            "#EXTINF:3,", "/ads/remove.ts",
            "#EXT-X-ENDLIST",
        )
        // AES-128 缺省 IV:删掉前段会让媒体序号前移、解密错位
        assertNull(M3u8Purifier.removeCustomFragments(playlistUrl,
            base.toMutableList().apply { add(1, "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"") }.joinToString("\n"),
            listOf("/ads/")))
        // 媒体序号非 0:删段会改变后续序号
        assertNull(M3u8Purifier.removeCustomFragments(playlistUrl,
            base.toMutableList().apply { add(1, "#EXT-X-MEDIA-SEQUENCE:1") }.joinToString("\n"),
            listOf("/ads/")))
        // 直播清单(无 VOD/ENDLIST)里的 DISCONTINUITY 代表时段切换,不改写
        assertNull(M3u8Purifier.removeCustomFragments(playlistUrl,
            listOf(
                "#EXTM3U",
                "#EXT-X-TARGETDURATION:6",
                "#EXT-X-MEDIA-SEQUENCE:0",
                "#EXTINF:3,", "https://cdn.example.com/m/keep.ts",
                "#EXT-X-DISCONTINUITY",
                "#EXTINF:3,", "/ads/remove.ts",
            ).joinToString("\n"),
            listOf("/ads/")))
        // DISCONTINUITY-SEQUENCE:删除分片后序号会变
        assertNull(M3u8Purifier.removeCustomFragments(playlistUrl,
            base.toMutableList().apply { add(1, "#EXT-X-DISCONTINUITY-SEQUENCE:0") }.joinToString("\n"),
            listOf("/ads/")))
        // 字节范围/fMP4 init 仍整体放弃
        assertNull(M3u8Purifier.removeCustomFragments(playlistUrl,
            base.toMutableList().apply { add(1, "#EXT-X-MAP:URI=\"init.mp4\"") }.joinToString("\n"),
            listOf("/ads/")))
    }

    @Test
    fun pathRuleIgnoresHostAndQuery() {
        // 同一个人片段:分片行带签名参数,规则写成另一域名 + 另一签名,仍应命中
        val content = listOf(
            "#EXTM3U",
            "#EXTINF:4,", "https://cdn-a.example.com/ads/game_ad.ts?token=aaa&t=1",
            "#EXTINF:4,", "seg_00002.ts",
            "#EXTINF:4,", "https://cdn-a.example.com/ads/game_ad.ts?token=bbb&t=2",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        val out = M3u8Purifier.removeCustomFragments(
            playlistUrl, content, listOf("path:https://cdn-z.other.com/ads/game_ad.ts?token=zzz"))!!
        assertEquals(1, out.split("\n").count { it.startsWith("#EXTINF:") })
        assertTrue(!out.contains("game_ad.ts"))
        assertTrue(out.contains("seg_00002.ts"))
    }

    @Test
    fun pathRuleRespectsSegmentBoundary() {
        // 规则 /ads/seg1.ts 不能误伤 /ads/seg10.ts 与 /ads/seg1.ts.bak
        val content = listOf(
            "#EXTM3U",
            "#EXTINF:4,", "/ads/seg1.ts",
            "#EXTINF:4,", "/ads/seg10.ts",
            "#EXTINF:4,", "/ads/seg1.ts.bak",
            "#EXTINF:4,", "keep.ts",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        val out = M3u8Purifier.removeCustomFragments(playlistUrl, content, listOf("PATH:/ADS/SEG1.TS"))!!
        assertTrue(!out.contains("/ads/seg1.ts\n"))
        assertTrue(out.contains("/ads/seg10.ts"))
        assertTrue(out.contains("/ads/seg1.ts.bak"))
        assertTrue(out.contains("keep.ts"))
    }

    @Test
    fun pathRuleAndKeywordCanCoexist() {
        val content = listOf(
            "#EXTM3U",
            "#EXTINF:4,", "keep.ts",
            "#EXTINF:4,", "promo_extra.ts",
            "#EXTINF:4,", "/ads/game.ts?x=1",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        val out = M3u8Purifier.removeCustomFragments(
            playlistUrl, content, listOf("promo_", "path:/ads/game.ts"))!!
        assertTrue(out.contains("keep.ts"))
        assertTrue(!out.contains("promo_extra.ts"))
        assertTrue(!out.contains("/ads/game.ts"))
    }

    @Test
    fun domainRuleMatchesHostAndItsSubdomains() {
        val content = listOf(
            "#EXTM3U",
            "#EXTINF:4,", "keep.ts",
            "#EXTINF:4,", "https://ad.example.com/x/a.ts",
            "#EXTINF:4,", "https://sub.ad.example.com/y/b.ts",
            "#EXTINF:4,", "https://notad.example.com/z/c.ts",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        val out = M3u8Purifier.removeCustomFragments(
            playlistUrl, content, listOf("domain:ad.example.com"))!!
        assertTrue(out.contains("keep.ts"))
        assertTrue(!out.contains("/x/a.ts"))
        assertTrue(!out.contains("/y/b.ts"))
        // 同后缀但不是子域名(notad.example.com)不能误伤
        assertTrue(out.contains("https://notad.example.com/z/c.ts"))
        assertEquals(2, out.split("\n").count { it.startsWith("#EXTINF:") })
    }

    @Test
    fun domainRuleIgnoresPathAndQueryButNotOtherHosts() {
        val content = listOf(
            "#EXTM3U",
            "#EXTINF:4,", "https://cdn-a.example.com/ads/x.ts?t=1",
            "#EXTINF:4,", "https://other-domain.com/ads/x.ts?t=1",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        // 规则写成带路径/参数的写法,归一化后只比 host
        val out = M3u8Purifier.removeCustomFragments(
            playlistUrl, content, listOf("domain:https://cdn-a.example.com/ads/?sig=9"))!!
        assertTrue(!out.contains("cdn-a.example.com"))
        assertTrue(out.contains("other-domain.com"))
    }

    @Test
    fun regexRuleMatchesOnlyThePath() {
        val content = listOf(
            "#EXTM3U",
            "#EXTINF:4,", "keep.ts",
            "#EXTINF:4,", "/ads/ad_1.ts",
            "#EXTINF:4,", "/ads/ad_22.ts",
            "#EXTINF:4,", "/ads/good.ts",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        // 按时长/序号命名的广告切片，关键词与 path 都表达不了
        val out = M3u8Purifier.removeCustomFragments(
            playlistUrl, content, listOf("regex:/ads/ad_\\d+\\.ts$"))!!
        assertTrue(out.contains("keep.ts"))
        assertTrue(out.contains("/ads/good.ts"))
        assertTrue(!out.contains("/ads/ad_1.ts"))
        assertTrue(!out.contains("/ads/ad_22.ts"))

        // 只跑 path：不动域名与 query，用 URL 前缀写的正则不会命中
        assertNull(M3u8Purifier.removeCustomFragments(
            playlistUrl, content, listOf("regex:^https://")))
    }

    @Test
    fun regexRuleIgnoresCaseAndBrokenPattern() {
        val content = listOf(
            "#EXTM3U",
            "#EXTINF:4,", "keep.ts",
            "#EXTINF:4,", "/ADS/AD_1.TS",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        val out = M3u8Purifier.removeCustomFragments(
            playlistUrl, content, listOf("regex:/ads/ad_1\\.ts$"))!!
        assertTrue(!out.contains("AD_1.TS"))

        // 语法错的正则被跳过，不影响其它规则，也不抛异常
        assertNull(M3u8Purifier.removeCustomFragments(
            playlistUrl, content, listOf("regex:[", "not-present")))
    }

    @Test
    fun regexRuleRoundTrip() {
        assertTrue(M3u8Purifier.isRegexRule("regex:/ads/ad_\\d"))
        assertTrue(!M3u8Purifier.isRegexRule("/ads/ad_\\d"))
        assertEquals(M3u8Purifier.RULE_REGEX, M3u8Purifier.ruleMode("regex:/ads/ad_\\d"))
        assertEquals("/ads/ad_\\d", M3u8Purifier.ruleValue("  regex:/ads/ad_\\d  "))
        // 关键词档里手写的 regex: 要保留前缀，不能退化成普通关键词
        assertEquals("regex:/ads/ad_\\d", M3u8Purifier.buildRule("regex:/ads/ad_\\d", M3u8Purifier.RULE_KEYWORD))
        assertEquals("regex:/ads/ad_\\d", M3u8Purifier.buildRule("/ads/ad_\\d", M3u8Purifier.RULE_REGEX))
        assertNotNull(M3u8Purifier.compileRegexRule("regex:/ads/ad_\\d"))
        assertNull(M3u8Purifier.compileRegexRule("regex:["))
    }

    @Test
    fun ruleHelpersRoundTrip() {
        assertTrue(M3u8Purifier.isPathRule("path:/ads/x.ts"))
        assertTrue(M3u8Purifier.isPathRule("PATH:/ads/x.ts"))
        assertTrue(!M3u8Purifier.isPathRule("ad_"))
        assertEquals("/ads/x.ts", M3u8Purifier.ruleValue("  path:/ads/x.ts  "))
        assertEquals("ad_", M3u8Purifier.ruleValue("  ad_  "))
        assertEquals("path:/ads/x.ts", M3u8Purifier.buildRule("/ads/x.ts", true))
        assertEquals("ad_", M3u8Purifier.buildRule("ad_", false))
        assertTrue(M3u8Purifier.isExtinfRule("EXTINF:广告"))
        assertTrue(M3u8Purifier.isExtinfRule("#EXTINF:广告"))
        assertTrue(M3u8Purifier.isExtinfRule("#EXTINF 广告"))
        assertTrue(!M3u8Purifier.isExtinfRule("ad_"))
        assertEquals("广告", M3u8Purifier.ruleValue("  extinf:广告  "))
        assertEquals("广告", M3u8Purifier.ruleValue("#EXTINF:广告"))
        assertEquals("extinf:广告", M3u8Purifier.buildRule("广告", M3u8Purifier.RULE_EXTINF))
        assertEquals("extinf:广告", M3u8Purifier.buildRule("extinf:广告", M3u8Purifier.RULE_EXTINF))
        assertEquals(M3u8Purifier.RULE_EXTINF, M3u8Purifier.ruleMode("EXTINF:广告"))
        assertTrue(M3u8Purifier.isDomainRule("domain:ads.com"))
        assertTrue(M3u8Purifier.isDomainRule("DOMAIN:ads.com"))
        assertTrue(!M3u8Purifier.isDomainRule("ads.com"))
        assertEquals("ads.com", M3u8Purifier.ruleValue("  domain:ads.com  "))
        assertEquals("domain:ads.com", M3u8Purifier.buildRule("domain:ads.com", M3u8Purifier.RULE_DOMAIN))
        assertEquals(M3u8Purifier.RULE_DOMAIN, M3u8Purifier.ruleMode("domain:ads.com"))
        assertEquals(M3u8Purifier.RULE_KEYWORD, M3u8Purifier.ruleMode("ads.com"))
        assertEquals(M3u8Purifier.RULE_KEYWORD, M3u8Purifier.ruleMode("ad_"))
        // 展示分类：无前缀但形如域名的标「域名」（匹配行为仍是地址子串）
        assertTrue(M3u8Purifier.looksLikeDomain("fqm3u8.cc"))
        assertTrue(M3u8Purifier.looksLikeDomain("p3-cargo.ecombdimg.com"))
        assertTrue(!M3u8Purifier.looksLikeDomain("eklz2yh9"))
        assertTrue(!M3u8Purifier.looksLikeDomain("/ads/"))
        assertTrue(!M3u8Purifier.looksLikeDomain("path:/ads/x.ts"))
    }

    @Test
    fun extinfRuleMatchesSegmentTitleNotUrl() {
        // 广告标记只在 EXTINF 标题里,分片地址毫无特征
        val content = listOf(
            "#EXTM3U",
            "#EXTINF:4,正片", "seg_00001.ts",
            "#EXTINF:5,广告-待删除", "plain_00002.ts",
            "#EXTINF:4,正片", "seg_00003.ts",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        val out = M3u8Purifier.removeCustomFragments(playlistUrl, content, listOf("extinf:广告"))!!
        assertTrue(out.contains("seg_00001.ts"))
        assertTrue(out.contains("seg_00003.ts"))
        assertTrue(!out.contains("plain_00002.ts"))
        assertTrue(!out.contains("广告-待删除"))
        assertEquals(2, out.split("\n").count { it.startsWith("#EXTINF:") })
    }

    @Test
    fun extinfRuleAcceptsFullExtinfTextAndDoesNotMatchUrlOnlyNeedle() {
        val content = listOf(
            "#EXTM3U",
            "#EXTINF:4,正片", "seg_00001.ts",
            "#EXTINF:6,推广活动", "promo_00002.ts",
            "#EXTINF:4,正片", "keep_00003.ts",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        // 用户手输带 #EXTINF: 的完整写法也要认
        val out = M3u8Purifier.removeCustomFragments(
            playlistUrl, content, listOf("#EXTINF:6,推广活动"))!!
        assertTrue(!out.contains("promo_00002.ts"))
        assertTrue(out.contains("keep_00003.ts"))
        assertEquals(2, out.split("\n").count { it.startsWith("#EXTINF:") })

        // 只在这一片的 URL 里出现、EXTINF 里没有的词,不应命中
        assertNull(M3u8Purifier.removeCustomFragments(
            playlistUrl, content, listOf("extinf:promo_00002")))
    }

    @Test
    fun builtInAdRulesHitRealAdShardsAndSpareMainShards() {
        // 暴风系实测：正片 /video/xunqinji/<id>/xxxx.ts，博彩广告 /video/adjump/time/<ts>.ts
        val content = listOf(
            "#EXTM3U",
            "#EXT-X-TARGETDURATION:6",
            "#EXT-X-PLAYLIST-TYPE:VOD",
            "#EXT-X-MEDIA-SEQUENCE:0",
            "#EXTINF:3,", "https://s1.fengbao9.com/video/xunqinji/9667144c290b/0000298.ts",
            "#EXTINF:6,", "https://s1.fengbao9.com/video/adjump/time/17675523364130000001.ts",
            "#EXTINF:6,", "https://s1.fengbao9.com/video/adjump/time/17675523364140000002.ts",
            "#EXTINF:3,", "https://s1.fengbao9.com/video/xunqinji/9667144c290b/0000299.ts",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        val out = M3u8Purifier.removeCustomFragments(
            "https://s1.fengbao9.com/video/xunqinji/index.m3u8", content,
            listOf("adjump", "redtraffic", "p1ayer", "sponsor", "advertisement"))!!
        assertTrue(out.contains("0000298.ts"))
        assertTrue(out.contains("0000299.ts"))
        assertTrue(!out.contains("adjump", ignoreCase = true))
        assertEquals(2, out.split("\n").count { it.startsWith("#EXTINF:") })
    }

    @Test
    fun builtInAdRulesDoNotTouchNormalMainShards() {
        // 内置规则必须是低误伤的独特广告词：正常正片清单（无广告特征）应原样不改写（返回 null）
        val content = listOf(
            "#EXTM3U",
            "#EXT-X-TARGETDURATION:6",
            "#EXT-X-PLAYLIST-TYPE:VOD",
            "#EXT-X-MEDIA-SEQUENCE:0",
            "#EXTINF:4,", "/20261127/ZlGQAni3/2000kb/hls/m0001.ts",
            "#EXTINF:4,", "/20261127/ZlGQAni3/2000kb/hls/m0002.ts",
            "#EXTINF:4,", "/20261127/ZlGQAni3/2000kb/hls/m0003.ts",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        assertNull(M3u8Purifier.removeCustomFragments(
            "https://tsbfask.com:65/20261127/ZlGQAni3/2000kb/hls/index.m3u8", content,
            listOf("adjump", "redtraffic", "p1ayer", "sponsor", "advertisement")))
    }

    @Test
    fun customFragmentsKeepKeyOwnedByFollowingMainSegments() {
        // 广告是首片、AES-128(显式 IV)密钥在广告之前声明且被后续正片共用。
        // 删除广告分片时不能把这条 KEY 一起删掉,否则 main1.ts 失去解密上下文 → 黑屏。
        val content = listOf(
            "#EXTM3U",
            "#EXT-X-VERSION:3",
            "#EXT-X-PLAYLIST-TYPE:VOD",
            "#EXT-X-MEDIA-SEQUENCE:0",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0x00000000000000000000000000000000",
            "#EXTINF:4,", "/ads/ad1.ts",
            "#EXTINF:4,", "main1.ts",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        val out = M3u8Purifier.removeCustomFragments(playlistUrl, content, listOf("path:/ads/ad1.ts"))!!
        assertTrue(!out.contains("ad1.ts"))
        assertTrue(out.contains("main1.ts"))
        // 这条 KEY 属于后续正片,必须保留
        assertTrue(out.contains("METHOD=AES-128"))
    }

    @Test
    fun threeRuleModesCanCoexist() {
        val content = listOf(
            "#EXTM3U",
            "#EXTINF:4,正片", "keep.ts",
            "#EXTINF:4,正片", "promo_extra.ts",
            "#EXTINF:4,推广", "title_ad.ts",
            "#EXTINF:4,正片", "/ads/game.ts?x=1",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        val out = M3u8Purifier.removeCustomFragments(
            playlistUrl, content,
            listOf("promo_", "extinf:推广", "path:/ads/game.ts"))!!
        assertTrue(out.contains("keep.ts"))
        assertTrue(!out.contains("promo_extra.ts"))
        assertTrue(!out.contains("title_ad.ts"))
        assertTrue(!out.contains("/ads/game.ts"))
        assertEquals(1, out.split("\n").count { it.startsWith("#EXTINF:") })
    }
}
