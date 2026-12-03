package com.nbalive.app.ui

/**
 * 单调时钟抽象（毫秒）：播放链路里所有"计时 / 复位"类判据都通过它取时刻，
 * 便于 JVM 单测注入假时钟。
 *
 * 默认实现必须是单调时钟：`SystemClock.elapsedRealtime()` 不受用户改系统时间 /
 * 跨时区影响。换成墙钟时，用户调一次时间就可能让计时永远不到点或立刻到点。
 */
internal fun interface PlayerClock {

    /** 当前单调时刻（毫秒）。 */
    fun nowMs(): Long

    companion object {
        /** 默认实现：单调时钟（`android.os.SystemClock.elapsedRealtime()`）。 */
        val System: PlayerClock = PlayerClock { android.os.SystemClock.elapsedRealtime() }
    }
}
