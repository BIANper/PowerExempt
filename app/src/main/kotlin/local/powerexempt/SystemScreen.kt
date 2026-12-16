package local.powerexempt

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

import local.powerexempt.Analysis.Device
import local.powerexempt.Analysis.Span
import local.powerexempt.Fmt.duration
import local.powerexempt.Fmt.num
import local.powerexempt.Fmt.pct
import local.powerexempt.Model.Snapshot
import local.powerexempt.Model.SystemInfo

/**
 * 系统概况：整机整段合起来的数字，亮屏与熄屏、熄屏的各个阶段、屏幕亮度和信号强度的分布，以及小米推送。
 * 一刻一刻的经过在时间线（TimelineScreen.kt）。
 * 按硬件分项、省电机制、唤醒来源看的内容在首页的几个维度里（Dimensions.kt）。
 * 前两节是 Analysis 折算出来的（平均电流、占比），只陈述数字，不做高低的判断。
 * snap 为 null 表示还没读到数据；onOpenUid 是点应用名时打开该 UID 的详情，连同要停在哪一页。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SystemPane(snap: Snapshot?, onOpenUid: (uid: Int, tab: Int) -> Unit, onBack: (() -> Unit)?, snackbar: SnackbarHostState?) {
    val surface = MaterialTheme.colorScheme.surfaceContainer
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("系统概况", style = MaterialTheme.typography.titleLargeEmphasized) },
                subtitle = { Text("上次充电以来的整机数据") },
                navigationIcon = { if (onBack != null) BackButton(onBack) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = surface, scrolledContainerColor = surface),
            )
        },
        snackbarHost = { if (snackbar != null) SnackbarHost(snackbar) },
        containerColor = surface,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        if (snap == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { LoadingIndicator() }
            return@Scaffold
        }
        val sys = snap.sys
        // 折算与对照只跟这一次读到的数据有关，算一次
        val d = remember(snap) { Analysis.device(snap) }
        ScrollPage(padding.calculateBottomPadding(), Modifier.padding(padding.exceptBottom())) {
            if (d.on != null) OnOff(d, snap)
            if (d.phases.isNotEmpty()) Phases(d, sys)
            if (sys.brightnessMs.sum() > 0) Brightness(sys)
            if (sys.signalMs.sum() > 0 || sys.wifiSignalMs.sum() > 0) Signal(sys)
            // 推送渠道在详情的“标签”页
            Push(snap) { onOpenUid(it, TAB_LISTS) }
        }
    }
}

/** 亮屏与熄屏两段各用了多少：电量计实测，折成平均电流和每小时占电池的比例，两段才好比。 */
@Composable
private fun OnOff(d: Device, snap: Snapshot) {
    val colors = listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary)
    Section("亮屏与熄屏（电量计实测）") {
        StackedBar(doubleArrayOf(d.on.mah, d.off.mah), colors, { 1f }, Modifier.height(10.dp))
        SpanLine(colors[0], d.on)
        SpanLine(colors[1], d.off)
        Prose(d.onOffNote)
        val saver = snap.sys.powerSaveMs
        if (saver > 0) {
            Fact("省电模式开启", duration(saver) + "（" + pct(saver.toDouble(), snap.onBatteryMs.toDouble()) + "）")
        }
    }
}

/** 熄屏那一段再按休眠的深浅分开。 */
@Composable
private fun Phases(d: Device, y: SystemInfo) {
    val colors = listOf(MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.outline)
    Section("熄屏的 " + num(d.off.mah) + " mAh 分在哪个阶段") {
        StackedBar(DoubleArray(d.phases.size) { d.phases[it].mah }, colors, { 1f }, Modifier.height(10.dp))
        d.phases.forEachIndexed { i, span -> SpanLine(colors[i], span) }
        Prose(d.phaseNote)
        if (y.screenDozeMah > 0) Fact("息屏显示期间", num(y.screenDozeMah) + " mAh")
        Note(
            "深度、浅度休眠是 Doze 的两档：应用断网、任务推迟，这时的电流主要来自硬件待机和被唤醒的次数。" +
                "“没进入休眠”是熄屏合计减去两种休眠。息屏显示和它们有重叠，不参与相减。" +
                "电量计的读数隔一阵才记一次，时段越短，这一段的数字越粗。"
        )
    }
}

private val BRIGHTNESS = listOf("很暗", "较暗", "中等", "较亮", "很亮")
private val SIGNAL = listOf("无信号", "弱", "中等", "好", "很好")
private val WIFI_SIGNAL = listOf("很弱", "弱", "中等", "好", "很好")

/** 五档由浅到深的同一种颜色：档位是有顺序的量，用深浅表示，不另外占用红、橙、绿这些有固定含义的颜色。 */
@Composable
private fun steps(color: Color): List<Color> = listOf(0.22f, 0.4f, 0.6f, 0.8f, 1f).map { color.copy(alpha = it) }

/** 亮屏的时间里，屏幕亮度在各档各停了多久。 */
@Composable
private fun Brightness(y: SystemInfo) {
    val total = y.brightnessMs.sum()
    Section("屏幕亮度（亮屏的 " + duration(total) + "）") {
        Bins(BRIGHTNESS, y.brightnessMs, steps(MaterialTheme.colorScheme.primary))
        Note("系统把亮度分成五档记时长。屏幕的耗电随亮度升高；自动亮度下，在室外停留越久，较亮的两档越长。")
    }
}

/** 移动网络和 Wi-Fi 的信号在各档各停了多久，以及移动网络射频工作的时间和整机流量。 */
@Composable
private fun Signal(y: SystemInfo) {
    Section("信号强度") {
        if (y.signalMs.sum() > 0) {
            Caption("移动网络")
            Bins(SIGNAL, y.signalMs, steps(MaterialTheme.colorScheme.tertiary))
            Prose("最弱的两档（无信号、弱）合计占 " + Analysis.lowShare(y.signalMs, 2) + "。")
            if (y.mobileActiveCount > 0) {
                Fact("射频处在工作状态", duration(y.mobileActiveMs) + " · ${y.mobileActiveCount} 次")
            }
            Fact("移动数据流量", Fmt.bytes(y.mobileBytes))
        }
        if (y.wifiSignalMs.sum() > 0) {
            Caption("Wi-Fi")
            Bins(WIFI_SIGNAL, y.wifiSignalMs, steps(MaterialTheme.colorScheme.primary))
            Fact("Wi-Fi 流量", Fmt.bytes(y.wifiBytes))
        }
        Note("系统把信号分成五档记时长；Wi-Fi 只在连着的时候记。信号越弱，收发同样的数据射频要用越大的功率、花越长的时间。流量是收发合计。")
    }
}

/** 五档的时长：一条分段的条，下面每档一行时长和占比；时长为零的档不列。 */
@Composable
private fun Bins(names: List<String>, ms: LongArray, colors: List<Color>) {
    val total = ms.sum().toDouble()
    val n = minOf(names.size, ms.size)
    StackedBar(DoubleArray(n) { ms[it].toDouble() }, colors, { 1f }, Modifier.height(10.dp))
    for (i in 0 until n) {
        if (ms[i] <= 0) continue
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).background(colors[i], CircleShape))
            Fact(names[i], duration(ms[i]) + " · " + pct(ms[i].toDouble(), total))
        }
    }
}

/** 一个时段：色点、名称，右边是时长、放电量和平均电流。 */
@Composable
private fun SpanLine(color: Color, span: Span) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Fact(span.name, span.detail())
    }
}

/** 小米推送：集成数量、收到过推送的应用及其渠道开关。 */
@Composable
private fun Push(snap: Snapshot, onOpenUid: (Int) -> Unit) {
    val sdk = snap.rows.count { it.hasTag(Tags.MIPUSH) }
    val withChannels = snap.rows.filter { it.pushChannels.isNotEmpty() }.sortedByDescending { it.pushChannels.size }
    if (sdk == 0 && withChannels.isEmpty()) return
    Section("小米推送") {
        Note("$sdk 个应用集成了小米推送，${withChannels.size} 个收到过推送通知。通知由系统的推送服务代发，应用不运行也能收到。")
        for (r in withChannels) {
            val n = r.pushChannels.size
            val off = r.pushChannels.count { it.importance == 0 }
            val value = "$n 个渠道" + (if (off > 0) "，$off 个已关" else "") + if (r.notificationsOff) "，通知全关" else ""
            // 占比条表示还开着的渠道比例
            BarRow(r.label, value, (n - off).toDouble() / n, onClick = { onOpenUid(r.uid) })
        }
    }
}

/** UID 的显示名，没有名字的写成 u0a123 或 uid 1000。 */
internal fun uidName(snap: Snapshot, uid: Int): String = snap.uidNames[uid] ?: Fmt.uid(uid)
