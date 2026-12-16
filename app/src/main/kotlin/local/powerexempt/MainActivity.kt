package local.powerexempt

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.layout.PaneAdaptedValue
import androidx.compose.material3.adaptive.layout.PaneScaffoldDirective
import androidx.compose.material3.adaptive.layout.MutableThreePaneScaffoldState
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.compose.material3.adaptive.navigation.BackNavigationBehavior
import androidx.compose.material3.adaptive.navigation.NavigableListDetailPaneScaffold
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

import local.powerexempt.Model.Row
import local.powerexempt.Model.Snapshot
import local.powerexempt.Model.Tag

/** 主界面：窄屏一栏、宽屏（内屏、横屏）列表与详情两栏。 */
class MainActivity : ComponentActivity() {

    private val session = Session(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { PowerTheme { App(session) } }
        session.start()
    }

    /** 折叠、旋转、切换深色都不重建界面；系统栏图标的深浅要跟着重设一次。 */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        enableEdgeToEdge()
    }

    override fun onDestroy() {
        session.stop()
        super.onDestroy()
    }
}

/**
 * 取得读系统数据的途径并读取；界面读这里的状态。途径有两条，跑的是同一套只读脚本：
 * Shizuku 在运行就经它以 shell 身份读；Shizuku 没在运行、手机取得了 root 的，用 su 读。
 * 两样都有时用 Shizuku：shell 身份够用，就不去要更高的权限。
 */
internal class Session(private val activity: ComponentActivity) {

    var snapshot by mutableStateOf<Snapshot?>(null)
        private set
    /** 有包的行用第一个包的图标，键是 Row.key；没有包或查不到的不在表里。 */
    var icons by mutableStateOf<Map<String, Drawable>>(emptyMap())
        private set
    /** 一句当前状态：连接与读取的进度，或数据截至的时刻。 */
    var status by mutableStateOf("正在连接…")
        private set
    var loading by mutableStateOf(false)
        private set
    /** 读取失败的原因，界面上提示并可重试；开始新一次读取时清空。 */
    var error by mutableStateOf<String?>(null)
        private set
    /** 读到数据的次数，界面据此在手动刷新完成时给一下振动。 */
    var loads by mutableIntStateOf(0)
        private set

    private val serviceArgs = Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, ShellService::class.java.name))
        .daemon(false)
        .processNameSuffix("shell")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)
    private var shell: IShellService? = null
    private var bound = false
    /** 已经用 su 取得过 root；askingRoot 表示正在等 root 管理器的授权。 */
    private var root = false
    private var askingRoot = false

    /**
     * 电池历史解析出的时间线。整段导出要近一秒，只有进到“时间线”页才读（loadHistory）；
     * historyError 是读不出来的原因。还没读过时两个都是 null。
     */
    var history by mutableStateOf<History?>(null)
        private set
    var historyError by mutableStateOf<String?>(null)
        private set
    /** 手上的时间线是配着第几次读到的数据读的（对应 loads）；-1 表示还没读过。 */
    private var historyLoads = -1
    private var historyLoading = false

    /**
     * 应用详情“运行”页用的进程记录：事件日志里的启动与结束、此刻各进程的内存。各要两三秒，进到那一页才读（loadRecords），
     * 配着当前这份数据读一次；records 没读过为 null，recordsError 是读不出来的原因。
     */
    var records by mutableStateOf<ProcRecords?>(null)
        private set
    var recordsError by mutableStateOf<String?>(null)
        private set
    private var recordsLoads = -1
    private var recordsLoading = false

    /** 上次取到的统计起点：起点的时刻，那一刻的电量和是否刚拔下充电器。 */
    private class Start(val clock: Long, val level: Int, val unplugged: Boolean)

    @Volatile
    private var start: Start? = null

    // Shizuku 的回调不保证在主线程
    private val onBinder = Shizuku.OnBinderReceivedListener { activity.runOnUiThread(::refresh) }
    private val onDead = Shizuku.OnBinderDeadListener {
        activity.runOnUiThread {
            shell = null
            bound = false
            fail("Shizuku 已断开")
        }
    }
    private val onPermission = Shizuku.OnRequestPermissionResultListener { _, result ->
        activity.runOnUiThread { if (result == PackageManager.PERMISSION_GRANTED) bindAndLoad() else fail("未授予 Shizuku 权限") }
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
            if (binder == null || !binder.pingBinder()) {
                fail("shell 服务启动失败")
                return
            }
            shell = IShellService.Stub.asInterface(binder)
            load()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            shell = null
        }
    }

    fun start() {
        Shizuku.addBinderReceivedListenerSticky(onBinder)
        Shizuku.addBinderDeadListener(onDead)
        Shizuku.addRequestPermissionResultListener(onPermission)
        // Shizuku 在运行的话，它的连接在启动后很快就送到，由上面的监听接着往下走。等一小会儿还没有，才去试 root：
        // 两样都有的手机上不该先弹出 root 授权
        activity.lifecycleScope.launch {
            delay(START_GRACE_MS)
            if (!Shizuku.pingBinder() && snapshot == null && !loading) refresh()
        }
    }

    fun stop() {
        Shizuku.removeBinderReceivedListener(onBinder)
        Shizuku.removeBinderDeadListener(onDead)
        Shizuku.removeRequestPermissionResultListener(onPermission)
        if (bound && Shizuku.pingBinder()) {
            try {
                Shizuku.unbindUserService(serviceArgs, conn, true)
            } catch (ignored: RuntimeException) {
                // Shizuku 已退出
            }
        }
    }

    /** 检查 Shizuku 与授权，然后读取；Shizuku 没在运行就改走 root。 */
    fun refresh() {
        when {
            !Shizuku.pingBinder() -> connectRoot()
            Shizuku.isPreV11() -> fail("Shizuku 版本过旧")
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> bindAndLoad()
            Shizuku.shouldShowRequestPermissionRationale() -> fail("Shizuku 授权被拒绝")
            else -> {
                status = "等待 Shizuku 授权…"
                Shizuku.requestPermission(REQ_SHIZUKU)
            }
        }
    }

    private fun bindAndLoad() {
        if (shell?.asBinder()?.pingBinder() == true) {
            load()
            return
        }
        status = "正在启动 shell 服务…"
        bound = true
        Shizuku.bindUserService(serviceArgs, conn)
    }

    /**
     * Shizuku 没在运行时的另一条路。已经取得过 root 就直接读；否则先试一次 su，
     * root 管理器这时会弹出授权。没有 root 或被拒绝，就提示两条路都不通。
     */
    private fun connectRoot() {
        if (root) {
            load()
            return
        }
        if (askingRoot) return
        askingRoot = true
        status = "Shizuku 未运行，正在请求 root 权限…"
        error = null
        activity.lifecycleScope.launch {
            val granted = withContext(Dispatchers.IO) { RootShell.available() }
            askingRoot = false
            if (granted) {
                root = true
                load()
            } else if (!Shizuku.pingBinder()) {
                // 等授权的时候 Shizuku 连上了的话，那边已经在读，不报失败
                fail(NO_ACCESS)
            }
        }
    }

    /** 此刻用来跑脚本的途径：连着 Shizuku 的 shell 服务就用它，否则取得过 root 就用 su，都没有返回 null。 */
    private fun runner(): ((String) -> String)? {
        val svc = shell
        return when {
            svc != null -> { script -> Collector.fetch(svc, script) }
            root -> RootShell::run
            else -> null
        }
    }

    private fun load() {
        val run = runner() ?: return
        if (loading) return
        status = "读取中…"
        loading = true
        error = null
        activity.lifecycleScope.launch {
            try {
                val pm = activity.packageManager
                val (snap, loaded) = withContext(Dispatchers.IO) {
                    val s = Collector.parse(run(Collector.script())) { appLabel(pm, it) }
                    fillStart(run, s)
                    s to loadIcons(pm, s)
                }
                snapshot = snap
                icons = loaded
                loading = false
                status = "截至 " + SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
                loads++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("读取失败：" + (e.message ?: e))
            }
        }
    }

    /**
     * 统计开始那一刻的电量和插拔状态。要整段导出电池历史才取得到，而它只在统计清零后才变：
     * 起点没变就用上次取到的，变了（或还没取过）才去读一次。在后台线程上调用。
     */
    private fun fillStart(run: (String) -> String, s: Snapshot) {
        if (s.startClock <= 0) return
        val known = start
        if (known != null && known.clock == s.startClock) {
            s.startLevel = known.level
            s.startUnplugged = known.unplugged
        } else {
            PowerParser.parseReset(run(PowerParser.RESET_SCRIPT), s)
            start = Start(s.startClock, s.startLevel, s.startUnplugged)
        }
    }

    /**
     * 读电池历史。由“时间线”页在进入时、以及它开着而数据又刷新了一次时调用；
     * 手上的已经是配着当前这份数据读的，或正在读，就什么都不做。
     */
    fun loadHistory() {
        val snap = snapshot ?: return
        val run = runner()
        if (run == null) {
            if (history == null) historyError = "Shizuku 和 root 都没有连上，读不到电池历史"
            return
        }
        val at = loads
        if (historyLoading || historyLoads == at) return
        historyLoading = true
        historyError = null
        activity.lifecycleScope.launch {
            try {
                history = withContext(Dispatchers.IO) { History.parse(run(History.SCRIPT), snap.startClock) }
                historyLoads = at
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                historyError = "读取电池历史失败：" + (e.message ?: e)
            } finally {
                historyLoading = false
            }
        }
    }

    /**
     * 读进程记录。由“运行”页在显示时、以及它开着而数据又刷新了一次时调用；已经配着当前这份数据读过、或正在读，就什么都不做。
     * 事件日志和内存两条命令互不相干，同时跑，等的是较慢的那条。
     */
    fun loadRecords() {
        val run = runner()
        if (run == null) {
            if (records == null) recordsError = "Shizuku 和 root 都没有连上，读不到进程记录"
            return
        }
        val at = loads
        if (recordsLoading || recordsLoads == at) return
        recordsLoading = true
        recordsError = null
        // 上一份是配着旧数据读的：进程号可能已经对不上，不留着显示
        records = null
        activity.lifecycleScope.launch {
            try {
                records = withContext(Dispatchers.IO) {
                    coroutineScope {
                        val events = async { run(ProcRecords.EVENTS_SCRIPT) }
                        val memory = async { run(ProcRecords.MEMORY_SCRIPT) }
                        ProcRecords.parse(events.await(), memory.await())
                    }
                }
                recordsLoads = at
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                recordsError = "读取进程记录失败：" + (e.message ?: e)
            } finally {
                recordsLoading = false
            }
        }
    }

    private fun fail(message: String) {
        loading = false
        status = message
        error = message
    }

    private fun loadIcons(pm: PackageManager, s: Snapshot): Map<String, Drawable> {
        val m = HashMap<String, Drawable>()
        for (r in s.rows) {
            val info = r.pkgs.firstOrNull()?.let { appInfo(pm, it) } ?: continue
            m[r.key()] = info.loadIcon(pm)
        }
        return m
    }

    private companion object {
        const val REQ_SHIZUKU = 1
        const val NO_ACCESS = "Shizuku 未运行，也没有取得 root 权限"
        /** 启动后等 Shizuku 的连接多久（毫秒），还没到才去试 root。 */
        const val START_GRACE_MS = 600L
    }
}

/** 右栏显示的内容：系统概况、时间线、说明，或以 APP 开头、后面跟 Row.key 的某个应用。 */
private const val SYSTEM = "system"
private const val TIMELINE = "timeline"
private const val HELP = "help"
private const val APP = "app:"

/**
 * 列表-详情两栏：窗口够宽时左边列表、右边详情，窄屏只显示其一，按返回从详情回到列表。
 * 右栏默认是系统概况。
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
private fun App(session: Session) {
    val navigator = rememberListDetailPaneScaffoldNavigator<String>(paneDirective())
    val scope = rememberCoroutineScope()
    val home = remember { HomeState() }
    val snackbar = remember { SnackbarHostState() }
    /** 详情停在哪一页；换一个应用看时保持在同一页。 */
    var tab by rememberSaveable { mutableIntStateOf(TAB_OVERVIEW) }

    val value = navigator.scaffoldValue
    // 导航器只在跳转和返回时切换布局；展开、合起、旋转让栏数变了，要自己把布局带到新的状态
    LaunchedEffect(value) { (navigator.scaffoldState as? MutableThreePaneScaffoldState)?.animateTo(value) }
    val twoPane = value[ListDetailPaneScaffoldRole.List] == PaneAdaptedValue.Expanded &&
        value[ListDetailPaneScaffoldRole.Detail] == PaneAdaptedValue.Expanded
    // 回到列表后也记着上次看的内容，展开成两栏时右栏接着显示它
    val current = navigator.currentDestination?.takeIf { it.pane == ListDetailPaneScaffoldRole.Detail }?.contentKey
    var last by rememberSaveable { mutableStateOf(SYSTEM) }
    if (current != null && current != last) SideEffect { last = current }
    val detail = current ?: last

    val open: (String) -> Unit = { key -> scope.launch { navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, key) } }
    val back: (() -> Unit)? = if (twoPane) null else ({ scope.launch { navigator.navigateBack() } })
    val snap = session.snapshot
    // 从首页的维度或系统概况点一个应用：打开带 UID 级统计的那一行，停在 page 那一页（放着相关内容的那一页）
    val openUid: (Int, Int) -> Unit = { uid, page ->
        val rows = snap?.rows.orEmpty().filter { it.uid == uid }
        val hit = rows.lastOrNull { it.ownsUidStats() } ?: rows.firstOrNull()
        if (hit != null) {
            tab = page
            open(APP + hit.key())
        } else {
            scope.launch { snackbar.showSnackbar("统计期间没有耗电记录，也不带任何标签") }
        }
    }

    // 闹钟是按包记的：打开这个包所在的那一行
    val openPkg: (String, Int) -> Unit = { pkg, page ->
        val hit = snap?.rows?.firstOrNull { !it.residual && pkg in it.pkgs }
        if (hit != null) {
            tab = page
            open(APP + hit.key())
        }
    }

    // 只看带某个标签的应用：列表只按这一个标签筛。从详情或说明里选的，单栏时要先退回列表；
    // 从首页的机制维度点的，本来就在列表上，不能再退（退无可退时布局会掉到默认的右栏）
    val filterByTag: (Tag) -> Unit = { tag ->
        home.tags = setOf(tag)
        home.searching = false
        home.dim = Dim.APPS
        scope.launch {
            if (!twoPane && current != null) navigator.navigateBack(BackNavigationBehavior.PopUntilScaffoldValueChange)
            home.scrollToList()
        }
    }

    val motion = MaterialTheme.motionScheme
    Feedback(session, snackbar)
    CompositionLocalProvider(LocalFilterByTag provides filterByTag) {
        FoldTransition(enabled = twoPane) {
            NavigableListDetailPaneScaffold(
                navigator = navigator,
                listPane = {
                    AnimatedPane(Modifier.preferredWidth(0.5f)) {
                        HomePane(
                            session, home, snackbar,
                            selectedKey = if (twoPane) detail.removePrefix(APP).takeIf { detail.startsWith(APP) }.orEmpty() else null,
                            onOpenRow = { open(APP + it.key()) },
                            onOpenUid = openUid,
                            onOpenPkg = openPkg,
                            onOpenSystem = { open(SYSTEM) },
                            onOpenTimeline = { open(TIMELINE) },
                            onOpenHelp = { open(HELP) },
                        )
                    }
                },
                detailPane = {
                    AnimatedPane {
                        // 两栏时两边都在，提示只放在列表那一栏
                        val host = snackbar.takeIf { !twoPane }
                        AnimatedContent(
                            detail,
                            transitionSpec = { fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()) },
                            label = "detail",
                        ) { key ->
                            val row = if (key.startsWith(APP)) {
                                val rowKey = key.removePrefix(APP)
                                snap?.rows?.firstOrNull { it.key() == rowKey }
                            } else null
                            when {
                                key == HELP -> HelpPane(snap, back)
                                key == TIMELINE -> TimelinePane(session, snap, openUid, back, host)
                                row != null && snap != null -> DetailPane(
                                    snap, row, session.icons[row.key()], tab, { tab = it }, back, host,
                                    Records(session.records, session.recordsError, session::loadRecords),
                                )
                                else -> SystemPane(snap, openUid, back, host)
                            }
                        }
                    }
                },
                // 单栏时一层层退回（应用 → 系统概况 → 列表），两栏时返回直接离开
                defaultBackBehavior = if (twoPane) BackNavigationBehavior.PopUntilScaffoldValueChange else BackNavigationBehavior.PopUntilContentChange,
            )
        }
    }
}

/**
 * 窗口宽到 840dp 才分两栏，两栏沿屏幕中线（折痕）各占一半，中间不另留空；
 * 外屏和内屏竖着拿都是单栏。不让布局自动把焦点移进当前栏，免得焦点落到输入框上。
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
private fun paneDirective(): PaneScaffoldDirective {
    val base = calculatePaneScaffoldDirective(currentWindowAdaptiveInfoV2())
    return PaneScaffoldDirective(
        maxHorizontalPartitions = base.maxHorizontalPartitions,
        horizontalPartitionSpacerSize = 0.dp,
        maxVerticalPartitions = base.maxVerticalPartitions,
        verticalPartitionSpacerSize = base.verticalPartitionSpacerSize,
        defaultPanePreferredWidth = base.defaultPanePreferredWidth,
        defaultPanePreferredHeight = base.defaultPanePreferredHeight,
        excludedBounds = base.excludedBounds,
        shouldAutoFocusCurrentDestination = false,
    )
}

/** 读取失败时提示并可重试；手动刷新完成时给一下轻振动（首次进入不振）。 */
@Composable
private fun Feedback(session: Session, snackbar: SnackbarHostState) {
    val error = session.error
    LaunchedEffect(error) {
        if (error == null) return@LaunchedEffect
        val result = snackbar.showSnackbar(error, actionLabel = "重试", duration = SnackbarDuration.Indefinite)
        if (result == SnackbarResult.ActionPerformed) session.refresh()
    }
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(session.loads) {
        if (session.loads > 1) haptic.performHapticFeedback(HapticFeedbackType.Confirm)
    }
}
