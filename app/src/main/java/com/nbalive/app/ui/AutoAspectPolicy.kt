package com.nbalive.app.ui

/**
 * 「自动」画面档的策略。
 *
 * ## 2026-12-01 重构：自动档恒为 FIT
 *
 * 旧策略按视频/容器比例判定"接近则 ZOOM 铺满、差异大则 FIT"—— 这是错的：
 * ZOOM 必然裁掉画面上下边缘，而比分条就在画面最底部，只要判成 ZOOM 就看不见。
 * 不同比赛源/不同屏幕状态下比例偏差在阈值附近摆动，表现"时好时坏"
 * （用户第 2、3 次反馈）。
 *
 * 新策略：**自动档永远 FIT（完整显示，绝不裁切）**，不看比例、不看时序。
 *  - 比分条 100% 可见；
 *  - 消除 ZOOM/FIT 判定带来的抖动；
 *  - Media3 的 AspectRatioFrameLayout 默认 resizeMode 本就是 FIT，
 *    自动档恒 FIT 意味着即使布局时机竞态失效，画面默认也是完整的 ——
 *    不依赖任何 requestLayout 时序。
 *
 * 用户手动切到「铺满裁切 / 拉伸铺满」仍按意愿执行（原样透传）。
 * 保留 [resolve] 入口，调用点无需改动。
 */
internal object AutoAspectPolicy {

    /**
     * @return 手动档原样返回；[AspectMode.AUTO] 恒为 [AspectMode.FIT]。
     */
    fun resolve(mode: AspectMode, videoAspect: Float, containerAspect: Float): AspectMode =
        if (mode == AspectMode.AUTO) AspectMode.FIT else mode
}
