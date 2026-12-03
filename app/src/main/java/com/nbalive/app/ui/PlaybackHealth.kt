package com.nbalive.app.ui

/**
 * 播放健康度的分级判定（纯逻辑，P0-1）。
 *
 * 2026-12-03：WebView 已移除，原来基于"嗅探超时 / WebView 错误码"的
 * 疑似判定与四重过滤一并删除。现在只有 ExoPlayer 主动报错这一个事实信号：
 *  - [Level.DEAD]：确认失败（播放器报错），才允许收掉小窗，且处置可逆（保留最近任务）；
 *  - [Level.OK]：正常。
 *
 * [Level.SUSPECT] 枚举值保留（小窗处置仍按等级分级），但 [levelOf] 不再产生它。
 */
object PlaybackHealth {

    enum class Level {
        /** 一切正常，什么都不做 */
        OK,

        /** 疑似异常（历史枚举值，WebView 移除后 levelOf 不再产生） */
        SUSPECT,

        /** 确认失败（播放器报错而来）：允许收掉小窗 */
        DEAD,
    }

    /**
     * 收掉坏小窗的处置方式。
     *
     * ⚠️ `finishAndRemoveTask()` 会把任务从最近任务里一并移除，单 Activity 应用里
     * 等于用户再也找不到入口。降级为 [KEEP_RECENTS]：`finish()` 只关窗口、
     * 任务留在最近任务里，用户点开还能看到错误页和重试入口。
     */
    enum class PipDisposition { NONE, KEEP_RECENTS }

    /**
     * 把确认失败合成健康等级。
     *
     * @param confirmedFailure 播放器主动报错（事实）
     */
    fun levelOf(confirmedFailure: Boolean): Level =
        if (confirmedFailure) Level.DEAD else Level.OK

    /** 该等级下小窗怎么处置。 */
    fun pipDisposition(level: Level): PipDisposition = when (level) {
        Level.DEAD -> PipDisposition.KEEP_RECENTS
        Level.OK, Level.SUSPECT -> PipDisposition.NONE
    }

    /** 「按 Home 是否还在看视频」里要不要算上这个等级。 */
    fun blocksAutoEnterPip(level: Level): Boolean = level != Level.OK
}
