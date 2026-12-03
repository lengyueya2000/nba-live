package com.nbalive.app.ui

/**
 * 播放页浮层的显隐判定（纯逻辑）。
 *
 * 把 Compose 里的 `if (fullscreen && !inPip && controlsVisible && !webFullscreen)`
 * 这类散在布局代码里的条件提出来，为的是能单测 ——
 * 浮层显隐是用户最能直接感知的行为，而它此前的规则只活在
 * `PlayerScreen` 的组合表达式里，改了没有任何测试会红。
 *
 * 典型后果就是 v1.2.9 之后的回归：`webFullscreen` 被塞进底部栏条件，
 * 网页兜底全屏时底部按钮整个消失，用户失去换源/换线路能力。
 */
object PlayerControls {

    /**
     * 底部控制栏是否显示。
     *
     * 规则：
     *  - 只在**全屏**且不在画中画时显示（非全屏时信号列表就在页面上）
     *  - 跟随浮层显隐（单击切换、10 秒无操作自动收起）
     *  - 锁定时隐藏（防误触）
     *
     * ⚠️ **不区分直连与网页兜底**：两条路径都必须有按钮。
     * 早先按 `streamUrl == null` 排除网页线路，理由有两条且都不成立：
     *  1) 源站 H5 播放器自带底部控制条 —— 实测它在 WebView 内部，
     *     我们的浮层画在它之上，两条各在各的层，源站那条仍可点；
     *  2) 网页路径没法接管点击收起浮层 —— v1.2.8 起已支持。
     * 而排除的代价是用户在网页线路里完全无法操作（换源/换线路/重连）。
     *
     * 2026-12-03：WebView 已移除，原来用于"文档化两条路径"的
     * streamUrl / webFallbackUrl 占位参数一并删除（只剩直连一条路径）。
     */
    fun shouldShowBottomBar(
        fullscreen: Boolean,
        inPip: Boolean,
        controlsVisible: Boolean,
        locked: Boolean,
    ): Boolean = fullscreen && !inPip && controlsVisible && !locked

    /**
     * 底部「画面 自动/自适应/铺满裁切/拉伸铺满」胶囊是否显示。
     *
     * ## 为什么网页路径要隐藏它（P2-11）
     *
     * `aspectMode` 只被传给了直连路径的 `PlayerView.resizeMode`；
     * 网页路径的 WebView 尺寸被硬编码成 16:9 内接矩形
     * （[webViewSizeForAspect] 调用点传的是固定的 `16f / 9f`），
     * 完全没读 `aspectMode`。
     *
     * 结果是：用户在网页线路全屏里点「画面」，胶囊文字从「自适应」
     * 切到「铺满裁切」再到「拉伸铺满」，**画面毫无变化**。
     * 更糟的是这个选择会被 `PlayerPrefs.setAspect` 持久化 ——
     * 之后进直连线路才突然生效，用户会认为"这个按钮有时灵有时不灵"。
     *
     * 三档里最差的就是"显示了三档但不生效"，所以网页路径直接不渲染。
     * 网页路径的画面缩放由源站 H5 播放器自己决定，我们改不了，
     * 假装能改只会误导用户。
     *
     * @param streamUrl 直连 m3u8 地址（null = 走网页兜底）
     */
    fun shouldShowAspectChip(streamUrl: String?): Boolean = streamUrl != null

    /**
     * 可拖拽进度条是否显示（2026-11-25 录像 VOD 需求）。
     *
     * ⚠️ **直播恒 false** —— 用户明确要求直播播放器不出现进度条/拖拽：
     * 直播流没有「总时长」，拖到所谓进度条中段只会把播放器跳到一个无意义的位置，
     * 甚至跳离直播边缘。判据第一项必须是 [isVod]，任何直播路线都进不来。
     *
     * 录像也只在**全屏直连**时画：竖屏保持原样（用户选「仅全屏显示」），
     * 网页兜底由源站播放器自己管，我们的 seek 只接了 ExoPlayer。
     */
    fun shouldShowSeekBar(
        isVod: Boolean,
        streamUrl: String?,
        fullscreen: Boolean,
        inPip: Boolean,
    ): Boolean = isVod && streamUrl != null && fullscreen && !inPip

    /** 录像位置上报历史的节流间隔（播放器轮询 400ms，写盘每 5 秒一次）。 */
    const val REPLAY_PROGRESS_REPORT_INTERVAL_MS = 5_000L

    /** 播放进度时间文案：`mm:ss`，超过一小时用 `h:mm:ss`。负数按 0 处理。 */
    fun formatPlaybackTime(positionMs: Long): String {
        if (positionMs <= 0L) return "00:00"
        val totalSec = positionMs / 1000L
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L
        val mm = minutes.toString().padStart(2, '0')
        val ss = seconds.toString().padStart(2, '0')
        return if (hours > 0L) "$hours:$mm:$ss" else "$mm:$ss"
    }
}
