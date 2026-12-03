package com.nbalive.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「自动」画面档（2026-11-26 用户需求：针对不同机型做画面自适应）。
 *
 * ## 2026-12-01 修正（第 3 次反馈后重构策略）
 *
 * 旧策略"比例接近 → ZOOM 铺满、差异大 → FIT"是**错的**：
 * ZOOM 必然裁掉画面上下边缘，而比分条就在画面最底部 —— 只要判成 ZOOM，
 * 比分条就一定看不见。不同比赛源/不同屏幕状态下比例偏差会在阈值附近摆动，
 * 于是表现"时好时坏"，正是用户第 2、3 次反馈的现象。
 *
 * 新策略：**自动档恒为 FIT（完整显示，绝不裁切）**，不看比例、不看时序。
 * 这样比分条 100% 可见，且彻底消除 ZOOM/FIT 判定带来的抖动。
 * 更关键：Media3 的 AspectRatioFrameLayout 默认 resizeMode 本就是 FIT，
 * 自动档恒 FIT 意味着即使布局时机竞态失效，画面默认也是完整的 ——
 * 不依赖任何 requestLayout 时序，是架构上最稳的方案。
 * 手动切到铺满裁切/拉伸铺满仍按用户意愿执行。
 */
class AutoAspectPolicyTest {

    @Test
    fun `手动三档原样返回 不受宽高影响`() {
        // 用户手动切到某档后，自动策略必须是透明的：选什么就是什么。
        for (aspect in listOf(0.5f, 1f, 16f / 9f, 2.5f)) {
            assertEquals(AspectMode.FIT, AutoAspectPolicy.resolve(AspectMode.FIT, aspect, 16f / 9f))
            assertEquals(AspectMode.ZOOM, AutoAspectPolicy.resolve(AspectMode.ZOOM, aspect, 16f / 9f))
            assertEquals(AspectMode.FILL, AutoAspectPolicy.resolve(AspectMode.FILL, aspect, 16f / 9f))
        }
    }

    @Test
    fun `自动档 任意比例都完整显示 绝不裁切比分条`() {
        // 这才是核心契约：无论视频/屏幕比例如何，自动档必须完整显示。
        // 覆盖：16:9 视频在 16:9（旧策略判 ZOOM）、20:9（旧判 FIT）、
        // 16.5:9（旧判 ZOOM）、竖屏短视频、正方形、超宽屏等全部组合。
        val videoAspects = listOf(0.3f, 0.6f, 1f, 16f / 9f, 2.2f, 4f)
        val containerAspects = listOf(0.5f, 1f, 16f / 9f, 16.5f / 9f, 20f / 9f, 2.2f, 3f)
        for (v in videoAspects) for (c in containerAspects) {
            assertEquals(
                "自动档在 video=$v container=$c 必须 FIT（完整保住比分条），" +
                    "任何 ZOOM 都会裁掉底部比分条",
                AspectMode.FIT,
                AutoAspectPolicy.resolve(AspectMode.AUTO, v, c),
            )
        }
    }

    @Test
    fun `自动档 比例接近时也绝不铺满 修复时好时坏`() {
        // 这三个比例在旧策略下会判 ZOOM（偏差 <=10%）→ 比分条被裁（"坏"）。
        // 新策略下必须一律 FIT（"好"），消除时好时坏的抖动。
        assertEquals(AspectMode.FIT, AutoAspectPolicy.resolve(AspectMode.AUTO, 16f / 9f, 16.5f / 9f))
        assertEquals(AspectMode.FIT, AutoAspectPolicy.resolve(AspectMode.AUTO, 1f, 0.96f))
        assertEquals(AspectMode.FIT, AutoAspectPolicy.resolve(AspectMode.AUTO, 1f, 1.09f))
        assertEquals(AspectMode.FIT, AutoAspectPolicy.resolve(AspectMode.AUTO, 1f, 1.11f))
        assertEquals(AspectMode.FIT, AutoAspectPolicy.resolve(AspectMode.AUTO, 1f, 0.92f))
        assertEquals(AspectMode.FIT, AutoAspectPolicy.resolve(AspectMode.AUTO, 1f, 0.88f))
    }

    @Test
    fun `自动档 宽高未知时 FIT`() {
        assertEquals(AspectMode.FIT, AutoAspectPolicy.resolve(AspectMode.AUTO, 0f, 16f / 9f))
        assertEquals(AspectMode.FIT, AutoAspectPolicy.resolve(AspectMode.AUTO, 16f / 9f, 0f))
        assertEquals(AspectMode.FIT, AutoAspectPolicy.resolve(AspectMode.AUTO, -1f, 1f))
    }

    @Test
    fun `自动档 永不选 ZOOM 或 FILL 也永不返回 AUTO`() {
        val aspects = listOf(0.3f, 0.8f, 1f, 1.78f, 2.2f, 4f)
        val containers = listOf(0.5f, 1f, 1.78f, 2.2f, 3f)
        for (v in aspects) for (c in containers) {
            val r = AutoAspectPolicy.resolve(AspectMode.AUTO, v, c)
            assertEquals(
                "自动档永远只能是 FIT —— ZOOM 会裁切比分条、FILL 会变形、AUTO 不是最终档位",
                AspectMode.FIT,
                r,
            )
        }
    }
}
