package com.github.tvbox.osc.util.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 外部下载器只认能独立访问的地址:源包在本机代理里的链接必须还原成源站地址,
 * 还原不出就干脆不给(否则息屏后本机服务一停,下载器手里就是死链)。
 */
class DownloadAddressResolverTest {

    @Test
    fun remoteAddressIsReturnedAsIs() {
        val remote = "https://cdn.example/show/index.m3u8?sign=abc"
        val result = DownloadAddressResolver.originOf(remote)
        assertEquals(remote, result?.url)
        assertNull(result?.headers)
    }

    @Test
    fun loopbackProxyIsUnwrappedToOrigin() {
        val result = DownloadAddressResolver.originOf(
            "http://127.0.0.1:9978/proxy?url=https%3A%2F%2Fcdn.example%2Fep1.mp4&do=js")
        assertEquals("https://cdn.example/ep1.mp4", result?.url)
    }

    @Test
    fun proxyHeaderParameterIsCarriedToDownloader() {
        val result = DownloadAddressResolver.originOf(
            "http://127.0.0.1:9979/proxy?url=https%3A%2F%2Fcdn.example%2Fep1.m3u8" +
                "&header=%7B%22Referer%22%3A%22https%3A%2F%2Fsite.example%22%2C%22User-Agent%22%3A%22UA%22%7D")
        assertEquals("https://cdn.example/ep1.m3u8", result?.url)
        assertEquals("https://site.example", result?.headers?.get("Referer"))
        assertEquals("UA", result?.headers?.get("User-Agent"))
    }

    @Test
    fun nestedProxyIsUnwrapped() {
        val inner = "http%3A%2F%2F127.0.0.1%3A9978%2Fproxy%3Furl%3Dhttps%253A%252F%252Fcdn.example%252Fa.mp4"
        val result = DownloadAddressResolver.originOf("http://localhost:9978/proxy?url=$inner")
        assertEquals("https://cdn.example/a.mp4", result?.url)
    }

    @Test
    fun loopbackAddressThatCannotBeUnwrappedIsRejected() {
        // 本地净化清单 / 本地静态文件:离开本机就不再存在
        assertNull(DownloadAddressResolver.originOf("http://127.0.0.1:9978/purify-123.m3u8"))
        // do=py / do=live 这类没有源站参数的本机代理
        assertNull(DownloadAddressResolver.originOf("http://127.0.0.1:9978/proxy?do=py&ext=abc"))
        assertNull(DownloadAddressResolver.originOf("proxy://do=live&type=txt"))
        // 参数里的地址本身还是回环
        assertNull(DownloadAddressResolver.originOf(
            "http://127.0.0.1:9978/proxy?url=http%3A%2F%2F127.0.0.1%2Fproxy%3Fdo%3Djs"))
    }

    @Test
    fun nonHttpDownloadSchemesAreReturnedAsIs() {
        val magnet = "magnet:?xt=urn:btih:abc"
        assertEquals(magnet, DownloadAddressResolver.originOf(magnet)?.url)
        val ed2k = "ed2k://|file|a.mkv|123|ABC|/"
        assertEquals(ed2k, DownloadAddressResolver.originOf(ed2k)?.url)
    }

    @Test
    fun remoteAddressWithRawSpacesIsStillHandedOver() {
        // URI 解析不了(未编码空格),但下载器能自己转义,不该因此不给
        val remote = "https://cdn.example/a b.mp4"
        assertEquals(remote, DownloadAddressResolver.originOf(remote)?.url)
        assertNull(DownloadAddressResolver.originOf("http://127.0.0.1:9978/a b.mp4"))
    }

    @Test
    fun emptyOrUnparsableInputIsRejected() {
        assertNull(DownloadAddressResolver.originOf(null))
        assertNull(DownloadAddressResolver.originOf("   "))
        assertNull(DownloadAddressResolver.originOf("第1集\$https://cdn.example/a.mp4"))
        assertTrue(DownloadAddressResolver.originOf("not a url") == null)
    }
}
