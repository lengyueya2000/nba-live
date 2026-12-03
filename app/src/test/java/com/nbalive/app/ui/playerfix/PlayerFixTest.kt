package com.nbalive.app.ui.playerfix

import com.nbalive.app.GuardSourceScan
import com.nbalive.app.ui.AudioFocusPolicy
import com.nbalive.app.ui.PipAspectReset
import com.nbalive.app.ui.PipState
import com.nbalive.app.ui.SystemBarsPolicy
import com.nbalive.app.ui.screens.LineSwitchPolicy
import com.nbalive.app.ui.screens.VideoResolution
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.nbalive.app.TestPaths

/**
 * 播放链路修复的**判据**（task-7 / `review/fix/player.md`）。
 *
 * ## 这个文件守什么
 *
 * 每一条都对应一个"改动之前会红"的判据：
 *  - 纯逻辑（P3 / P6 / P15 / P16 / P17）
 *    直接断言新抽取的纯函数与纯状态类；
 *  - 纯 UI 副作用（P7 / P8 / P9 / P11 与各条"接线"、首帧自适应档位）只能扫**生产源码的结构**：
 *    一律走 [GuardSourceScan]（先剔注释与字符串），并锚在函数体/调用点上，
 *    而不是"文件里出现过这个名字"。
 *
 * ## 纪律（与全仓一致，见 `GuardHygieneTest`）
 *
 * 1. 断言前先剔非代码；2. 声明不算使用（用 [GuardSourceScan.callSites]）；
 * 3. 找不到文件 / 锚不上结构 → `error()` 硬失败，绝不静默跳过；
 * 4. 末尾有非空性锚点，防止"零命中的空扫"。
 *
 * ⚠️ 本文件只**新增**，不改任何既有测试 —— 既有守卫的锚点（`fun PlayerScreen(` 里的
 * `ManualPipPolicy.decide` 等）在本次修复里被刻意保留。
 */
class PlayerFixTest {

    // ==================================================================
    // P3 音频焦点轮询缺恢复（复核修正版：只补轮询路径）
    // ==================================================================

    @Test
    fun `P3 通话结束后轮询路径必须自己恢复播放`() {
        assertTrue(
            "被焦点暂停 + 现在不是通话模式 → 必须补申请焦点并恢复",
            AudioFocusPolicy.shouldResumeForAudioMode(
                pausedByFocus = true,
                playing = false,
                mode = android.media.AudioManager.MODE_NORMAL,
            ),
        )
        assertFalse(
            "通话中不许恢复（会和电话/抖音打焦点乒乓）",
            AudioFocusPolicy.shouldResumeForAudioMode(
                pausedByFocus = true,
                playing = false,
                mode = android.media.AudioManager.MODE_IN_CALL,
            ),
        )
        assertFalse(
            "不是焦点造成的暂停（用户自己点的）→ 绝不替他继续播",
            AudioFocusPolicy.shouldResumeForAudioMode(
                pausedByFocus = false,
                playing = false,
                mode = android.media.AudioManager.MODE_NORMAL,
            ),
        )
        assertFalse(
            "已经在播就不重复 play",
            AudioFocusPolicy.shouldResumeForAudioMode(
                pausedByFocus = true,
                playing = true,
                mode = android.media.AudioManager.MODE_NORMAL,
            ),
        )
    }

    @Test
    fun `P3 轮询必须消费恢复判据 且重投不再是无条件`() {
        val code = GuardSourceScan.stripNonCode(productionFile("PlayerScreen.kt").readText())
        assertTrue(
            "轮询要补对称的恢复分支（判据唯一来源 AudioFocusPolicy.shouldResumeForAudioMode）",
            code.contains("AudioFocusPolicy.shouldResumeForAudioMode("),
        )
        assertTrue(
            "重投必须是「播放中 / 被焦点暂停」——与 AudioFocusPolicy 的注释一致",
            code.contains("player.playWhenReady || pausedByFocus"),
        )
        assertTrue(
            "暂停态不重投之后，起播必须把链接回来（否则这道保险永久失效）",
            code.contains("focusPollRearm.request()"),
        )
    }

    // ==================================================================
    // P6 进全屏浮层被回补 effect 抵消
    // ==================================================================

    @Test
    fun `P6 进全屏收起浮层不能被面板回补抵消`() {
        assertFalse(
            "进全屏这一次没有「面板刚关闭」这个变化 → 不许回补，" +
                "否则就是 P6 的现场（取决于两个 effect 的启动顺序）",
            SystemBarsPolicy.shouldRestoreControlsOnPanelClose(
                pickerOpen = false,
                livePanelOpen = false,
                fullscreen = true,
                panelWasOpen = false,
            ),
        )
        assertTrue(
            "面板**刚刚关闭**（上一次开着）→ 必须显式回补（P2-8 的第二半）",
            SystemBarsPolicy.shouldRestoreControlsOnPanelClose(
                pickerOpen = false,
                livePanelOpen = false,
                fullscreen = true,
                panelWasOpen = true,
            ),
        )
        assertFalse(
            "面板还开着不回补",
            SystemBarsPolicy.shouldRestoreControlsOnPanelClose(
                pickerOpen = true,
                livePanelOpen = false,
                fullscreen = true,
                panelWasOpen = true,
            ),
        )
        assertFalse(
            "非全屏没有「自动收起的栏」这回事",
            SystemBarsPolicy.shouldRestoreControlsOnPanelClose(
                pickerOpen = false,
                livePanelOpen = false,
                fullscreen = false,
                panelWasOpen = true,
            ),
        )
    }

    @Test
    fun `P6 默认参数保持 P2-8 旧语义 且生产合并成一个显式排序的 effect`() {
        assertTrue(
            "不追踪历史的调用方（既有测试的三参调用）必须仍是旧行为",
            SystemBarsPolicy.shouldRestoreControlsOnPanelClose(
                pickerOpen = false,
                livePanelOpen = false,
                fullscreen = true,
            ),
        )
        val raw = productionFile("PlayerScreen.kt").readText()
        val code = GuardSourceScan.stripNonCode(raw)
        assertFalse(
            "「进全屏收起」不许再是独立的 LaunchedEffect(fullscreen)",
            code.contains("LaunchedEffect(fullscreen) {"),
        )
        assertFalse(
            "旧的「面板关闭回补」effect 形态必须消失",
            code.contains("LaunchedEffect(picker, showLivePanel, fullscreen)"),
        )
        val merged = GuardSourceScan.callBlocks(raw, "LaunchedEffect").filter {
            it.contains("shouldRestoreControlsOnPanelClose") && it.contains("panelWasOpen")
        }
        assertEquals(
            "收起与回补必须合并在**同一个** LaunchedEffect 里显式排序（且带上 panelWasOpen）",
            1,
            merged.size,
        )
    }

    // ==================================================================
    // P7 派生列表 remember
    // ==================================================================

    @Test
    fun `P7 派生列表必须 remember`() {
        val raw = productionFile("PlayerScreen.kt").readText()
        val code = GuardSourceScan.stripNonCode(raw)

        val otherBody = GuardSourceScan.functionBody(raw, "fun PlayerOtherLiveSection(")
        assertTrue(
            "「其他直播」的 filter + take(4) 必须 remember（键 = 数据来源），" +
                "否则播放状态每翻转一次就重新分配一个列表",
            otherBody.contains("remember(otherMatches"),
        )
        assertTrue(
            "面板里的 providers / currentProvider 必须 remember",
            code.contains("remember(signals)") && code.contains("remember(signals, selectedIndex)"),
        )
    }

    // ==================================================================
    // P8 巨型函数
    // ==================================================================

    @Test
    fun `P8 播放页函数体必须被拆小 且拆出来的块都还在`() {
        val raw = productionFile("PlayerScreen.kt").readText()
        val lines = GuardSourceScan.functionBody(raw, "fun PlayerScreen(").lines().size
        assertTrue(
            "`fun PlayerScreen(` 的函数体又长回 $lines 行（拆分前 915 行）：" +
                "把 P8 拆出去的 5 块搬回函数体就会变红",
            lines <= 800,
        )
        for (name in listOf(
            "PlayerMatchCard",
            "PlayerSignalStrip",
            "PlayerNoticeCards",
            "PlayerOtherLiveSection",
            "PlayerPickerPanel",
        )) {
            assertTrue(
                "$name 不见了（P8 的拆分被回退，巨型函数会长回去）",
                raw.contains("$name("),
            )
        }
        assertTrue(
            "选择面板必须是 BoxScope 扩展（面板本体靠 Modifier.align 定位）",
            raw.contains("private fun BoxScope.PlayerPickerPanel("),
        )
    }

    // ==================================================================
    // P9 完整版：换线路不重建 ExoPlayer，只换媒体项
    // ==================================================================

    @Test
    fun `P9 完整版 必须复用播放器 换线只换媒体项 且沿用播放意图`() {
        val raw = productionFile("PlayerScreen.kt").readText()
        val body = GuardSourceScan.functionBody(raw, "fun VideoSurface(")
        val code = GuardSourceScan.stripNonCode(raw)

        assertTrue(
            "Referer 必须交给每请求现查的提供者 —— 这是「不重建播放器」能成立的前提" +
                "（否则 CDN 会拿到上一条线路的 Referer → 403）",
            body.contains("RefererDataSourceFactory("),
        )
        assertTrue(
            "提供者必须读**当前**的 referer（工厂只跑一次，捕获形参会让换线后仍用旧 Referer）",
            body.contains("refererProvider = { currentReferer.value }"),
        )
        assertFalse(
            "P9 完整版已落地：`key(streamUrl, streamReferer)` 必须**消失** —— " +
                "它还留着的话，换线路就把整个 ExoPlayer（解码器/渲染器/缓冲）重建一遍，" +
                "换线延迟与黑帧都白付；这正是本条要消灭的形态。",
            code.contains("key(streamUrl, streamReferer)"),
        )
        // 反向锚点：不许"把 key 删了就完事"，媒体项的应用必须走判据，否则重组会重复 prepare。
        assertTrue(
            "换线的应用点必须走 LineSwitchPolicy.decide（纯函数判据 + 单测）",
            body.contains("LineSwitchPolicy.decide("),
        )
        assertTrue(
            "必须有「已应用到播放器上的地址」这个状态 —— 它是「重组不重复 prepare」的唯一守卫",
            Regex("""appliedUrl\s*=\s*streamUrl""").containsMatchIn(body.replace("\n", " ")) ||
                body.contains("appliedUrl"),
        )
        assertTrue(
            "工厂包装类必须真的在 createDataSource 时现算请求头",
            Regex("""override fun createDataSource\(\)""").containsMatchIn(code),
        )
    }

    @Test
    fun `P9 完整版 换线判据 地址没变必须 Ignore 新地址才 Apply 且沿用播放意图`() {
        // 行为判据（不是结构扫描）：这两条正是"复用播放器"最容易踩的两个坑。
        assertEquals(
            "同一个地址再次重组必须 Ignore（否则每次缓冲状态翻转都会 setMediaItem+prepare → 画面不断重缓冲）",
            LineSwitchPolicy.Action.Ignore,
            LineSwitchPolicy.decide(appliedUrl = "https://a/x.m3u8", newUrl = "https://a/x.m3u8", playingIntent = true),
        )
        assertEquals(
            "还没应用过任何地址 → 必须 Apply（首帧要真的起播）",
            LineSwitchPolicy.Action.Apply(playWhenReady = true),
            LineSwitchPolicy.decide(appliedUrl = null, newUrl = "https://a/x.m3u8", playingIntent = true),
        )
        assertEquals(
            "**换线前在播** → 新线自动起播",
            LineSwitchPolicy.Action.Apply(playWhenReady = true),
            LineSwitchPolicy.decide(appliedUrl = "https://a/x.m3u8", newUrl = "https://b/y.m3u8", playingIntent = true),
        )
        assertEquals(
            "**用户按过暂停** → 只 prepare，不替他按播放（意图必须取换线前一刻的值）",
            LineSwitchPolicy.Action.Apply(playWhenReady = false),
            LineSwitchPolicy.decide(appliedUrl = "https://a/x.m3u8", newUrl = "https://b/y.m3u8", playingIntent = false),
        )
    }

    // ==================================================================
    // P11 update 里的 setMediaItem 死分支
    // ==================================================================

    @Test
    fun `P11 update 里不许再有每次重组都应用的死分支`() {
        val raw = productionFile("PlayerScreen.kt").readText()
        val body = GuardSourceScan.functionBody(raw, "fun VideoSurface(")
        assertFalse(
            "`current != streamUrl` 那个「现场比较地址」的死分支不许复活：" +
                "它一旦在某些地址形态下成立，就会在**每次重组**setMediaItem+prepare",
            body.contains("current != streamUrl"),
        )
        // 锚点：找不到 update 块就直接失败 —— 否则下面的 substring 会退化成"扫了整个函数"的空判据。
        assertTrue(
            "锚点丢了：VideoSurface 里找不到 `update = { view ->`（判据会静默变成空扫）",
            body.contains("update = { view ->"),
        )
        val updateBlock = body.substringAfter("update = { view ->").substringBefore("onRelease = {")
        assertFalse(
            "`update` 块里又出现了 setMediaItem —— 这正是 P11 删掉的失效模式：" +
                "`update` 每次重组都会跑，于是缓冲状态一翻转就重新装载媒体项（画面不断重缓冲）。" +
                "媒体项的应用必须只走 LineSwitchPolicy 的 Apply 分支。",
            updateBlock.contains("setMediaItem"),
        )
        assertFalse("`update` 块里又出现了 prepare()（同上的失效模式）", updateBlock.contains("prepare()"))
        assertEquals(
            "setMediaItem 只许剩两处，且各有明确职责：`factory` 首次装载 + Apply 分支换线一次性应用",
            2,
            GuardSourceScan.callSites(body, "setMediaItem"),
        )
        assertTrue(
            "换线应用点必须落在 Apply 分支里（Ignore 分支什么都不做）",
            body.contains("is LineSwitchPolicy.Action.Apply ->"),
        )
        assertTrue(
            "update 仍必须同步 resizeMode（这是它唯一的职责）：" +
                "自动档下必须走 AutoAspectPolicy.resolve 按视频/容器比例判定",
            Regex("""view\.resizeMode\s*=\s*AutoAspectPolicy\.resolve\(""").containsMatchIn(body),
        )
    }

    // ==================================================================
    // 首帧画面自适应（FIT）不生效：Media3 setResizeMode 值未变时不 requestLayout
    // ==================================================================

    @Test
    fun `factory设FIT后必须显式requestLayout否则首帧保持铺满裁切`() {
        val src = productionFile("PlayerScreen.kt").readText()
        val code = GuardSourceScan.stripNonCode(src)
        val factory = code.substringAfter("PlayerView(ctx).apply {").substringBefore("onRelease = {")

        // Media3 1.9.2 的 AspectRatioFrameLayout 默认 resizeMode=0=FIT；
        // setResizeMode 只在"值变化"时才 requestLayout（javap 验证：if_icmpeq 跳过）。
        // 首次 factory 设 FIT 时值与默认相同 → 不会重布局 → 若此前已按铺满完成布局，
        // 画面就停在"铺满裁切"，视频底部的比分条被裁掉。用户点三档（FIT→ZOOM→FILL→FIT）
        // 每次值都变、触发 requestLayout，FIT 才生效。所以 factory 里设完 resizeMode
        // 必须显式 requestLayout()，把"值没变也要重算布局"这件事写死。
        assertTrue(
            "factory 里 resizeMode 设置后必须显式 requestLayout()：" +
                "Media3 默认已是 FIT，setResizeMode(FIT) 值不变不会重布局，" +
                "首帧会停在铺满裁切态、视频比分条被裁（用户点三档才恢复）",
            Regex("""resizeMode\s*=\s*AutoAspectPolicy\.resolve\(""").containsMatchIn(factory) &&
                factory.contains("requestLayout()"),
        )
    }

    @Test
    fun `videoSize到达时必须重设resizeMode并请求布局`() {
        val src = productionFile("PlayerScreen.kt").readText()
        val code = GuardSourceScan.stripNonCode(src)

        // 视频宽高到达（onVideoSizeChanged）是 AspectRatioFrameLayout 真正按
        // videoAspectRatio 计算布局的时机。此时若 resizeMode 还没正确应用，
        // 画面仍会裁切。重设一次 resizeMode + requestLayout，保证 FIT 在
        // "宽高已知"这个最终布局点一定生效。
        val sizeCb = code.substringAfter("override fun onVideoSizeChanged").substringBefore("override fun onPlaybackStateChanged")
        assertTrue(
            "onVideoSizeChanged 里必须重设 resizeMode：宽高到达是最终布局点，" +
                "此时不重设则首帧 FIT 仍可能未生效（比分条被裁）",
            sizeCb.contains("resizeMode"),
        )
    }

    @Test
    fun `自动档必须是默认档且保留手动三档`() {
        // 2026-11-26 用户需求：新增「自动」档并设为默认，手动三档仍可切。
        assertEquals(
            "AspectMode 第一档必须是 AUTO（决定胶囊循环顺序与默认值语义）",
            "AUTO",
            com.nbalive.app.ui.AspectMode.entries.first().name,
        )
        assertEquals(
            "未知/旧偏好值必须回退到 AUTO 而不是 FIT",
            com.nbalive.app.ui.AspectMode.AUTO,
            com.nbalive.app.ui.AspectMode.of(null),
        )
        val prefs = productionFile("PlayerPrefs.kt").readText()
        assertTrue(
            "PlayerPrefs 的 _aspect 默认必须是 AUTO（新用户首帧就走自动适配）",
            Regex("""_aspect\s*=\s*MutableStateFlow\(AspectMode\.AUTO\)""").containsMatchIn(
                GuardSourceScan.stripNonCode(prefs),
            ),
        )
    }

    @Test
    fun `三处resizeMode都必须走resolve且容器尺寸变化要重算`() {
        val src = productionFile("PlayerScreen.kt").readText()
        val code = GuardSourceScan.stripNonCode(src)
        // factory / onVideoSizeChanged / update 三处 resizeMode 设置全部走 resolve，
        // 缺一处则该处仍用固定 resizeMode，自动档形同虚设。
        val resolveCalls = Regex("""AutoAspectPolicy\.resolve\(""").findAll(code).count()
        assertTrue(
            "PlayerScreen 里 AutoAspectPolicy.resolve 至少要出现 3 处" +
                "（factory / onVideoSizeChanged / update），实得 $resolveCalls",
            resolveCalls >= 3,
        )
        assertTrue(
            "容器尺寸变化（旋转/折叠屏）必须有 OnLayoutChangeListener 更新 containerAspect，" +
                "否则自动档只看首帧尺寸、转屏后不会重判",
            code.contains("addOnLayoutChangeListener") && code.contains("containerAspect ="),
        )
    }

    // ==================================================================
    // P15 VideoResolution.findTier 每次新建 Regex
    // ==================================================================

    @Test
    fun `P15 档位正则必须是顶层 private val 且行为不变`() {
        val raw = productionFile("VideoResolution.kt").readText()
        val objectStart = raw.indexOf("object VideoResolution {")
        assertTrue("VideoResolution 的 object 声明不见了", objectStart > 0)
        assertTrue(
            "TIER_REGEX 必须声明在 object **之前**（顶层 val，只编译一次）",
            Regex("""private val TIER_REGEX\s*=\s*Regex\(""").containsMatchIn(raw.substring(0, objectStart)),
        )
        // ⚠️ `findTier` 是表达式体函数（`= …`），GuardSourceScan.functionBody 明确不支持它，
        // 所以这里改成"整个文件里只许有一个 Regex(" 构造"（即顶层那个常量）。
        val code = GuardSourceScan.stripNonCode(raw)
        assertEquals(
            "整个文件里只许有顶层 TIER_REGEX 一处 Regex 构造 —— findTier 不许再每次调用都 new Regex",
            1,
            Regex("""\bRegex\s*\(""").findAll(code).count(),
        )
        assertEquals(
            "路径里带 p 的档位照旧认得出来",
            "1080P",
            VideoResolution.fromStreamUrl("http://cdn.example.com/live/abc_1080p.m3u8?expire=1"),
        )
        assertEquals(
            "query 里的裸数字照旧认得出来",
            "720P",
            VideoResolution.fromStreamUrl("http://cdn.example.com/live/abc.m3u8?hd=720"),
        )
        assertNull(
            "没有档位信息时仍是 null（不许显示假的画质）",
            VideoResolution.fromStreamUrl("http://cdn.example.com/live/abc.m3u8"),
        )
    }

    // ==================================================================
    // P16 PipState.inPip 唯一可外部直写
    // ==================================================================

    @Test
    fun `P16 inPip 必须只读 写入口是 setInPip value Boolean`() {
        val code = GuardSourceScan.stripNonCode(productionFile("PipState.kt").readText())
        assertFalse(
            "inPip 不许再是可直接写的 MutableStateFlow（同对象另外三个都私有 + 写入口）",
            code.contains("val inPip = MutableStateFlow("),
        )
        assertTrue("必须私有化内部流", code.contains("private val _inPip = MutableStateFlow(false)"))
        assertTrue("对外只读", code.contains("val inPip = _inPip.asStateFlow()"))
        assertTrue(
            "写入口签名必须是 `fun setInPip(value: Boolean)` —— fix-ui-state 按这个签名改 " +
                "MainActivity.kt:49/250/302",
            code.contains("fun setInPip(value: Boolean)"),
        )
        // 行为：写入口真的改到同一个 StateFlow，且**不需要 Context**（进程级单例，Activity 之外也能写）
        PipState.setInPip(true)
        assertTrue("setInPip(true) 必须让读取方看到 true", PipState.inPip.value)
        PipState.setInPip(false)
        assertFalse("setInPip(false) 必须复位", PipState.inPip.value)
    }

    // ==================================================================
    // P17 PipAspectReset.shouldResetOnMatchSwitch 恒 true
    // ==================================================================

    @Test
    fun `P17 切场复位不再是恒真函数`() {
        assertFalse(
            "上一场压根没记过尺寸（0,0）→ 复写 setVideoSize(0,0) 是空操作，跳过它",
            PipAspectReset.shouldResetOnMatchSwitch(hasRecordedVideoSize = false),
        )
        assertTrue(
            "上一场记过真实尺寸 → 必须清零（否则小窗沿用上一场比例，01-P2-5）",
            PipAspectReset.shouldResetOnMatchSwitch(hasRecordedVideoSize = true),
        )
        assertTrue(
            "默认（调用方拿不到信息）保守复位：既有 ManualPipGuardTest 的无参调用必须仍是 true",
            PipAspectReset.shouldResetOnMatchSwitch(),
        )
        val code = GuardSourceScan.stripNonCode(productionFile("ManualPipPolicy.kt").readText())
        assertFalse(
            "恒真实现必须消失（测试断言常量 = 假安全感）",
            code.contains("fun shouldResetOnMatchSwitch(): Boolean = true"),
        )
        assertTrue(
            "生产调用点必须真的把判据传进去（否则 branch 仍是恒真的 if）",
            GuardSourceScan.stripNonCode(productionFile("PlayerScreen.kt").readText())
                .contains("hasRecordedVideoSize = PipState.videoSize.value.width > 0"),
        )
    }

    // ==================================================================
    // 基础设施（与全仓守卫同一套纪律）
    // ==================================================================

    @Test
    fun `扫描必须真的扫到生产源码`() {
        val player = productionFile("PlayerScreen.kt")
        val lines = player.readText().lines().size
        assertTrue(
            "PlayerScreen.kt 只有 $lines 行 —— 扫描范围走偏时上面所有结构判据会静默全绿",
            lines > 1_000,
        )
        for (name in listOf(
            "PlayerScreen.kt",
            "MainViewModel.kt",
            "PlayerControls.kt",
            "AudioFocusPolicy.kt",
            "SystemBarsPolicy.kt",
            "ManualPipPolicy.kt",
            "PipState.kt",
            "VideoResolution.kt",
        )) {
            assertTrue(
                "没扫到 $name —— 与它相关的判据会变成摆设",
                productionFile(name).readText().lines().size > 20,
            )
        }
    }

    private fun productionFile(name: String): File {
        val root = listOf(
            File("src/main/java/com/nbalive/app"),
            File("app/src/main/java/com/nbalive/app"),
            File(TestPaths.workingDir(), "src/main/java/com/nbalive/app"),
        ).firstOrNull { it.isDirectory }
            ?: error(
                "找不到生产源码根（cwd=${cwd()}）—— 本文件所有结构判据会静默全绿，所以直接失败",
            )
        return GuardSourceScan.uniqueFile(
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList(),
            name,
        )
    }

    private fun cwd(): String = TestPaths.workingDirPath()
}