package com.nbalive.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 录像（VOD）跨域名 m3u8 的 Referer 判据（2026-12-06）。
 *
 * 根因：xxzb5 录像的 m3u8 是**双层**结构 —— 主清单在 `www.rtmpcdn.com/vodplay/...`，
 * 里面 `#EXT-X-STREAM-INF` 指向**另一个域名** `newtc-vod...123kq.live` 的媒体清单。
 * 该域名要求 Referer 是**它自己**的域名：
 *  - 带 rtmpcdn 的 Referer → 403；
 *  - 带自己的域名 Referer → 200。
 * 原网站能播是因为浏览器对跟随请求发的是当前资源域名的 Referer。
 *
 * App 原来用 `setDefaultRequestProperties` 给所有请求（初始清单/子清单/分片）
 * 设**同一个**初始 Referer → 子清单 403 → 录像放不了。
 *
 * 本判据决定**每个请求**该用哪个 Referer：同域用初始 Referer，跨域用请求 URL 自己的域名。
 */
class VodRefererPolicyTest {

    @Test
    fun `同源请求继续用初始Referer`() {
        val initial = "https://www.rtmpcdn.com/"
        val request = "https://www.rtmpcdn.com/vodplay/32272/abc.m3u8"
        assertEquals(initial, VodRefererPolicy.refererForRequest(initial, request))
    }

    @Test
    fun `跨域名请求改用请求URL自己的域名根`() {
        // 实测：主清单 rtmpcdn.com 的 Referer 对子清单 123kq.live 返回 403，
        // 必须用子清单自己的域名作 Referer 才 200。
        val initial = "https://www.rtmpcdn.com/"
        val child = "https://newtc-vod123ktv.123kq.live/d5ff/xxx/playlist_eof.m3u8?t=1&sign=x"
        assertEquals(
            "https://newtc-vod123ktv.123kq.live/",
            VodRefererPolicy.refererForRequest(initial, child),
        )
    }

    @Test
    fun `分片请求同样按自己域名`() {
        val initial = "https://www.rtmpcdn.com/"
        val segment = "https://newtc-vod123ktv.123kq.live/d5ff/seg/123.ts?sign=y"
        assertEquals(
            "https://newtc-vod123ktv.123kq.live/",
            VodRefererPolicy.refererForRequest(initial, segment),
        )
    }

    @Test
    fun `初始Referer为空时按请求域名`() {
        val request = "https://cdn.example.com/live/a.m3u8"
        assertEquals("https://cdn.example.com/", VodRefererPolicy.refererForRequest(null, request))
        assertEquals("https://cdn.example.com/", VodRefererPolicy.refererForRequest("", request))
    }

    @Test
    fun `无法解析URL时回退初始Referer`() {
        assertEquals(
            "https://www.rtmpcdn.com/",
            VodRefererPolicy.refererForRequest("https://www.rtmpcdn.com/", "not a url"),
        )
        assertNull(VodRefererPolicy.refererForRequest(null, "not a url"))
    }

    @Test
    fun `子域名视为跨域 用请求自己的域名`() {
        // rtmpcdn.com 与 cdn.rtmpcdn.com 是不同 host：后者要求自己的 Referer。
        val initial = "https://www.rtmpcdn.com/"
        val request = "https://cdn.rtmpcdn.com/vod/a.m3u8"
        assertEquals("https://cdn.rtmpcdn.com/", VodRefererPolicy.refererForRequest(initial, request))
    }
}
