package com.nbalive.app.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * 播放器浮层专属视觉 token（深色沉浸 / OLED 影音风）。
 *
 * 视频画面上不能直接用 `MaterialTheme.colorScheme` 的卡片色：
 * 那套是给列表卡片设计的，压在 RGB 视频上会糊成一块灰蓝砖。
 * 这里把「视频浮层」这一层单独抽出来，统一给：
 *  - 顶部时钟 / 画质药丸
 *  - 右上画中画 / 全屏 / 锁定按钮
 *  - 底部控制栏 + 功能胶囊
 *  - VOD 进度条 / seek OSD / 亮度音量 OSD
 *  - 死胡同恢复条 / 加载提示
 *
 * 取色来源：ui-ux-pro-max 针对「entertainment video streaming player immersive dark」
 * 给出的 Dark Mode (OLED) 方案 ——  Cinema 深底 + 播放红点缀 + 低白发光 + 高 readability。
 *
 * ⚠️ 只服务视频浮层；视频**下方**的卡片/面板继续使用主题语义槽位
 * （见 Theme.kt 顶部约定）。这些是**装饰层**的色，不是内容层的语义色，
 * 因此不违反 `ThemeSlotTest`「色板对象不得被 theme 外引用」——
 * 本文件位于 theme 包内，且没有直接引用 SportDark/SportLight。
 */
object PlayerVisual {
    /** 浮层文字主色：比纯白略柔，长时间看球不刺眼；对比度仍远高于 4.5:1 */
    val OnVideo: Color = Color(0xFFF5F7FF)

    /** 浮层次要文字（画质、时长、提示） */
    val OnVideoMuted: Color = Color(0xFFC6CEE6)

    /** 药丸 / 圆形按钮的深色底：62% 黑，压任意画面都读得清 */
    val PillBackground: Color = Color.Black.copy(alpha = 0.62f)

    /** 药丸描边：10% 白，界定边界但不抢画面 */
    val PillBorder: Color = Color.White.copy(alpha = 0.10f)

    /** 功能胶囊描边：28% 白（比药丸略强，凸现可点） */
    val ChipBorder: Color = Color.White.copy(alpha = 0.28f)

    /** 功能胶囊按下态底色 */
    val ChipPressed: Color = Color.White.copy(alpha = 0.16f)

    /** 图标圆形按钮底：12% 白 */
    val IconButtonBackground: Color = Color.White.copy(alpha = 0.12f)

    /** 图标圆形按钮按下态 */
    val IconButtonPressed: Color = Color.White.copy(alpha = 0.20f)

    /** 底部控制栏渐变：从透明到 88% 黑，遮住画面最底部保证文字可读 */
    val BottomScrim: Brush = Brush.verticalGradient(
        listOf(Color.Transparent, Color.Black.copy(alpha = 0.88f)),
    )

    /** VOD 进度条底：60% 黑 + 描边 */
    val SeekBarBackground: Color = Color.Black.copy(alpha = 0.60f)

    /** 面板遮罩：56% 黑 */
    val PanelScrim: Color = Color.Black.copy(alpha = 0.56f)

    /** 死胡同恢复条底：86% 黑 */
    val RecoveryBackground: Color = Color.Black.copy(alpha = 0.86f)

    /** 缓冲 / seeking OSD 底：72% 黑 */
    val OsdBackground: Color = Color.Black.copy(alpha = 0.72f)

    /** 触感反馈时长（ms）：87dp 圆不变形，只用颜色/透明度过渡 */
    const val PressFeedbackMs = 120
}

/** 播放器浮层圆角（比列表卡片的小一档，贴画面更精致） */
object PlayerRadius {
    val pill = 12.dp
    val chip = 10.dp
    val panel = 18.dp
}
