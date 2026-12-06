package com.nbalive.app.ui

/**
 * 录像（VOD）跨域名 m3u8 的 Referer 判据（2026-12-06）。
 *
 * xxzb5 录像的 m3u8 是双层结构：主清单在 `www.rtmpcdn.com/vodplay/...`，
 * 里面指向另一个域名 `newtc-vod...123kq.live` 的媒体清单。后者要求 Referer
 * 是它自己的域名 —— 带主清单域名的 Referer 返回 403（实测），带自己域名才 200。
 * 原网站能播是因为浏览器对跟随请求发的是当前资源域名的 Referer。
 *
 * App 原来用 `setDefaultRequestProperties` 给所有请求设同一个初始 Referer，
 * 子清单请求因此被 403。本判据按**每个请求 URL 的域名**决定 Referer：
 *  - 请求域名与初始 Referer 域名相同 → 沿用初始 Referer；
 *  - 不同（子清单/分片跨域名）→ 用请求 URL 自己的域名根；
 *  - 初始 Referer 为空 → 用请求域名根；
 *  - URL 解析不了 → 回退初始 Referer（不制造更坏的值）。
 *
 * 纯函数，可在 JVM 单测覆盖。
 */
internal object VodRefererPolicy {

    /**
     * @param initialReferer 初始 m3u8 的 Referer（可能为空）
     * @param requestUrl 当前实际请求的 URL（初始清单 / 子清单 / 分片）
     * @return 该请求应使用的 Referer
     */
    fun refererForRequest(initialReferer: String?, requestUrl: String): String? {
        val requestHost = hostOf(requestUrl)
        val initialHost = initialReferer?.let(::hostOf)

        if (requestHost == null) return initialReferer
        val requestRoot = rootOf(requestUrl, requestHost) ?: return initialReferer

        // 初始 Referer 为空，或请求域名与初始域名不同 → 用请求自己的域名根。
        if (initialHost == null || initialHost != requestHost) return requestRoot
        return initialReferer
    }

    private fun hostOf(url: String): String? = runCatching {
        java.net.URI(url).host?.lowercase()?.takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun rootOf(url: String, host: String): String? = runCatching {
        val scheme = java.net.URI(url).scheme?.lowercase() ?: "https"
        "$scheme://$host/"
    }.getOrNull()
}
