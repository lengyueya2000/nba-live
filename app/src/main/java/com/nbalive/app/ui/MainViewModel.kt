package com.nbalive.app.ui

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nbalive.app.BuildConfig
import com.nbalive.app.data.model.League
import com.nbalive.app.data.model.Match
import com.nbalive.app.data.model.MatchStatus
import com.nbalive.app.data.model.MatchStatusClock
import com.nbalive.app.data.model.Provider
import com.nbalive.app.data.model.ReplayItem
import com.nbalive.app.data.model.StreamSource
import com.nbalive.app.data.model.isDirectHls
import com.nbalive.app.data.remote.EspnScoreboard
import com.nbalive.app.data.remote.FetchResult
import com.nbalive.app.data.remote.HttpClient
import com.nbalive.app.data.remote.ReleaseRepository
import com.nbalive.app.data.remote.debugLog
import com.nbalive.app.data.repository.MatchRepository
import com.nbalive.app.data.repository.ScoreboardRepository
import com.nbalive.app.data.remote.StreamUrlResolver
import com.nbalive.app.data.remote.safeLogWarn
import com.nbalive.app.data.remote.safeMessage
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 页面路由 */
enum class Route { LIST, DETAIL, PLAYER }

/**
 * 列表页状态（U6：标 `@Immutable`）。
 *
 * ⚠️ 含 `List`/`Map` 字段，而它们是**接口**类型：不标注时 Compose 会把整个类
 * 推断为 unstable，以它为参数的 composable 无法进入 skip 路径 —— 任何父级失效
 * 都要重跑它的函数体。数据层（`Match`/`StreamSource`）早就用了同一手段，
 * 这里的字段都是构造时一次性算出来的派生值，标注是诚实的。
 */
@Immutable
data class MatchListUiState(
    /** 首载中（还没有任何数据）：整屏 loading */
    val loading: Boolean = true,
    /** 刷新中（已有数据）：保留旧列表，只在角落显示进度，不闪空 */
    val refreshing: Boolean = false,
    val error: String? = null,
    val matches: List<Match> = emptyList(),
    val selectedLeague: League = League.ALL,
    /**
     * "部分数据源不可用"的提示（P1-2）。
     *
     * 与 [error] 的区别：error 是整页失败（没有数据可展示），
     * 这里是有数据、但缺了一部分。原来单源失败只写一行 Log.w，
     * 用户只看到"场次变少了"，完全不知道是某个源挂了 ——
     * 静默缺数据比明确报错更难排查。
     */
    val partialError: String? = null,
) {
    /** 列表是否正忙（首载或刷新中）：供刷新按钮显示进度 */
    val busy: Boolean get() = loading || refreshing

    /**
     * 按联赛筛选后的列表。
     *
     * ⚠️ 用 `val` 而不是 `get()`：
     * 原来写成 getter 的话，每次读取都新建一个 List —— 而界面在每次重组时
     * 都会读它，等于每帧都在分配。上百场比赛时这是实打实的 GC 压力。
     * data class 的属性在构造时求值一次，列表变了会重新构造整个 state。
     */
    val visibleMatches: List<Match> = when (selectedLeague) {
        League.ALL -> matches
        League.NBA -> matches.filter { it.league == League.NBA }
        League.CBA -> matches.filter { it.league == League.CBA }
        // ⚠️ 这个分支实际走不到（review/02-data.md P2-13）：
        // merge 里已经 `filter { it.league in League.supported }`，
        // supported = {NBA, CBA}，所以 OTHER 场次根本进不了 matches。
        // 保留它是**防御性兜底**：哪天 merge 的过滤放宽（比如产品要展示
        // "其他联赛"），这里不会静默漏掉；League.filters 目前也不含 OTHER，
        // 所以 UI 上暴露不到这个筛选。删掉它反而会在那天变成编译错误之外的空列表。
        League.OTHER -> matches.filter { it.league == League.OTHER }
    }

    /** 各联赛的场次数（联赛筛选胶囊上的角标） */
    val counts: Map<League, Int> = mapOf(
        League.ALL to matches.size,
        League.NBA to matches.count { it.league == League.NBA },
        League.CBA to matches.count { it.league == League.CBA },
        // 同上：merge 已过滤 OTHER，这里恒为 0；保留以与 visibleMatches 对齐
        League.OTHER to matches.count { it.league == League.OTHER },
    )
}

/** 录像页状态（2026-11-25 新增）。 */
@Immutable
data class ReplayUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val items: List<ReplayItem> = emptyList(),
    val error: String? = null,
    /** 录像页选中的日期（最近 30 天）；切换后按此日期重新拉窗口赛程。 */
    val selectedDate: LocalDate = LocalDate.now(MatchStatusClock.SOURCE_ZONE),
)

/** 详情页状态（U6：标 `@Immutable`，理由见 [MatchListUiState]）。 */
@Immutable
data class MatchDetailUiState(
    val match: Match? = null,
    val signals: List<StreamSource> = emptyList(),
    val loadingSignals: Boolean = false,
    /** 拉信号失败的原因；null 表示没有错误（加载中/空列表是另外的分支） */
    val error: String? = null,
)

/** 播放页状态（U6：标 `@Immutable`，理由见 [MatchListUiState]）。 */
@Immutable
data class PlayerUiState(
    val match: Match? = null,
    val signals: List<StreamSource> = emptyList(),
    val selectedIndex: Int = 0,
    val resolving: Boolean = false,
    /** 已解析出的直连 m3u8（ExoPlayer 播放） */
    val streamUrl: String? = null,
    /** 拉流所需 Referer（源站有防盗链） */
    val streamReferer: String? = null,
    /**
     * 是否录像回放（VOD）。只有 `playReplay()` 置 true；直播恒 false。
     * 播放器据此**仅对录像**画可拖拽进度条，直播永远不画（避免误触跳离直播边缘）。
     */
    val isVod: Boolean = false,
    /**
     * 录像续播的起始位置（毫秒）。0 = 从头播；>0 时播放器在媒体就绪后 seekTo。
     * 只有 VOD 会用到；直播恒 0。
     */
    val initialSeekMs: Long = 0L,
    val errorMessage: String? = null,
    /**
     * 是否处于**彻底播不出来**的状态。
     *
     * ⚠️ 不能只靠 [errorMessage] 判断：它同时承担两种语义 ——
     *  1) 过渡提示："直连线路不可用，已自动切换到 信号2"（切换后照样能播）
     *  2) 彻底失败："网络错误"（画面是死的，看不了）
     * 老代码把小窗判定挂在"有没有流地址"上（[PipState.shouldAutoEnterPip] 的
     * hasStream），于是这条链出了回归（v1.2.8 实测）：播放页显示「网络错误」，
     * 按 Home 仍弹出小窗，里面就是那句点不动的错误提示。
     * 有了这个标志，**"在播"的判定只认它**。
     */
    val playbackDead: Boolean = false,
    /**
     * 是否处于**疑似异常**状态（P0-1）。
     *
     * ⚠️ 与 [playbackDead] 严格分开，区别在**判据的来源**：
     *  - `playbackDead` = 播放器自己报的错（事实）→ 允许收掉小窗；
     *  - `playbackSuspect` = 嗅探超时这类**推断** → 只显示提示、停自动进小窗，
     *    **绝不**触发关闭类的处置。
     *
     * 分不开的后果就是 v1.2.12 之前那条链：判据是推断，处置却是
     * `finishAndRemoveTask()`（不可逆）。MSE/`blob:` 播放、m3u8 地址不带
     * `.m3u8` 字面量、弱网首帧 > 25 秒 —— 这三种正常在播的情况都会被误判，
     * 用户正在看的小窗连同整个任务一起消失，找都找不回来。
     */
    val playbackSuspect: Boolean = false,
    /**
     * 死胡同去重账（WebView 残留字段，2026-12-03 移除 WebView 后已无实际消费者，
     * 随线路切换/返回复位）。保留字段仅为兼容既有状态写入，待后续清理。
     */
    val deadEndHandled: Boolean = false,
    /**
     * 错误提示的自增序号。
     *
     * 界面用它当 LaunchedEffect 的 key：只拿 [errorMessage] 当 key 时，
     * 同样的文案连着报两次，StateFlow 会合并相等值 → 第二次不再弹提示。
     */
    val errorId: Long = 0,
    /**
     * 「用户要求重连」的自增意图序号。
     *
     * ⚠️ 为什么需要它（2026-11-17「视频播放失败时，有时候刷新没反应」）：
     * [MainViewModel.reconnect] 只是再调一次 `play(selectedIndex)`，而重新解析出的
     * 地址可能逐字不变（直播 m3u8 签名在有效期内复用）。StateFlow / Compose
     * 快照会把「变了又变回来」合并掉，界面若只看地址判"没变化"就什么都不做。
     *
     * 所以重连必须表达成一次**意图**，而不是一个地址：界面把它进 effect key，
     * 并在本轮未消费时强制重投一次。序号只在点击那一次生效，
     * 重组仍不会重复 prepare（P9 / P11 的原意不变）。
     */
    val reconnectNonce: Long = 0,
)

class MainViewModel(
    /**
     * ⚠️ 用**进程级单例**而不是每次 new：
     * MatchRepository 持有详情页 TTL 缓存（省源站请求的关键），
     * 每次 new 一个就等于每次都从零开始缓存 ——
     * 用户在"列表 → 详情 → 播放页 → 返回"之间往返，
     * ViewModel 重建就把缓存丢了，同一个详情页要重复拉。
     */
    private val repository: MatchRepository = MatchRepository.shared,
    /**
     * 列表加载入口（**测试专用**覆盖点）。
     *
     * 非 null 时优先于 [loadOutcome]：测试注入它以可控地驱动刷新时序（全程不触网）。
     * 生产路径传 null，走 [loadOutcome] 拿完整结果。
     */
    private val loadMatches: (suspend () -> Result<List<Match>>)? = null,
    /**
     * 带"哪些源失败了"的加载入口（P1-2）。
     *
     * 生产默认走它：单源失败不再是只写一行 Log.w 的静默缺数据，
     * 调用方能把"JRS 源暂时不可用，仅显示部分场次"如实告诉用户。
     *
     * ⚠️ `forceRefresh` 必须一路传下去（fix-data 的 30 秒列表短缓存，D5）：
     * 只收 `enabled` 时用户下拉刷新会拿到最多 30 秒前的列表 ——
     * 用户的显式操作被缓存吞掉，是这一轮引入的回归。
     *  - 下拉刷新 / 顶栏刷新 / 「重试」按钮 / 换数据源 → `true`
     *  - 冷启动与进程重建恢复 → `false`（命中缓存连一次 HTTP 都不发）
     */
    private val loadOutcome: suspend (Set<Provider>, Boolean) -> MatchRepository.LoadOutcome =
        { enabled, forceRefresh ->
            repository.loadMatchesOutcome(enabled = enabled, forceRefresh = forceRefresh)
        },
    /** 录像加载入口（测试注入，覆盖空/失败时序；生产走 [MatchRepository.loadReplays]）。 */
    private val reloadReplays: suspend (LocalDate) -> List<ReplayItem> =
        { date -> repository.loadReplays(date = date) },
    /**
     * 信号加载入口。测试注入它以驱动"进场期间返回/抛异常"等时序，
     * 也覆盖 loadSignals 的取消与失败路径（与 [loadMatches] 同一个理由）。
     */
    private val loadSignals: suspend (Match) -> MatchRepository.Detail = { repository.loadSignals(it) },
    /**
     * 直连接解入口。测试注入它以覆盖故障切换状态机，
     * 以及"畸形地址抛异常时必须落错误态而不是闪退"这条契约。
     */
    private val resolveStream: suspend (StreamSource) -> StreamUrlResolver.Resolved? = {
        repository.resolveStream(it)
    },
    /**
     * 跨进程重建用的存档（review/03-ui.md P2-2）。
     *
     * ⚠️ **生产必须注入真正接了 SavedStateRegistry 的 handle**
     * （MainActivity 里 `createSavedStateHandle()`）。这个默认值只是为了
     * 不强迫既有测试改构造调用；用默认值 = 持久化静默失效（测试全绿、
     * 线上重建照旧掉回列表）—— 所以源码守卫
     * `NavRestoreTest.生产必须注入真正可持久化的 SavedStateHandle` 钉住注入点。
     */
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
    /**
     * 偏好存储（review/03-ui.md P2-17 的剩余部分）。
     *
     * ⚠️ 用**接口注入**而不是 `AndroidViewModel`：JVM 单测没有 `Application` 实例，
     * 构造 Android 桩会抛 `Stub!`，`MainViewModelTest` / `NavRestoreTest` 会整批挂；
     * 而且把 `Application` 塞进 VM 等于把 Context 依赖请回 UI 层。
     * 生产由 `MainActivity` 注入 `AndroidPrefsStore`（自己持有 applicationContext），
     * 测试/预览走默认的 [InMemoryPrefsStore]，一行 Android 代码都不用碰。
     */
    private val prefs: PrefsStore = InMemoryPrefsStore(),
    /**
     * 比分源（U5）。
     *
     * ⚠️ 原来是在类体里就地 `ScoreboardRepository()`：`ScoreboardRepository` 自己
     * 有 `fetch` 注入点（见它的 KDoc），但这个注入点在生产路径上**不可达** ——
     * 比分快照映射、失败静默两条链都没法在 JVM 单测里驱动。
     */
    private val scoreboard: ScoreboardRepository = ScoreboardRepository(),
    /**
     * 单调时钟（毫秒）：不受用户改系统时间影响，给 [SourceFailureBook] 用（U5）。
     *
     * 抽成注入形参而不是私有 `System.nanoTime()` 调用，是为了让"拉黑/解封"
     * 这类与时间有关的判据能在单测里推进。
     */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    /**
     * 墙钟（毫秒）：给 [SniffedPlaylistCache] 用（U5）。
     *
     * 缓存有效期来自源站签名的**绝对时间戳**（`expire`），必须与墙钟同基准；
     * 用单调时钟会把 2026 年的时间戳当成"几亿毫秒后"。
     */
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    /**
     * 状态老化判定的**当前时刻**（U5 / U16）。
     *
     * 原来在 [ageListStatuses] 里直接 `ZonedDateTime.now()`，于是
     * 「3.5 小时窗口」这条边界在 JVM 单测里钉不住。
     */
    private val now: () -> ZonedDateTime = { ZonedDateTime.now() },
    /**
     * 检查更新的 HTTP 入口（U5）。
     *
     * ⚠️ 默认值就是生产路径（`HttpClient.shared.fetch(..., fastFail = true)`）：
     * 既保持"UI 层不自己 new 客户端"的口径，也让既有接线守卫
     *（`NewFeaturesWiringTest` 要求 VM 源码里出现 `HttpClient.shared.fetch(`）继续成立。
     */
    private val fetchRelease: suspend (String) -> FetchResult = {
        HttpClient.shared.fetch(it, null, fastFail = true)
    },
    /**
     * 检查更新的**解析层**（U12）。
     *
     * 原来 47 行的 `jsonString` 字符串状态机长在 ViewModel 里：`ui/` 直接发 HTTP
     * 又手写 JSON 取值，越过 `data/` 边界。现在取值在 [ReleaseRepository]
     *（用 `EspnScoreboard.JsonCursor`，D15 的"两份手写取值器"也收敛了），
     * VM 只留"删点/落状态"的状态机。
     */
    private val releaseRepository: ReleaseRepository = ReleaseRepository(fetch = fetchRelease),
) : ViewModel() {

    companion object {
        /**
         * 检查更新用的仓库坐标（2026-10-31）。
         *
         * ⚠️ 只在这里写一次：写两处时改一处漏一处，"检查更新"会去问一个不存在的仓库，
         * 表现为永远「已是最新」且没有任何报错。
         */
        private const val REPO_OWNER = "lengyueya2000"
        private const val REPO_NAME = "nba-live"

        /**
         * 一次故障切换最多尝试几条直连线路。
         *
         * 每条直连线路的解析代价 = 最多 4 跳 + 最多 5 个候选 ≈ 9 次 HTTP 请求。
         * 全部扫完是 9D 次；不设上限时看门狗与"重连"按钮会把这一轮反复重放。
         */
        private const val MAX_FALLBACK_CANDIDATES = 3
    }

    /**
     * 单一导航状态（review/03-ui.md P2-3）：
     * 标签与路由在**同一次迁移**里变，不再需要"切标签时顺手 back()"这种补救动作。
     *
     * ⚠️ 详情层不在这里直接落地：`MatchDetailUiState.match` 来自列表，
     * 重建时列表还是空的 —— 先把"要回哪场"记进 [pendingRestoreMatchId]，
     * 等列表加载完再跳（否则会先闪一下缺 match 的占位提示）。
     */
    private val restoredNav = navStateFromStored(
        tab = savedStateHandle[navStateKeyFor("tab")],
        route = savedStateHandle[navStateKeyFor("route")],
        matchId = savedStateHandle[navStateKeyFor("match")],
        beforePlayer = savedStateHandle[navStateKeyFor("beforePlayer")],
    )

    private val _nav = MutableStateFlow(
        if (restoredNav.route == Route.DETAIL) restoredNav.copy(route = Route.LIST) else restoredNav,
    )
    val nav: StateFlow<NavState> = _nav.asStateFlow()

    /**
     * 进程重建后要自动回到的详情页（review/03-ui.md P2-2）。
     *
     * ⚠️ 找不到那场比赛（源站已撤）时就留在列表：硬跳详情只会显示占位提示。
     */
    private var pendingRestoreMatchId: String? =
        restoredNav.matchId?.takeIf { restoredNav.route == Route.DETAIL }

    /**
     * `route` 是 [nav] 的**同步镜像**，只为兼容既有调用点与测试而保留。
     *
     * ⚠️ 唯一写入口是 [setNav]：它同时更新 [nav]/[route] 并落盘。
     * 直接写 `_route.value` 会让三者（nav、route、存档）不一致 ——
     * 那正是"两个状态机"问题的复现。
     */
    private val _route = MutableStateFlow(_nav.value.route)
    val route: StateFlow<Route> = _route.asStateFlow()

    /** 导航状态的唯一写入口：同步镜像 + 落盘（进程重建用）。 */
    private fun setNav(next: NavState) {
        if (next == _nav.value) return
        _nav.value = next
        _route.value = next.route
        next.toStoredFields().forEach { (key, value) -> savedStateHandle[key] = value }
    }

    /**
     * 切换底部标签（review/03-ui.md P2-3）。
     *
     * ⚠️ 这是**一次**导航迁移：标签与路由一起变，不存在"标签切了但页面还在详情页"
     * 的中间态。原来这件事由 UI 层两支代码拼出来（`tab = it` + 顺手调一次
     * `viewModel.back()`），谁漏写一半就错位。
     */
    fun selectTab(tab: NavTab) {
        when (_nav.value.route) {
            // 播放页不渲染底栏（点不到），保险起见按返回把播放态收干净
            Route.PLAYER -> back()
            Route.DETAIL -> {
                // 离开详情页：在途拉线路要停，加载态要复位，
                // 否则详情页的信号区会永久停在"正在获取信号列表…"
                detailJob?.cancel()
                _detailState.update { it.copy(loadingSignals = false, error = null) }
            }
            Route.LIST -> Unit
        }
        // 用户明确切了标签 = 放弃"重建后回到详情"的意图
        pendingRestoreMatchId = null
        setNav(_nav.value.selectTab(tab))
    }

    /**
     * 进程重建后回到那场比赛的详情页（review/03-ui.md P2-2）。
     *
     * ⚠️ 必须在列表加载**落地之后**调用：详情页渲染靠 `detailState.match`，
     * 而它唯一的来源是列表。找不到那场（源站已撤 / 比赛结束）就留在列表 ——
     * 硬跳详情只会显示一个"缺 match"的占位提示，比掉回列表更糟。
     *
     * ⚠️ 列表加载**失败**时有意不调用：留着 [pendingRestoreMatchId]，
     * 等用户下次刷新成功后再恢复，而不是把意图悄悄丢掉。
     */
    private fun restorePendingDetail() {
        val id = pendingRestoreMatchId ?: return
        val match = _listState.value.matches.firstOrNull { it.id == id }
        if (match == null) return
        pendingRestoreMatchId = null
        _detailState.value = MatchDetailUiState(match = match, loadingSignals = true)
        setNav(_nav.value.openDetail(match.id))
        // 走缓存：用户没点过"刷新线路"，重建恢复不该白白回源一次
        loadDetailSignals(invalidateCache = false)
    }

    private val _listState = MutableStateFlow(MatchListUiState())
    val listState: StateFlow<MatchListUiState> = _listState.asStateFlow()

    private val _replayState = MutableStateFlow(ReplayUiState())
    val replayState: StateFlow<ReplayUiState> = _replayState.asStateFlow()

    // ---------- 录像播放历史（2026-11-25 用户需求） ----------

    /** 录像历史（最近观看在前，最多 10 条）；真源在 [prefs]，UI 只读这里。 */
    val replayHistory: StateFlow<List<ReplayHistoryItem>> get() = prefs.replayHistory

    /**
     * 当前正在播放的录像（供 [recordReplayPosition] 定位该写哪条历史）。
     * 离开播放器不清空 —— 历史是持久的，这个只是"正在看哪场"的暂存。
     */
    private var currentReplay: ReplayItem? = null

    // ---------- 比赛比分（2026-10-31 用户需求） ----------

    // scoreboard 改为构造注入（U5），这里不再就地 new。

    /**
     * 比分快照：`matchId` → 那一场的比分。
     *
     * ⚠️ 用 **id 映射**而不是"塞进 Match"：Match 是数据层的不可变模型，
     * 往里加 `score` 字段会让"列表数据"与"实时比分"混成一个状态，
     * 而两者刷新节奏完全不同（列表 5 分钟、比分 20 秒）。
     *
     * 只有 NBA 有数据（ESPN 的 CBA 端点返回 400），CBA 场次查不到 → 界面不画比分区块。
     */
    private val _scores = MutableStateFlow<Map<String, EspnScoreboard.GameScore>>(emptyMap())
    val scores: StateFlow<Map<String, EspnScoreboard.GameScore>> = _scores.asStateFlow()

    /**
     * 刷新比分。
     *
     * 由界面在列表可见时定时调用（与 [ageListStatuses] 同一个节奏位）。
     * **失败静默**：比分是锦上添花，拿不到就少一行，绝不能影响列表。
     *
     * ⚠️ 返回 [Job]（2026-11-15）：`viewModelScope` 不是 `runTest` 作用域的子级，
     * 比分链的"IO 回程 → Main"若落在测试体的 `Dispatchers.resetMain()` 之后，
     * 会抛 `CoroutinesInternalError`（Module with the Main dispatcher had failed to initialize）
     * 并记在**当时恰好运行的别的测试**名下（v1.2.25 CI 实测：红的是无关的 U16，
     * 堆栈里却是 `ScoreboardRepository.load`）。测试侧唯一的确定性等待方式就是 join 这条 Job ——
     * 在 Main 侧轮询状态，又不给失败路径任何可观测信号。界面调用点是 `() -> Unit` lambda，
     * 返回值被自动丢弃，行为不变。
     *
     * @return 本次启动（或仍在飞而被复用的那一次）的比分刷新任务，供测试 `join`。
     */
    fun refreshScores(): Job {
        scoresJob?.let { if (it.isActive) return it }
        return viewModelScope.launch {
            try {
                val snapshot = scoreboard.load(prefs.enabledProviders.value) { wallNowMs() }
                if (snapshot.isEmpty()) {
                    debugLog("Scores", "ESPN 比分板为空（源站列表里没有对得上的场次，或网络失败）")
                    return@launch
                }
                // ⚠️ v1.2.26（D7 接线补全）：last-good 快照超过 [ScoreboardRepository.STALE_AFTER_MS]
                // 就**剔除**，而不是继续当实时比分画。修复前 fetchedAtMs 在生产零消费 ——
                // ESPN 持续失败时几十分钟前的旧比分无标记常显（"用户以为比赛停在这个比分"）。
                // 判据在仓储侧（isStale），这里只做消费与清空。
                if (scoreboard.isStale(snapshot, wallNowMs())) {
                    debugLog("Scores", "ESPN 比分板陈旧（>2 分钟未成功刷新），剔除")
                    _scores.value = emptyMap()
                    return@launch
                }
                val map = _listState.value.matches.mapNotNull { m ->
                    scoreboard.scoreFor(snapshot, m)?.let { m.id to it }
                }.toMap()
                // 只打**数量**，不打球队名/比分：这条日志在 debug 包里可读，
                // 而"哪几场对上了"对排障够用，具体比分没有排障价值。
                debugLog("Scores", "ESPN 比分板 ${snapshot.games.size} 场，匹配上 ${map.size} 场")
                _scores.value = map
            } finally {
                // 只清"我自己"那一次：被后续刷新替换掉的旧协程不许把新 Job 抹掉
                // （与 [refreshWith] 里 `stillCurrent()` 同一条纪律）。
                if (scoresJob === coroutineContext[Job]) scoresJob = null
            }
        }.also { scoresJob = it }
    }

    /**
     * 比分刷新是否在飞（防重叠：20 秒一次，网络慢时会叠）。
     *
     * ⚠️ 原来是一个 `Boolean` 标志位，现在直接用 Job 引用：
     * 标志位只能回答"有没有在飞"，回答不了"是哪一次在飞"，
     * 而调用方（测试）要 join 的正是那一次。
     */
    private var scoresJob: Job? = null

    private val _detailState = MutableStateFlow(MatchDetailUiState())
    val detailState: StateFlow<MatchDetailUiState> = _detailState.asStateFlow()

    /**
     * 已被故障切换**临时**拉黑的线路（review/01-P1-5）。
     *
     * ⚠️ 用带 TTL 的记账而不是裸 Set：
     * 15 秒看门狗会把"弱网首帧 >15s"的健康线路判成卡死，
     * 而裸 Set 在会话内永不清除 —— 那条线其实是好的，只是第一帧慢了点，
     * 之后整场都不会再被自动选中，用户看到"线路莫名被跳走且回不来"。
     * 限流窗口、弱网、CDN 抖动都会过去，永久黑名单只是把暂时故障变长期故障
     * （与 `02-P1-9` 域名候选是同一个错误）。
     *
     * 规则见 [SourceFailureBook]；单测 `SourceFailureBookTest` 钉住"过期解封"。
     */
    private val failedSources = SourceFailureBook()

    /** 单调时钟（毫秒）：不受用户改系统时间影响，与 [SourceFailureBook] 共用（U5：走注入的 [clock]）。 */
    private fun nowMs(): Long = clock()

    /**
     * 墙钟（毫秒）：给比分板 TTL 判定用（U5：走注入的 [wallClock]）。
     * 比分 TTL 用相对时长，但注入的时钟需要在测试里可控。
     */
    private fun wallNowMs(): Long = wallClock()

    /** 这条线现在还能不能被自动选中。 */
    private fun isSourceFailed(pageUrl: String): Boolean = failedSources.isFailed(pageUrl, nowMs())

    private val _playerState = MutableStateFlow(PlayerUiState())
    val playerState: StateFlow<PlayerUiState> = _playerState.asStateFlow()

    /**
     * 顶栏播放页标题（两个队名）—— **U19 的窄状态**。
     *
     * ⚠️ 顶栏原来与 [RouteHost] 各收集一次完整的 [playerState]：播放页任何抖动
     *（`resolving`/`errorId`/`streamUrl` 变化）会同时失效两个重启范围，
     * 而顶栏只用到 `match` 的两个队名。
     * 这里把"顶栏要的那点信息"提成独立状态：`distinctUntilChanged` 保证
     * 队名没变时不发新值，顶栏不会跟着播放页抖动重组。
     */
    val playerTitle: StateFlow<String?> = _playerState
        .map { st -> st.match?.let { "${it.homeTeam} VS ${it.awayTeam}" } }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * 自动换线去重账（WebView 残留，移除 WebView 后已无 add 写入点）。
     * 保留仅为兼容既有 clear/remove 调用，待后续清理。
     */
    private val autoTriedIndices = mutableSetOf<Int>()

    /**
     * 深色模式偏好（review/03-ui.md P2-17 的剩余部分）。
     *
     * ⚠️ 界面**只**从 VM 读它（不再直接 `AppPrefs.darkMode`）：存储以 [PrefsStore]
     * 注入，所以 VM 与它的单测都不依赖 Android `Context`。
     * `null` 怎么解释（深色优先）仍然只由 [resolveDarkMode] 一处完成（P2-16）。
     */
    val darkPref: StateFlow<Boolean?> = prefs.darkMode

    /**
     * 画面模式偏好。同上：界面只从 VM 读；写入是无 `Context` 的 setter 落盘
     * （平台层负责，见 `MainActivity`）。
     */
    val aspectMode: StateFlow<AspectMode> = prefs.aspect

    /**
     * 数据源开关：现在参与解析的源（2026-10-31 用户需求）。
     *
     * 界面只从 VM 读；写入走 [setProviderEnabled]（判据 [SourceTogglePolicy]）。
     */
    val enabledProviders: StateFlow<Set<Provider>> = prefs.enabledProviders

    /**
     * 切换某个数据源（「我的」页开关）。
     *
     * ## 两条必须由 VM 兜住的约束
     *
     * 1. **最后一个源关不掉**（[SourceTogglePolicy.canDisable]）：两个都关 = 永远空列表。
     *    界面会把开关置灰，但**这里也要挡一次** —— 界面置灰与状态写入分成两处实现，
     *    任何一处漏了都会让用户进入那个死状态，而单测只测其中一处时照样全绿。
     * 2. **切换后要重新拉列表**：不重拉的话用户关了 JRS 却还看着 JRS 的场次，
     *    得手动刷新才生效 —— 那正是"开关点了没反应"的观感。
     */
    fun setProviderEnabled(provider: Provider, enabled: Boolean) {
        val current = prefs.enabledProviders.value
        val next = SourceTogglePolicy.toggle(current, provider, on = enabled)
        if (next == current) return
        prefs.setProviderEnabled(next)
        // 开关改变 = 数据来源变了：详情页缓存里可能存着上一次配置下的正文，
        // 不清会让"刚打开的源"在 5 分钟 TTL 内看不到新线路。
        repository.clearDetailCache()
        // 开关改变 = 数据来源变了，列表必须重拉（否则界面还挂着刚被关掉的源的场次）
        refresh()
    }

    /**
     * 切换深色模式（**唯一的写入口**，review/03-ui.md P2-17 的写路径收口）。
     *
     * 链路：UI → [setDarkMode] → 注入的 [PrefsStore] → `AndroidPrefsStore`（平台层）
     * → `AppPrefs`。界面因此既拿不到 `Context`，也不认识 `AppPrefs` / `PlayerPrefs`；
     * 判据见 `PrefsBoundaryGuardTest` 与 `NavHostGuardTest`（两侧都查真实调用点）。
     */
    fun setDarkMode(dark: Boolean) {
        prefs.setDarkMode(dark)
    }

    /**
     * 切换画面模式（**唯一的写入口**）：链路同 [setDarkMode]。
     *
     * ⚠️ 两个消费页（「我的」的胶囊 / 播放页的胶囊）都必须调它 ——
     * 只接一处时另一页点了没反应，而且没有编译期信号。
     */
    fun setAspectMode(mode: AspectMode) {
        prefs.setAspect(mode)
    }

    // ---------- 检查更新（2026-10-31 用户需求） ----------

    /**
     * 检查更新状态（「我的」页那一行）。
     *
     * `null` = 还没查过；[UpdateCheckPolicy.Decision.UpToDate] = 已是最新（或查不到）。
     */
    private val _updateState = MutableStateFlow<UpdateCheckPolicy.Decision?>(null)
    val updateState: StateFlow<UpdateCheckPolicy.Decision?> = _updateState.asStateFlow()

    /** 是否正在检查（防连点）。 */
    private val _checkingUpdate = MutableStateFlow(false)
    val checkingUpdate: StateFlow<Boolean> = _checkingUpdate.asStateFlow()

    /**
     * 检查更新（用户点「我的」页那一行时调用）。
     *
     * ## 静默失败的边界
     *
     * GitHub API 在国内经常不通（实测：模拟器可达，但很多网络环境不行）。
     * 失败时**不弹任何错误**：用户看球不受影响，弹一句"检查更新失败"只是噪音。
     * 只在用户**手动点**之后才写 [updateState]，让那一行显示「已是最新」——
     * 至少他知道点了有反应。
     *
     * ## 为什么不自动检查
     *
     * 启动就请求 GitHub 会让每次冷启动多一个网络往返（且大概率失败）。
     * 本仓库对"不轮询源站"的取舍同样适用于这里：用户没要求就不打扰。
     */
    fun checkForUpdate() {
        if (_checkingUpdate.value) return
        _checkingUpdate.value = true
        viewModelScope.launch {
            try {
                val decision = runCatching { fetchLatestRelease() }.getOrNull()
                    ?: UpdateCheckPolicy.Decision.UpToDate
                _updateState.value = decision
            } finally {
                _checkingUpdate.value = false
            }
        }
    }

    /**
     * 真的去问 GitHub。
     *
     * ⚠️ 用 `releases/latest` 而不是 `/releases`：后者返回数组、还可能含 draft/prerelease，
     * 取第一个不等于"最新正式版"。
     *
     * ⚠️ U12：URL 由这里的仓库坐标常量拼（源码守卫要求 VM 里出现
     * `REPO_OWNER`/`REPO_NAME`，避免"写两处改一处漏一处"），
     * **取值**下沉到 [ReleaseRepository]（`data/remote`，用 `EspnScoreboard.JsonCursor`）——
     * 原来这里有一段 47 行的 `jsonString` 手写状态机，已删除（D15 的重复取值器收敛）。
     */
    private suspend fun fetchLatestRelease(): UpdateCheckPolicy.Decision? {
        val url = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
        val release = releaseRepository.latest(url) ?: return null
        val downloadUrl = release.htmlUrl.ifBlank {
            UpdateCheckPolicy.fallbackReleaseUrl(REPO_OWNER, REPO_NAME, release.tag)
        }
        return UpdateCheckPolicy.decide(
            remoteTag = release.tag,
            localVersion = BuildConfig.VERSION_NAME,
            downloadUrl = downloadUrl,
        )
    }

    /**
     * 写错误提示：顺带把 [PlayerUiState.errorId] 自增。
     *
     * 界面拿 errorId 当提示的 key——只拿文案当 key 时，同样的文案连着报两次，
     * StateFlow 会合并相等值，第二次就再也弹不出来了。
     */
    private fun PlayerUiState.withError(message: String?): PlayerUiState =
        copy(errorMessage = message, errorId = errorId + 1)

    /**
     * 标记"彻底播不出来"。
     *
     * 与 [withError] 分开：错误文案可能只是过渡提示（自动切换线路），
     * 而这里才是"画面已死、该收起小窗/不再自动进小窗"的信号。
     * 见 [PlayerUiState.playbackDead] 的说明。
     */
    private fun PlayerUiState.markPlaybackDead(dead: Boolean): PlayerUiState =
        copy(playbackDead = dead)

    /**
     * 标记「疑似异常」（P0-1）：只来自**推断**（嗅探超时），不是播放器报的错。
     *
     * 与 [markPlaybackDead] 的关键区别是处置权限 —— 疑似**只**影响提示与
     * 「按 Home 自动进小窗」开关，不会触发任何关闭类的、不可逆的动作。
     */
    private fun PlayerUiState.markPlaybackSuspect(suspect: Boolean): PlayerUiState =
        copy(playbackSuspect = suspect)

    /**
     * 记一笔「本条线路的死胡同已处置」（WebView 残留，移除 WebView 后已无调用点）。
     * 保留仅为兼容既有状态结构，待后续清理。
     */
    private fun PlayerUiState.markDeadEndHandled(): PlayerUiState =
        copy(deadEndHandled = true)

    /**
     * 同一时刻只允许一个解析任务：用户快速连点线路时，
     * 慢的那个解析若后完成，会把快的那个（用户最新选择）覆盖掉，
     * 甚至把已经播起来的直连流换成 WebView。
     */
    private var playJob: Job? = null
    private var detailJob: Job? = null
    private var loadJob: Job? = null
    private var refreshJob: Job? = null
    private var replayJob: Job? = null

    init {
        // 冷启动：**不**强制刷新 —— 命中 fix-data 的 30 秒列表短缓存时
        // 连一次 HTTP 都不发（进程重建/快速回前台属于同一类"系统行为"）
        refreshWith(forceRefresh = false)
    }

    // ---------- 列表 ----------

    /**
     * 用户**主动**刷新：下拉刷新 / 顶栏刷新按钮 / 「重试」按钮 / 切换数据源。
     *
     * ⚠️ 必须 `forceRefresh = true`：数据层有 30 秒的列表短缓存（D5），
     * 不穿透的话用户点了刷新却可能拿到 30 秒前的列表 ——
     * 显式操作被缓存吞掉（fix-data 把 `forceRefresh` 暴露出来正是为了这个）。
     */
    fun refresh() = refreshWith(forceRefresh = true)

    // ---------- 录像（2026-11-25 新增） ----------

    /**
     * 切到「录像」标签时调用：首次进入自动拉一次，之后不再重复。
     *
     * ⚠️ 判据必须是**独立的"是否已请求过"标志**，不能用 `replayState.loading`：
     * 它的初值是 `true`（表示"还没拉过、首载要显示 spinner"），拿它当"正在拉"的守卫
     * 会让首次进入被挡掉 —— 用户看到"一直在加载"，但请求从未发出。
     */
    private var replayAutoLoadRequested = false

    fun ensureReplaysLoaded(tab: NavTab) {
        if (tab != NavTab.REPLAY || replayAutoLoadRequested) return
        replayAutoLoadRequested = true
        loadReplays()
    }

    /** 切换录像日期：更新选中日期并按新日期重新拉（换日必然重新请求）。 */
    fun selectReplayDate(date: LocalDate) {
        if (_replayState.value.selectedDate == date) return
        // 换日即清空旧日期的场次：否则"新日期 + 旧 items"同时成立，
        // 失败时 UI 会挂着新日期标题显示上一日期的录像（用户可能点进错误场次）。
        // 清空后 firstLoad=true，走 loading 态，加载失败也不会残留旧数据。
        _replayState.update { it.copy(selectedDate = date, items = emptyList(), error = null) }
        loadReplays(force = true)
    }

    /** 加载录像列表；`force` 时连点也不会并发打源站（取消上一次）。 */
    fun loadReplays(force: Boolean = false) {
        if (!force && _replayState.value.items.isNotEmpty()) return
        replayJob?.cancel()
        val firstLoad = _replayState.value.items.isEmpty()
        _replayState.update { it.copy(loading = firstLoad, refreshing = !firstLoad, error = null) }
        val date = _replayState.value.selectedDate
        replayJob = viewModelScope.launch {
            val items = try {
                reloadReplays(date)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                safeLogWarn("MainViewModel", "loadReplays failed", t)
                _replayState.update {
                    it.copy(loading = false, refreshing = false, error = "加载录像失败：${safeMessage(t)}")
                }
                return@launch
            }
            _replayState.update {
                it.copy(loading = false, refreshing = false, items = items, error = null)
            }
        }
    }

    /**
     * 播放一场录像：把清晰度线路转成 `StreamSource`，直接走进播放器直连链路。
     *
     * 不再经过 `loadSignals`（线路已在手），也不经过状态校正（比赛已结束）。
     * 合成一个 `Match` 只为播放器顶栏/元信息展示；它不进列表、不参与任何源开关。
     */
    fun playReplay(item: ReplayItem, resumeMs: Long = 0L): Boolean {
        // 没有线路的录像不能起播：返回 false 让 UI 不要切全屏（P1-3），并给可见提示。
        if (item.lines.isEmpty()) {
            _playerState.value = _playerState.value.withError("这场录像暂无可用线路，请换一场或稍后重试")
            return false
        }
        playJob?.cancel()
        loadJob?.cancel()
        detailJob?.cancel()
        failedSources.clearAll()
        autoTriedIndices.clear()
        currentReplay = item
        // 起播就把这场记入历史（位置 0）；续播时保留原位置，不要被 0 覆盖
        val existing = prefs.replayHistory.value.firstOrNull { it.matchId == item.matchId }
        val initialPos = if (resumeMs > 0L) resumeMs else existing?.lastPositionMs ?: 0L
        writeReplayHistory(item, initialPos)
        setNav(_nav.value.openPlayer(item.id))
        val synthetic = Match(
            id = item.id,
            league = item.league,
            leagueRawName = item.leagueRawName,
            homeTeam = item.homeTeam,
            awayTeam = item.awayTeam,
            homeLogo = item.homeLogo,
            awayLogo = item.awayLogo,
            timeLabel = item.timeLabel,
            startAtMillis = item.startAtMillis,
            status = MatchStatus.FINISHED,
            signalCount = item.lines.size,
            sources = emptyList(),
        )
        val signals = item.lines.mapIndexed { index, line ->
            StreamSource(
                id = line.id,
                label = line.label,
                provider = Provider.XXZB5,
                pageUrl = line.url, // 裸 m3u8，isDirectHls = true
            )
        }
        _playerState.value = PlayerUiState(
            match = synthetic,
            signals = signals,
            selectedIndex = 0,
            resolving = true,
            isVod = true,
            initialSeekMs = initialPos,
        )
        play(0)
        return true
    }

    /** 从历史条目续播：还原线路快照并带上上次位置。 */
    fun playReplayFromHistory(entry: ReplayHistoryItem) {
        val item = ReplayItem(
            matchId = entry.matchId,
            league = entry.league,
            leagueRawName = entry.leagueRawName,
            homeTeam = entry.homeTeam,
            awayTeam = entry.awayTeam,
            homeScore = entry.homeScore,
            awayScore = entry.awayScore,
            homeLogo = entry.homeLogo,
            awayLogo = entry.awayLogo,
            timeLabel = entry.timeLabel,
            startAtMillis = null,
            lines = entry.lines,
        )
        playReplay(item, resumeMs = entry.lastPositionMs)
    }

    /**
     * 播放中周期性上报录像位置（由播放器 5 秒节流后调用）。
     * 只有当前正在播录像才写；位置必须落在合法区间才算数。
     */
    fun recordReplayPosition(positionMs: Long, durationMs: Long, isVod: Boolean = true) {
        // 双保险①：直播（isVod=false）上报一律忽略 —— 播放器侧也会门控，
        // 但这里再守一次，避免"看完录像再播直播"时直播位置污染上一场录像历史。
        if (!isVod) return
        val replay = currentReplay ?: return
        if (!ReplayHistoryPolicy.shouldResume(positionMs, durationMs)) return
        writeReplayHistory(replay, positionMs)
    }

    private fun writeReplayHistory(replay: ReplayItem, positionMs: Long) {
        val entry = ReplayHistoryPolicy.fromReplay(
            replay,
            positionMs = positionMs,
            watchedAt = System.currentTimeMillis(),
        )
        prefs.setReplayHistory(ReplayHistoryPolicy.merge(prefs.replayHistory.value + entry))
    }

    /** 清空录像历史（「我的」页按钮）。 */
    fun clearReplayHistory() {
        prefs.setReplayHistory(emptyList())
    }

    /**
     * 刷新实现。
     *
     * @param forceRefresh 绕过数据层的 30 秒短缓存与 single-flight（用户显式刷新）；
     *   冷启动/自动恢复传 false。
     */
    private fun refreshWith(forceRefresh: Boolean) {
        // 取消上一次：连点刷新会让多次 loadMatches 并发跑，
        // 每次都要为直播中的场次并发拉详情页，对源站是成倍的请求量
        refreshJob?.cancel()
        val job = viewModelScope.launch {
            // ⚠️ 记住"我是不是当前那次刷新"（review/02-data.md P2-4）。
            // 取消收尾里若无条件写 refreshing=false，会把**新任务**刚设的
            // refreshing=true 抹掉 —— 指示器闪一下就消失，但请求还在跑。
            // 用协程自身的 Job 与 refreshJob 比对：被替换掉的旧协程不该再写状态。
            val self = coroutineContext[Job]
            fun stillCurrent(): Boolean = refreshJob === self
            // 刷新时**保留旧列表**：整屏换成转圈会把已有卡片全抹掉（滚动位置也丢）。
            // 只有首载（一条数据都还没有）才用全屏 loading。
            val firstLoad = _listState.value.matches.isEmpty()
            _listState.update {
                it.copy(loading = firstLoad, refreshing = !firstLoad, error = null)
            }
            try {
                // 测试注入 loadMatches 时走它（返回不带失败信息的 Result）；
                // 生产走 loadOutcome，拿得到"哪些源失败了"（P1-2）
                val injected = loadMatches
                if (injected != null) {
                    injected()
                        .onSuccess { matches ->
                            _listState.update {
                                it.copy(
                                    loading = false, refreshing = false,
                                    error = null, partialError = null, matches = matches,
                                )
                            }
                        }
                        .onFailure { e ->
                            _listState.update {
                                it.copy(
                                    loading = false,
                                    refreshing = false,
                                    error = safeMessage(e).ifBlank { "网络异常，请稍后重试" },
                                )
                            }
                        }
                } else {
                    // ⚠️ 把**当前**开关状态传下去：关掉的源在数据层就不发请求
                    // （用户说的是"不解析"，不是"解析完再过滤"）
                    // ⚠️ forceRefresh 也要一路传下去（下拉刷新必须穿透 30s 短缓存）
                    val outcome = loadOutcome(prefs.enabledProviders.value, forceRefresh)
                    _listState.update {
                        it.copy(
                            loading = false,
                            refreshing = false,
                            error = null,
                            matches = outcome.matches,
                            // 单源失败不再静默 —— 用户要能看出
                            // "场次变少"是某个源挂了，而不是今天真没比赛
                            partialError = outcome.partialError(),
                        )
                    }
                }
                // ⚠️ 列表落地**之后**才谈得上"回到那场比赛的详情页"（review/03-ui.md P2-2）：
                // 详情页要的 match 对象就在列表里。
                restorePendingDetail()
            } catch (ce: CancellationException) {
                // 协程被取消：收尾 loading/refreshing。
                // ⚠️ 只在**自己仍是当前那次刷新**时才收尾（review/02-data.md P2-4）：
                // refresh() 先 cancel 旧的再起新的，旧协程的这个 catch 若比新协程
                // 写 refreshing=true 更晚落地，无条件写 false 就会把新任务的
                // 指示器抹掉 —— 用户看到指示器闪一下消失，但请求还在跑。
                if (stillCurrent()) { _listState.update { it.copy(loading = false, refreshing = false) } }
                throw ce
            } catch (t: Throwable) {
                // 注入的加载入口抛异常时也不能闪退，更不能把列表清空
                // ⚠️ 不把 throwable 交给 Log：堆栈帧的 message 可能内嵌带签名的源站 URL
                safeLogWarn("MainViewModel", "refresh failed", t)
                // 同理：被替换掉的旧任务不该覆盖新任务的状态
                if (stillCurrent()) {
                    _listState.update {
                        it.copy(
                            loading = false,
                            refreshing = false,
                            error = safeMessage(t).ifBlank { "网络异常，请稍后重试" },
                        )
                    }
                }
            }
        }
        refreshJob = job
    }

    fun selectLeague(league: League) {
        _listState.update { it.copy(selectedLeague = league) }
    }

    /**
     * 让列表里已缓存的场次状态随时间老化（P1-1）。
     *
     * 状态原来只在 loadMatches 结束时算一次，之后永不重算 ——
     * 用户不手动刷新，早上 10:00 开赛的比赛到晚上还挂着「直播中」。
     * 这里做**纯内存**重算：零网络请求，不违反"不轮询源站"的取舍。
     *
     * 由界面在列表可见时每分钟调一次（lifecycle 驱动，见 `AppListStatusAgeEffect`）。
     *
     * ⚠️ U16：老化**同时**更新 [detailState]/[playerState] 里持有的那份 `Match` 副本。
     * 它们是从列表拿的旧对象（`playMatch`/`restorePendingDetail` 各存一份），
     * 只老化列表会让用户的详情页/播放页一直显示那份过期的「直播中」
     *（需要停留跨越 3.5 小时窗口才可见，属少数场景，但修法只是顺带同步）。
     */
    fun ageListStatuses() {
        val current = _listState.value.matches
        if (current.isEmpty()) return
        val aged = repository.agedMatches(current, now())
        // agedMatches 没变化时会返回原引用，这里再挡一层 equals，
        // 避免 StateFlow 收到"内容相同但实例不同"的列表触发全列表重组
        if (aged != current) {
            _listState.update { it.copy(matches = aged) }
            syncAgedMatchToDetailAndPlayer(aged)
        }
    }

    /**
     * 把老化后的比赛对象同步给详情页/播放页（U16）。
     *
     * ⚠️ 只按 id 替换**已经持有的那一场**：路由不在 DETAIL/PLAYER 时那两个状态里
     * 的 match 可能是上一场（`back()` 会清播放地址但留着 match），
     * 这里更新它无害（它们本来就要跟着列表数据走）。
     */
    private fun syncAgedMatchToDetailAndPlayer(aged: List<Match>) {
        val updated = aged.associateBy { it.id }
        _detailState.update { st ->
            val fresh = st.match?.let { m -> updated[m.id] }
            if (fresh == null || fresh === st.match) st else st.copy(match = fresh)
        }
        _playerState.update { st ->
            val fresh = st.match?.let { m -> updated[m.id] }
            if (fresh == null || fresh === st.match) st else st.copy(match = fresh)
        }
    }

    // ---------- 详情 ----------

    /**
     * 按「我的」页的数据源开关过滤线路（2026-10-31 用户需求）。
     *
     * ## 为什么数据层已经跳过请求了，这里还要过滤
     *
     * 两处防的是不同的事：
     *  - 列表层（`loadMatchesWithOutcome(enabled=…)`）跳过**源站列表请求** —— 省流量、不打扰源站；
     *  - 这里过滤**线路**：`loadSignals` 拿到的线路是"这场比赛的线路"，
     *    而合并后的 `Match.sources` 可能同时带两个源的线路（列表是上一次配置下合并的，
     *    或者用户中途改了开关）。不过滤的话，关掉 JRS 之后播放页里仍会列出 JRS 线路，
     *    点下去照样能播 —— 开关等于没生效。
     */
    private fun allowedSignals(signals: List<StreamSource>): List<StreamSource> {
        val enabled = prefs.enabledProviders.value
        return signals.filter { SourceTogglePolicy.isEnabled(enabled, it.provider) }
    }

    /**
     * 详情页「更多 -> 刷新线路」：重新拉一次该场次的信号列表。
     * 源站偶尔会补线路，重进页面不一定能刷新到，给个显式入口。
     */
    fun refreshSignals() = loadDetailSignals(invalidateCache = true)

    /**
     * 拉当前详情页的线路。
     *
     * @param invalidateCache 用户显式点「刷新线路」时为 true：先让详情页缓存失效，
     *   随后的 `loadSignals` 才会真的回源。
     *   ⚠️ `playMatch()`（首次进场）与"进程重建后回到详情"必须走 **false**：
     *   否则 5 分钟 TTL 内点「刷新线路」拿到的是同一份旧 HTML，
     *   源站后补的线路永远看不到，按钮成了摆设（review/02-data.md 的取舍）。
     */
    private fun loadDetailSignals(invalidateCache: Boolean) {
        val match = _detailState.value.match ?: return
        if (invalidateCache) match.jrsDetailId?.let { repository.invalidateDetailCache(it) }
        detailJob?.cancel()
        _detailState.update { it.copy(loadingSignals = true, error = null) }
        detailJob = viewModelScope.launch {
            val detail = try {
                loadSignals(match)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                // 拉信号失败必须落成可见的错误态：
                // 否则 loadingSignals 永远停在 true，详情页一直转圈且没有重试入口
                safeLogWarn("MainViewModel", "loadSignals failed", t)
                _detailState.update {
                    it.copy(loadingSignals = false, error = "加载线路失败：${safeMessage(t)}")
                }
                return@launch
            }
            val c = detail.correction
            if (c != null && (c.status != match.status || c.startAtMillis != match.startAtMillis)) {
                fun fix(m: Match): Match =
                    if (m.id == match.id) m.copy(status = c.status, startAtMillis = c.startAtMillis) else m
                _detailState.update { it.copy(match = fix(it.match ?: match)) }
                _listState.update { st -> st.copy(matches = st.matches.map(::fix)) }
            }
            _detailState.update { it.copy(signals = allowedSignals(detail.signals), loadingSignals = false) }
        }
    }

    // ---------- 播放 ----------

    fun openPlayer(index: Int) {
        val detail = _detailState.value
        val match = detail.match ?: return
        // 进入直播播放：清掉"正在看的录像"暂存，避免直播位置被写进旧录像历史。
        currentReplay = null
        failedSources.clearAll()
        // 从详情页的线路列表进来：返回键该回详情页（来源由 NavState 记住）
        setNav(_nav.value.openPlayer(match.id))
        _playerState.value = PlayerUiState(
            match = match,
            signals = detail.signals,
            selectedIndex = index,
            resolving = true,
        )
        play(index)
    }

    fun selectSignal(index: Int) {
        val state = _playerState.value
        if (index !in state.signals.indices) return
        // 用户明确点了这条线，就再给它一次机会（此前被自动故障切换拉黑过）
        state.signals.getOrNull(index)?.let { failedSources.clear(it.pageUrl) }
        // 用户主动选 = 也从"自动换线试过"的名单里拿掉，让它还能被自动重试
        autoTriedIndices.remove(index)
        _playerState.update {
            it.copy(
                selectedIndex = index,
                resolving = true,
                // 用户主动点线路 = 一次"再试这条"的意图（2026-11-17「刷新没反应」）：
                // 点的是**当前那条**时地址不会变，界面只看地址就会 Ignore，
                // 于是"重复点同一条线路"这个自救动作根本不存在。
                reconnectNonce = it.reconnectNonce + 1,
            ).withError(null)
        }
        play(index)
    }

    /**
     * 重连：按当前线路重新解析并播放。
     * 直播地址带时效签名，过期后画面卡住/黑屏，重连可拿新地址；
     * 同时清除该线路的失败记录（用户主动重连 = 再给一次机会）。
     *
     * ⚠️ 必须递增 [PlayerUiState.reconnectNonce]（2026-11-17「刷新没反应」）：
     * 光调 `play()` 不够 —— 重新解析出的地址可能逐字不变，
     * 界面若只看地址判"没变化"就什么都不做。意图要显式传下去。
     */
    fun reconnect() {
        val state = _playerState.value
        if (state.signals.isEmpty()) {
            // 旧实现这里 `return`：线路拉空（源站改版/限流冷却）时，
            // 用户唯一的自救按钮连一个请求都不发，只能退出播放页重进。
            // 重连的语义就是"重来一次"，这里退化成重新拉线路再播。
            val m = state.match ?: return
            // ⚠️ 必须先让详情页缓存失效：`loadSignals` 走的是 5 分钟 TTL 的
            // JrsDetailCache，不失效的话重连拿回的是**同一份旧正文**、解出同样的空列表 ——
            // 生产里照样空转，而注入 loadSignals 的单测根本看不见这一层。
            // 与 [refreshSignals]（详情页「刷新线路」）同一条纪律。
            m.jrsDetailId?.let { repository.invalidateDetailCache(it) }
            playMatch(m)
            return
        }
        state.signals.getOrNull(state.selectedIndex)?.let { failedSources.clear(it.pageUrl) }
        val nonce = state.reconnectNonce + 1
        _playerState.update { it.copy(reconnectNonce = nonce) }
        // ⚠️ 这条路径必须留一行日志（与 PlayerScreen 里 H6 那条同一条纪律）：
        // 用户报的是"点了刷新没反应"，而"根本没点到"与"点了、但界面判定地址没变所以
        // 什么都没做"在界面上长得一模一样，排查方向完全相反。没有这行日志就只能靠猜。
        // 只打线路序号与意图序号：播放页地址含签名，不进 logcat。
        debugLog("Reconnect", "用户要求重连：线路 ${state.selectedIndex} → nonce #$nonce")
        play(state.selectedIndex)
    }

    /**
     * "同时在播"面板：直接切到另一场正在直播的比赛。
     * 先拉该场线路，拉完自动播第一条；同时把详情页状态同步过去，
     * 这样用户从播放页返回看到的是刚切过来的这场，而不是上一场。
     */
    fun playMatch(match: Match) {
        // 播非录像比赛：清掉录像暂存（双保险②，与 recordReplayPosition 的 isVod 门控互补）。
        currentReplay = null
        playJob?.cancel()
        loadJob?.cancel()
        // 详情页那条拉线路的任务也要停：否则它晚回来会把**上一场**的线路
        // 写进当前详情页
        detailJob?.cancel()
        // 在途的列表刷新也要停：它和本场校正都在写 _listState，
        // 两边整表替换会互相抹掉对方的修正结果
        refreshJob?.cancel()
        _listState.update { it.copy(loading = false, refreshing = false) }
        failedSources.clearAll()
        // 换了一场比赛：上一场的"自动换线试过哪些线路"作废
        autoTriedIndices.clear()
        // ⚠️ 记住**来源**而不是写死 DETAIL：
        // 列表卡片「立即观看」、直播页、搜索页、"同时在播"面板切场
        // 都是从 LIST 直达 PLAYER，返回时若回 DETAIL，
        // 用户会掉进一个从未见过的详情页。
        // 已经在 PLAYER（"同时在播"切场）时保持原来源不变，
        // 否则返回键会把用户卡在 PLAYER 与 LIST 之间来回跳。
        // ⚠️ 标签不变：播放页是盖在**当前标签**上的（从「直播」点进去，
        // 返回还是「直播」）—— 这是 P2-3 要求的"一次迁移"。
        setNav(_nav.value.openPlayer(match.id))
        _detailState.value = MatchDetailUiState(match = match, loadingSignals = true)
        _playerState.value = PlayerUiState(match = match, resolving = true)
        loadJob = viewModelScope.launch {
            val detail = try {
                loadSignals(match)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                // 畸形地址 / 解析器回归会让拉线路抛异常：
                // 没有兜底时它会逃逸出 viewModelScope 直接闪退
                safeLogWarn("MainViewModel", "loadSignals failed", t)
                _detailState.update {
                    it.copy(loadingSignals = false, error = "加载线路失败：${safeMessage(t)}")
                }
                _playerState.update {
                    it.copy(resolving = false)
                        .withError("加载线路失败：${t.message ?: "网络异常"}")
                }
                return@launch
            }
            // 拉线路是挂起点：期间用户可能已经按返回离开了播放页。
            // 取消发生在挂起返回之后时，后面的同步代码仍会跑完，
            // 所以写状态前必须确认自己还是"当前那个"，也不能擅自起播。
            if (!isActive) return@launch
            if (_route.value != Route.PLAYER) return@launch
            // 详情页带回来的开赛时间可用于校正列表里滞后的"直播中"
            val fixed = detail.correction
                ?.let { c -> match.copy(status = c.status, startAtMillis = c.startAtMillis) }
                ?: match
            fun fix(m: Match): Match = if (m.id == match.id) fixed else m
            _listState.update { st -> st.copy(matches = st.matches.map(::fix)) }
            // 关掉的源发出的线路不许进播放页（判据见 allowedSignals）
            val playable = allowedSignals(detail.signals)
            _detailState.value = MatchDetailUiState(
                match = fixed,
                signals = playable,
                loadingSignals = false,
            )
            _playerState.update { it.copy(match = fixed, signals = playable) }
            if (playable.isEmpty()) {
                _playerState.update {
                    it.copy(resolving = false, playbackDead = true)
                        .withError("该赛事暂无可用线路")
                }
            } else {
                // 默认线路：优先选能直连的那条，省一次 WebView 往返。
                // （用户手动点某条线路时仍然按用户的选择走，见 play()）
                val preferred = playable.indexOfFirst { it.isDirectHls }
                play(if (preferred >= 0) preferred else 0)
            }
        }
    }

    /**
     * 播放某条线路，并带**自动故障切换**：
     * 从当前线路开始依次尝试可直连的线路，第一个真正拉到清单的胜出；
     * 全部失败才降级为 WebView 承载源站播放页。
     *
     * ⚠️ "用户选中的那条"和"其它可直连线路"必须分开：
     *  - 选中的是**直连**线路：解析它；它确实失败才自动切到别的直连线路（这是故障切换）
     *  - 选中的是**只能网页播放**的线路：不自动切走。用户明确点了它，
     *    之前却先播别的线路、再把用户选的那条报成"不可用"——
     *    那不是故障切换，是把用户的选择吞了。这种情况直接交给 WebView 承载。
     */
    private fun play(index: Int) {
        playJob?.cancel()
        playJob = viewModelScope.launch {
            val state = _playerState.value
            if (state.signals.isEmpty()) {
                _playerState.update {
                    it.copy(resolving = false, playbackDead = true)
                        .withError("该赛事暂无可用线路")
                }
                return@launch
            }
            val start = index.coerceIn(0, state.signals.lastIndex)
            val chosen = state.signals[start]
            // 之前已经确认这条播不了（被自动故障切换拉黑过）：不再重复尝试
            val chosenUsable = !isSourceFailed(chosen.pageUrl)

            _playerState.update {
                it.copy(resolving = true, streamUrl = null, streamReferer = null,
                    // 重新开始解析：上一轮"播不出来 / 疑似异常"的判定全部作废
                    playbackDead = false, playbackSuspect = false,
                    deadEndHandled = false)
                        .withError(null)
            }

            // 2026-12-03：WebView 已移除，线路列表在数据层已全部过滤为直连线路
            // （MatchRepository.loadSignals 里 filter { isDirectHls }），
            // 所以这里不再有"网页线路/嗅探缓存捷径"分支。
            // 候选顺序：用户选中的那条优先，其余未拉黑的直连线路依次兜底。
            val ordered = buildList {
                if (chosenUsable) add(chosen)
                state.signals.forEachIndexed { i, s ->
                    if (i != start && !isSourceFailed(s.pageUrl)) add(s)
                }
            }

            // ⚠️ 故障切换有**次数上限**：每条直连线路的解析代价约 9 次请求，
            // 全部扫一遍就是 9D 次。没有上限时看门狗/用户重连会反复重扫打爆源站。
            val candidates = ordered.take(MAX_FALLBACK_CANDIDATES)

            // 解析过程中出的异常（畸形 m3u8 地址会让 OkHttp 抛 IllegalArgumentException）
            // 不能逃逸出协程：那会直接闪退。记下来，落到错误提示里。
            var resolveError: String? = null
            for ((offset, candidate) in candidates.withIndex()) {
                val resolved = try {
                    resolveStream(candidate)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    safeLogWarn("MainViewModel", "resolveStream failed", t)
                    // ⚠️ 用脱敏后的 message：这个字符串会落到 errorMessage 显示在界面上
                    resolveError = safeMessage(t)
                    null
                }
                // 解析是挂起点：期间用户可能已切线路（本协程被 cancel）。
                // 取消发生在挂起返回之后时，剩余同步代码仍会跑完，
                // 所以写终态前必须再确认自己还是"最新的那个"。
                if (!isActive) return@launch
                if (resolved != null) {
                    val idx = state.signals.indexOfFirst { it.pageUrl == candidate.pageUrl }
                    _playerState.update {
                        it.copy(
                            resolving = false,
                            selectedIndex = if (idx >= 0) idx else it.selectedIndex,
                            streamUrl = resolved.m3u8Url,
                            streamReferer = resolved.referer,
                        ).withError(
                            // 只有"选中的那条确实失败过"才提示切换；
                            // 否则用户会看到一条自己从没点过的线路被说成"不可用"
                            if (offset > 0 || !chosenUsable) {
                                "${chosen.label} 不可用，已自动切换到 ${candidate.label}"
                            } else {
                                null
                            },
                        )
                    }
                    return@launch
                }
            }

            // 2026-12-03：所有直连候选都失败 —— WebView 已移除，直接落失败态。
            // 复用"该赛事暂无可用线路"的失败文案与 playbackDead 语义。
            if (!isActive) return@launch
            _playerState.update {
                it.copy(
                    resolving = false,
                    streamUrl = null,
                    streamReferer = null,
                    playbackDead = true,
                    playbackSuspect = false,
                    deadEndHandled = false,
                ).withError(
                    when {
                        resolveError != null -> "解析失败：${resolveError}"
                        else -> "该赛事暂无可用线路"
                    },
                )
            }
        }
    }

    /**
     * 播放页的一次性提示（review/01-player.md P2-6）。
     *
     * 用于"用户明确操作了、但当前条件不满足"这类反馈 ——
     * 例如点了「画中画」但线路还没解析出流。
     * 走 [PlayerUiState.errorMessage] + errorId 这条通道：
     * 界面已有 snackbar 消费它，不需要新增一套提示机制。
     *
     * ⚠️ 必须走 withError（而不是直接 copy message）：errorId 自增才能让
     * 同样的文案连着弹两次（StateFlow 会合并相等值）。
     */
    fun showPlayerNotice(message: String) {
        _playerState.update { it.withError(message) }
    }

    /**
     * ExoPlayer 播放失败：把当前线路拉黑后自动换下一条。
     * 全部失败时给出明确提示，而不是一直转圈。
     *
     * 2026-12-03：WebView 已移除，原来"嗅探升级的流失败 → 退回网页"的分支删除，
     * 所有失败统一走直连故障切换（拉黑 + play 下一条；无线路剩则落失败态）。
     */
    fun onPlaybackFailed() {
        // 正在解析/切换时忽略重复上报（播放器错误回调可能连发多次）
        val state = _playerState.value
        if (state.resolving) return
        state.signals.getOrNull(state.selectedIndex)?.let { failedSources.markFailed(it.pageUrl, nowMs()) }
        _playerState.update {
            it.copy(streamUrl = null, streamReferer = null)
        }
        // 还有别的线路要试：这轮是"故障切换"而不是"彻底失败"。
        // 没有可直连线路剩下时 play() 会落"该赛事暂无可用线路"失败态。
        play(state.selectedIndex)
    }

    // ---------- 返回 ----------

    fun back() {
        when (_nav.value.route) {
            Route.PLAYER -> {
                playJob?.cancel()
                loadJob?.cancel()
                // 离开播放页：清掉"正在看的录像"暂存，防止残留引用被后续上报误用。
                currentReplay = null
                // ⚠️ detailJob 也要取消（review/02-data.md P2-5）：
                // 用户点「刷新线路」后立刻进播放页再返回，这个 job 可能在返回后
                // 才落地并写 _detailState —— 界面已经离开详情页了，
                // 却还在被一个早该结束的请求改状态。
                detailJob?.cancel()
                // ⚠️ 回到**进入播放页之前**的路由，不是无条件回 DETAIL。
                // 从列表「立即观看」直接播放时，回 DETAIL 会掉进
                // 用户从未见过的详情页（要再按一次返回才到列表）。
                // 来源与迁移判据都在 NavState 里（有单测）。
                setNav(_nav.value.back())
                // 播放态要清干净：直连地址、错误提示都不能留在状态里
                // （错误提示原来只靠 UI 层的 route==PLAYER 条件遮住，是隐性不变量）
                _playerState.update {
                    it.copy(
                        streamUrl = null,
                        streamReferer = null,
                        resolving = false,
                        playbackDead = false,
                        playbackSuspect = false,
                        deadEndHandled = false,
                    ).withError(null)
                }
                // ⚠️ 进场拉线路途中按返回：loadJob 被取消，它尾部那句
                // loadingSignals=false 永远不会执行——这里必须复位，
                // 否则详情页信号区永久停在"正在获取信号列表…"
                _detailState.update { it.copy(loadingSignals = false, error = null) }
            }
            Route.DETAIL -> {
                detailJob?.cancel()
                setNav(_nav.value.back())
                _detailState.update { it.copy(loadingSignals = false, error = null) }
            }
            Route.LIST -> Unit
        }
    }
}
