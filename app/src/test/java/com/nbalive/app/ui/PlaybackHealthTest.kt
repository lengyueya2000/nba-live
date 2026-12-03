package com.nbalive.app.ui

import com.nbalive.app.TestPaths
import com.nbalive.app.GuardSourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放健康度分级（P0-1，2026-12-03 精简）。
 *
 * WebView 移除后只剩 ExoPlayer 主动报错这一个事实信号：
 *  1. 确认失败才到 DEAD，正常是 OK；
 *  2. 小窗处置必须可逆（保留最近任务）；
 *  3. 收窗处置只能走 pipDisposition 这个唯一出口（接线守卫）。
 */
class PlaybackHealthTest {

    @Test
    fun `播放器真实报错才是确认失败`() {
        assertEquals(PlaybackHealth.Level.DEAD, PlaybackHealth.levelOf(confirmedFailure = true))
    }

    @Test
    fun `没有报错时是正常`() {
        assertEquals(PlaybackHealth.Level.OK, PlaybackHealth.levelOf(confirmedFailure = false))
    }

    @Test
    fun `正常状态不收小窗`() {
        assertEquals(
            PlaybackHealth.PipDisposition.NONE,
            PlaybackHealth.pipDisposition(PlaybackHealth.Level.OK),
        )
    }

    @Test
    fun `确认失败收窗但保留最近任务`() {
        assertEquals(
            "不能用 finishAndRemoveTask：那会把任务从最近任务里一并移除，" +
                "用户再也找不到入口",
            PlaybackHealth.PipDisposition.KEEP_RECENTS,
            PlaybackHealth.pipDisposition(PlaybackHealth.Level.DEAD),
        )
    }

    @Test
    fun `确认失败挡住自动进小窗`() {
        assertTrue(PlaybackHealth.blocksAutoEnterPip(PlaybackHealth.Level.DEAD))
        assertFalse(PlaybackHealth.blocksAutoEnterPip(PlaybackHealth.Level.OK))
    }

    // ---------- 接线（B1）：收窗处置只能走 pipDisposition ----------

    @Test
    fun `收小窗的处置权限必须由 pipDisposition 给出`() {
        val body = functionBody(mainActivityCode(), "fun finishPipIfBroken(")
        assertTrue(
            "MainActivity.finishPipIfBroken 函数体里没有 PlaybackHealth.pipDisposition(...)：" +
                "处置权限必须由分级判定给出，不许在 Activity 里另判一遍等级。\n实际函数体：\n$body",
            body.contains("PlaybackHealth.pipDisposition("),
        )
    }

    @Test
    fun `shouldKeepPip 这条死链路不许复活`() {
        val offenders = productionCode()
            .filterValues { it.contains("shouldKeepPip") }
            .keys
            .sorted()
        assertTrue(
            "生产源码里又出现了 shouldKeepPip（命中：$offenders）",
            offenders.isEmpty(),
        )
    }

    @Test
    fun `接线判据自检 能抓体内真实调用且不误报注释与字符串`() {
        val sample = listOf(
            "class Sample {",
            "    fun finishPipIfBroken(level: Int) {",
            "        // 注释里的 PlaybackHealth.pipDisposition( 不算调用",
            "        when (PlaybackHealth.pipDisposition(level)) { else -> Unit }",
            "    }",
            "    fun other() { /* 故意不放 PlaybackHealth.pipDisposition */ }",
            "}",
        ).joinToString("\n")
        val body = functionBody(sample, "fun finishPipIfBroken(")
        assertTrue(
            "自检样本里的真实调用没抓到（判据已退化成摆设）：$body",
            body.contains("PlaybackHealth.pipDisposition("),
        )
        assertTrue(
            "函数体提取吃过了函数结尾：",
            !body.contains("fun other("),
        )

        val commentOnly = listOf(
            "class Sample {",
            "    fun finishPipIfBroken(level: Int) {",
            "        // PlaybackHealth.pipDisposition(level) 只在注释里",
            "        val s = \"PlaybackHealth.pipDisposition(level) 字符串里也不算\"",
            "        Unit",
            "    }",
            "}",
        ).joinToString("\n")
        assertFalse(
            "接线判据命中了注释/字符串里的字面量（剔非代码那一步没生效）",
            functionBody(commentOnly, "fun finishPipIfBroken(")
                .contains("PlaybackHealth.pipDisposition("),
        )
    }

    @Test
    fun `扫描必须真的扫到生产源码`() {
        val files = productionCode()
        assertTrue("只扫到 ${files.size} 个生产文件（应 ≥30）", files.size >= 30)
        assertTrue("没扫到 MainActivity.kt", files.containsKey("MainActivity.kt"))
        assertTrue("没扫到 PipState.kt", files.containsKey("PipState.kt"))
    }

    // ---------------------------------------------------------------

    private fun mainActivityCode(): String = productionCode()["MainActivity.kt"]
        ?: error("找不到 MainActivity.kt（cwd=${cwd()}）")

    /** 生产源码：文件名 → 已剔除注释与字符串的代码（行号不变）。 */
    private fun productionCode(): Map<String, String> =
        productionRoot().walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .associate { it.name to GuardSourceScan.stripNonCode(it.readText()) }

    private fun productionRoot(): File = TestPaths.productionRoot

    private fun functionBody(rawText: String, declaration: String): String {
        val code = GuardSourceScan.stripNonCode(rawText)
        val start = code.indexOf(declaration)
        if (start < 0) error("找不到声明 `$declaration`")
        val open = code.indexOf('{', start)
        if (open < 0) error("`$declaration` 后面找不到函数体起始 `{`")
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return code.substring(open, i + 1)
                }
            }
        }
        error("`$declaration` 的函数体花括号没有配对")
    }

    private fun cwd(): String = File(TestPaths.workingDirPath()).absolutePath
}
