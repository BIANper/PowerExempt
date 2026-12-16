package local.powerexempt

import android.graphics.drawable.Drawable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

import local.powerexempt.Analysis.Mechanism
import local.powerexempt.Model.Alarm
import local.powerexempt.Fmt.duration
import local.powerexempt.Fmt.num
import local.powerexempt.Fmt.pct
import local.powerexempt.Fmt.shortDuration
import local.powerexempt.Model.Hit
import local.powerexempt.Model.Row
import local.powerexempt.Model.STATES
import local.powerexempt.Model.STATE_NAMES
import local.powerexempt.Model.Semantic
import local.powerexempt.Model.Snapshot
import local.powerexempt.Model.SvcNow
import local.powerexempt.Model.SystemInfo
import local.powerexempt.Model.Tag

internal const val TAB_OVERVIEW = 0
internal const val TAB_POWER = 1
internal const val TAB_ACTIVITY = 2
internal const val TAB_LISTS = 3
internal const val TAB_RUNTIME = 4
internal const val TAB_RAW = 5
private val TABS = listOf("概况", "耗电", "活动", "标签", "运行", "原始")

/** “运行”页要的进程记录：读到的（还没读过为 null）、读不出来的原因，以及去读的动作（已读过或正在读时什么都不做）。 */
internal class Records(val data: ProcRecords?, val error: String?, val load: () -> Unit)

/**
 * 单个应用的详情：顶栏是名称与总耗电，下面分页，可以左右滑动。概况是关键数字和解读；耗电是电花在哪；
 * 活动是统计期间它做了什么（唤醒锁、网络、作业、闹钟）；标签是它在各套机制下的状态；
 * 运行是此刻的进程（含内存）、服务、进程的启动与结束和冻结记录；原始是系统输出的原文。
 * snap 是这一行所在的整份数据，解读时要拿它和别的项比；tab 是停在哪一页，换页后经 onTab 记下；onBack 为 null 表示两栏，不显示返回；snackbar 只在单栏时给。
 * records 是“运行”页才读的进程记录。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DetailPane(
    snap: Snapshot,
    r: Row,
    icon: Drawable?,
    tab: Int,
    onTab: (Int) -> Unit,
    onBack: (() -> Unit)?,
    snackbar: SnackbarHostState?,
    records: Records,
) {
    val pager = rememberPagerState(initialPage = tab) { TABS.size }
    val scope = rememberCoroutineScope()
    val goTab: (Int) -> Unit = { scope.launch { pager.animateScrollToPage(it) } }
    LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.collect(onTab) }
    LaunchedEffect(tab) { if (tab != pager.settledPage) pager.scrollToPage(tab) }

    val sys = snap.sys
    val surface = MaterialTheme.colorScheme.surfaceContainer
    Scaffold(
        topBar = {
            Column(Modifier.background(surface)) {
                TopAppBar(
                    title = {
                        Text(r.label, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    subtitle = {
                        val sub = Fmt.uid(r.uid) + (if (r.shared()) "，${r.sharedCount} 个包共用" else "") +
                            if (r.thirdParty) "，三方应用" else ""
                        Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    navigationIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (onBack != null) BackButton(onBack) else Spacer(Modifier.width(16.dp))
                            AppIcon(icon, 40.dp, Modifier.padding(end = 4.dp))
                        }
                    },
                    actions = {
                        Column(Modifier.padding(end = 16.dp), horizontalAlignment = Alignment.End) {
                            Text(
                                approx(r) + num(r.total),
                                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.headlineSmall.numeral(),
                            )
                            Text("mAh", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = surface),
                )
                PrimaryTabRow(selectedTabIndex = pager.currentPage, containerColor = surface) {
                    TABS.forEachIndexed { i, title ->
                        Tab(
                            selected = pager.currentPage == i, onClick = { goTab(i) }, text = { Text(title) },
                            unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        snackbarHost = { if (snackbar != null) SnackbarHost(snackbar) },
        containerColor = surface,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        HorizontalPager(pager, Modifier.padding(padding.exceptBottom())) { page ->
            ScrollPage(padding.calculateBottomPadding()) {
                when (page) {
                    TAB_POWER -> Power(r, sys)
                    TAB_ACTIVITY -> Doings(r, sys)
                    TAB_LISTS -> Lists(r)
                    TAB_RUNTIME -> Runtime(snap, r, records)
                    TAB_RAW -> Raw(r)
                    else -> Overview(snap, r, goTab)
                }
            }
        }
    }
}

/** 估算出来的数值前面加“≈”。 */
private fun approx(r: Row): String = if (r.estimated()) "≈" else ""

/** UID 级的数字显示在共享 UID 的行上时，注明范围是整个 UID。 */
private fun uidScope(r: Row): String = if (r.shared()) "（整个 " + Fmt.uid(r.uid) + "）" else ""

@Composable
private fun Muted(text: String) {
    Prose(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

// ---------- 概况 ----------

@Composable
private fun Overview(snap: Snapshot, r: Row, goTab: (Int) -> Unit) {
    val s = r.stats
    val est = approx(r)
    val scope = uidScope(r)
    // 六个关键数字放在读数面板上，和首页的概览是同一种面：深色的是读数，下面浅色卡片里的是解释
    Readings {
        Row {
            Kpi(est + num(r.total) + " mAh", "总耗电")
            Kpi(est + num(r.background()) + "（" + pct(r.background(), r.total) + "）", "后台合计")
        }
        Row {
            Kpi(est + num(r.screenOff) + " mAh", "熄屏期间")
            Kpi("${s.wakeupAlarms} 次", "唤醒闹钟$scope")
        }
        Row {
            Kpi("${s.freezes} 次", "被冻结$scope")
            Kpi("${s.thaws} 次", "被解冻$scope")
        }
    }

    // 解读：把上面的数字放回整机里看（排名、占比），再把它带的标签和实际发生的事摆在一起。只陈述，不评高低
    val insights = remember(snap, r) { Analysis.app(snap, r) }
    if (insights.isNotEmpty()) {
        Section("解读") { for (line in insights) Prose(line) }
    }

    Links(buildList<Pair<String, () -> Unit>> {
        add(statusSentence(r) to { goTab(TAB_RUNTIME) })
        activitySentence(r)?.let { add(it to { goTab(TAB_ACTIVITY) }) }
        if (r.estimated()) add("与其他包共用 " + Fmt.uid(r.uid) + "，耗电按进程 CPU 时间估算" to { goTab(TAB_POWER) })
        if (r.pushChannels.isNotEmpty() || r.notificationsOff) add(pushSummary(r) to { goTab(TAB_LISTS) })
    })

    val tags = r.tags()
    val mechanisms = remember(r) { Analysis.mechanisms(r) }
    val more = @Composable {
        TextButton(onClick = { goTab(TAB_LISTS) }) {
            Text("各标签的含义与命中的名单条目")
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Glyph(R.drawable.ph_caret_right, Modifier.size(ButtonDefaults.IconSize))
        }
    }
    if (mechanisms.isNotEmpty()) {
        // 标签只标出例外；这里一套机制一行，没有例外的也写明是按默认处理
        Section("各套机制下的状态") {
            Column { for (m in mechanisms) MechanismLine(m) }
            Note("带颜色的是它在名单里的状态，点开看含义和来源；其余是没有例外、按默认规则处理。")
            if (tags.isNotEmpty()) more()
        }
    } else {
        Section(if (tags.isEmpty()) "标签" else "标签（${tags.size}）") {
            if (tags.isEmpty()) {
                Muted("不在任何名单里")
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (t in tags) TagChip(t) }
                more()
            }
        }
    }

    if (r.pkgs.isNotEmpty()) {
        Section("包（${r.pkgs.size}）") {
            val pm = LocalContext.current.packageManager
            for (p in r.pkgs) {
                Column {
                    Text(remember(p) { appLabel(pm, p) }, style = MaterialTheme.typography.bodyMedium)
                    val bucket = r.buckets[p]
                    Muted(p + if (bucket == null) "" else "，待机分组 " + Fmt.bucket(bucket))
                }
            }
        }
    }
}

/** 一套机制一行：左边是机制名，右边是带的标签（只写状态，可点）或默认的状态。 */
@Composable
private fun MechanismLine(m: Mechanism) {
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            m.name, Modifier.width(76.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
        )
        if (m.tags.isEmpty()) {
            Text(m.text.orEmpty(), style = MaterialTheme.typography.bodyMedium)
        } else {
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (t in m.tags) TagChip(t, text = Analysis.state(t))
            }
        }
    }
}

/** 读数面板：一页里最要紧的几个数字，每行两个（Kpi）。 */
@Composable
private fun Readings(content: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(LocalContentColor provides PanelText) {
        Column(
            Modifier.fillMaxWidth().panel(MaterialTheme.shapes.extraLarge).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp), content = content,
        )
    }
}

/** 一个指标：数值在上、名称在下，两个并排各占一半。 */
@Composable
private fun RowScope.Kpi(value: String, label: String) {
    Column(Modifier.weight(1f)) {
        Text(Fmt.tieUnits(value), style = MaterialTheme.typography.titleLarge.numeral())
        Text(label, color = PanelMuted, style = MaterialTheme.typography.labelMedium)
    }
}

private fun statusSentence(r: Row): String {
    if (r.running.isEmpty()) return "当前没有运行"
    val fgs = r.foregroundServices()
    return "当前" + r.status().label + "，" + r.running.size + " 个进程" +
        (if (r.services.isEmpty()) "" else "，" + r.services.size + " 个服务") +
        if (fgs > 0) "（$fgs 个前台服务）" else ""
}

/** 概况里通到“活动”页的那一句：统计期间有唤醒锁、流量或作业的记录才有。 */
private fun activitySentence(r: Row): String? {
    val s = r.stats
    val parts = buildList {
        if (s.wakelockMs > 0) add("持有唤醒锁 " + shortDuration(s.wakelockMs))
        val wakes = s.mobileWakeups + s.wifiWakeups
        if (wakes > 0) add("网络唤醒 $wakes 次")
        if (s.mobileBytes + s.wifiBytes > 0) add("流量 " + Fmt.bytes(s.mobileBytes + s.wifiBytes))
    }
    return if (parts.isEmpty()) null else "统计期间" + parts.joinToString("，") + uidScope(r)
}

private fun pushSummary(r: Row): String {
    if (r.notificationsOff) return "这个应用的通知已全部关闭，推送不会显示"
    val off = r.pushChannels.count { it.importance == 0 }
    return "小米推送渠道 " + r.pushChannels.size + " 个" + if (off > 0) "，其中 $off 个已关" else "，都开着"
}

// ---------- 耗电 ----------

@Composable
private fun Power(r: Row, sys: SystemInfo) {
    if (r.estimated()) Estimate(r)
    if (r.total > 0) {
        ForegroundBackground(r, sys)
        Section(if (r.estimated()) "耗电构成（mAh，估算）" else "耗电构成（mAh）") {
            CompBars(r.comps, r.total, MaterialTheme.colorScheme.primary, sys)
        }
    } else if (!r.estimated()) {
        Muted("统计期间没有耗电记录")
    }
    if (r.ownsUidStats()) {
        MobileSplit(r, sys)
        Bluetooth(r, sys)
    }
}

/**
 * 移动网络的耗电是怎么分到它头上的：系统先估整机的，再大致按各应用经移动数据收发的包数分下去，不按射频实际为谁工作了多久。
 * 把它占的三个比例（分到的耗电、收发的包、射频为它工作的时长）摆在一起，不下结论。
 */
@Composable
private fun MobileSplit(r: Row, sys: SystemInfo) {
    val mah = r.comps["mobile_radio"] ?: 0.0
    if (mah < 0.05) return
    val s = r.stats
    val apps = sys.globalAppsComps["mobile_radio"] ?: 0.0
    Section("移动网络耗电是怎么分的" + uidScope(r)) {
        Prose(
            "系统先估出整机移动网络用了 " + num(sys.globalComps["mobile_radio"] ?: 0.0) + " mAh，其中 " + num(apps) +
                " mAh 分给了应用。分的时候大致按各应用经移动数据收发的数据包数，不按移动射频实际为谁工作了多久。"
        )
        Fact("分到的移动网络耗电", num(mah) + " mAh（" + pct(mah, apps) + "）")
        if (sys.mobilePackets > 0) Fact("收发的数据包", Fmt.count(s.mobilePackets) + " 个（" + pct(s.mobilePackets.toDouble(), sys.mobilePackets.toDouble()) + "）")
        if (sys.mobileActiveMs > 0) {
            Fact("移动射频为它工作", shortDuration(s.mobileActiveMs) + "（" + pct(s.mobileActiveMs.toDouble(), sys.mobileActiveMs.toDouble()) + "）")
        }
        Note(
            "括号里依次是占分给应用的合计、占整机收发的包、占射频工作总时长的比例。" +
                "射频工作一次可能同时为几个应用收发，所以各应用的工作时长加起来会超过总时长。"
        )
    }
}

/** 共享 UID 拆分行：说明怎么估算的，列出进程 CPU 时间。 */
@Composable
private fun Estimate(r: Row) {
    val u = r.uidRow
    val uid = Fmt.uid(r.uid)
    val share = pct(r.cpuMs.toDouble(), r.uidCpuMs.toDouble())
    Section("估算方法") {
        Prose(
            if (r.residual) {
                "系统只按 UID 统计耗电，$uid 由 ${r.sharedCount} 个包共用。未归属到包的部分 = " +
                    "不对应任何包的进程（原生守护进程、HAL 服务等）按 CPU 时间分到的耗电 + 屏幕、蓝牙、移动网络等非 CPU 耗电。"
            } else {
                "系统只按 UID 统计耗电，$uid 由 ${r.sharedCount} 个包共用。整个 UID 的 CPU 耗电按进程 CPU 时间分摊：" +
                    "本包占 $share，约 " + num(r.total) + " mAh（估算）。" +
                    "屏幕、蓝牙等非 CPU 耗电拆不到包，记在“未归属到包”。"
            }
        )
        Fact("整个 $uid 总耗电", num(u.total) + " mAh")
        Fact("其中 CPU", num(u.comps["cpu"] ?: 0.0) + " mAh")
        Fact("其中熄屏", num(u.screenOff) + " mAh")
        Fact(if (r.residual) "未归属进程 CPU 时间" else "本包进程 CPU 时间", shortDuration(r.cpuMs) + "（$share）")
        Fact("整个 $uid 进程 CPU 时间", shortDuration(r.uidCpuMs))
    }
    Section((if (r.residual) "未归属的进程" else "本包的进程") + "（${r.procs.size}）") {
        if (r.procs.isEmpty()) Muted("统计期间没有记录到运行的进程")
        // 原生进程可能上百个，只列 CPU 时间最多的
        for ((name, ms) in r.procs.entries.take(30)) Fact(name, shortDuration(ms), style = MaterialTheme.typography.bodySmall)
    }
}

/** 前台与后台：分段条、各状态耗电与时长、后台耗电来自哪些分项。 */
@Composable
private fun ForegroundBackground(r: Row, sys: SystemInfo) {
    val est = if (r.estimated()) "，估算" else ""
    val backgroundColor = LocalAppColors.current.backgroundBar
    Section("前台与后台（mAh$est）") {
        StackedBar(barValues(r), barColors(), { 1f }, Modifier.height(10.dp))
        Legend(BAR_LEGEND, barColors())
        for (i in STATES.indices) {
            // 时长是整个 UID 的，估算行上不显示
            val ms = if (r.estimated()) null else r.stateMs[STATES[i]]
            Fact(STATE_NAMES[i], num(r.state(STATES[i])) + if (ms != null && ms > 0) "（" + duration(ms) + "）" else "")
        }
        Fact("屏幕等（不分前后台）", num(r.stateless()))
        HorizontalDivider()
        Fact(
            "后台合计", num(r.background()) + "（占 " + pct(r.background(), r.total) + "）",
            labelColor = LocalAppColors.current.caution.color,
        )
        Fact("熄屏期间", num(r.screenOff))
    }

    val bgComps = Analysis.backgroundComps(r)
    if (r.background() > 0 && bgComps.isNotEmpty()) {
        Section("后台耗电构成（mAh$est）") { CompBars(bgComps, r.background(), backgroundColor, sys) }
    }
}

/** 各分项按耗电降序，每项一条占比条。 */
@Composable
private fun CompBars(comps: Map<String, Double>, total: Double, color: Color, sys: SystemInfo) {
    for ((key, mah) in comps.entries.sortedByDescending { it.value }) {
        if (mah < 0.005) continue
        val name = Fmt.comp(key) + if (sys.btEvenSplit && key == "bluetooth") "（系统均摊）" else ""
        BarRow(name, num(mah), mah / total, color)
    }
}

/** 蓝牙实际使用：系统记录的扫描次数与时长、代为扫描、在后台发起扫描被拒绝；与上面的分摊值对照。 */
@Composable
private fun Bluetooth(r: Row, sys: SystemInfo) {
    val s = r.stats
    val hasBt = (r.comps["bluetooth"] ?: 0.0) > 0
    val used = s.btScans > 0 || s.btPiScans.isNotEmpty() || s.btControlled > 0
    if (!hasBt && !used) return
    Section("蓝牙实际使用" + uidScope(r)) {
        if (sys.btEvenSplit && hasBt) {
            Muted(
                "系统把蓝牙耗电近乎平均地分给了 ${sys.btSplitCount} 个应用（各约 " + num(sys.btSplitEach) +
                    " mAh），与实际用量无关。实际用量看系统记录的扫描。"
            )
        }
        if (!used) {
            Prose("统计期间没有蓝牙扫描记录。手环、耳机等已连接设备的通信不计在扫描里。")
            return@Section
        }
        Fact("扫描次数", "${s.btScans} 次")
        Fact("实际扫描时长", shortDuration(s.btScanMs))
        Fact("其中在后台", shortDuration(s.btScanBgMs))
        Fact("扫描到的结果", "${s.btResults} 个")
        // 两个说法各带一个角标，解释在下面各占一行，以同一个角标开头
        val marks = scanMarks(listOf(s))
        if (s.btPiScans.isNotEmpty()) Fact("交给系统代为扫描" + marks.delegated, "${s.btPiScans.size} 次，最近 " + s.btPiScans.last())
        if (s.btControlled > 0) Fact("在后台发起扫描被系统拒绝" + marks.rejected, "${s.btControlled} 次")
        if (marks.delegated.isNotEmpty()) Note(marks.delegated + " " + DELEGATED_SCAN)
        if (marks.rejected.isNotEmpty()) Note(marks.rejected + " " + REJECTED_SCAN)
    }
}

// ---------- 标签 ----------

@Composable
private fun Lists(r: Row) {
    val byTag = LinkedHashMap<Tag, MutableList<Hit>>()
    for (h in r.hits) byTag.getOrPut(h.tag) { mutableListOf() }.add(h)
    if (byTag.isEmpty()) Muted("不在任何名单里")
    for ((tag, hits) in byTag) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceBright) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp)) {
                TagChip(tag)
                // 包名单独一行，名单里的原始条目缩进列在它下面，避免拼成一长行后在词中间折行
                val who = buildString {
                    var pkg: String? = null
                    for (h in hits) {
                        if (h.pkg != pkg) {
                            if (isNotEmpty()) append('\n')
                            append(h.pkg)
                            pkg = h.pkg
                        }
                        if (h.raw != h.pkg) append("\n  ").append(h.raw)
                    }
                }
                SelectionContainer { Text(who, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                Note(tag.desc, Modifier.padding(top = 6.dp))
            }
        }
    }
    Push(r)
}

/** 小米推送：是否集成、整个应用的通知开关、每个推送渠道的开关与提醒方式。 */
@Composable
private fun Push(r: Row) {
    val sdk = r.hasTag(Tags.MIPUSH)
    if (!sdk && r.pushChannels.isEmpty()) return
    Section("小米推送渠道（${r.pushChannels.size}）") {
        Prose(
            (if (sdk) "集成了小米推送。" else "没有声明推送接收组件，但有推送渠道。") +
                (if (r.notificationsOff) "这个应用的通知已全部关闭，推送不会显示。" else "") +
                if (r.pushChannels.isEmpty()) "还没有通过小米推送收到过通知（或渠道已被删除）。" else ""
        )
        for (ch in r.pushChannels) {
            Fact(
                ch.name + "  #" + ch.id, Fmt.importance(ch.importance),
                valueColor = if (ch.importance == 0) Semantic.SAFE.tone().color else Color.Unspecified,
            )
        }
        if (r.pushChannels.isNotEmpty()) {
            Note("渠道名称在系统输出里被截断，只有前几个字。开关在系统设置 → 通知 → 这个应用；关掉渠道或全部通知才能挡住推送，“本地通知”开关对推送无效。")
        }
    }
}

// ---------- 活动 ----------

/**
 * 统计期间它做了什么：把手机叫醒了几次、让 CPU 多久没睡、走了多少流量、跑了哪些后台作业、用了哪些硬件，以及它的闹钟。
 * 除闹钟服务那一节外，都是系统按 UID 记的，从上次充电算起。
 */
@Composable
private fun Doings(r: Row, sys: SystemInfo) {
    val s = r.stats
    val scope = uidScope(r)
    val netWakes = s.mobileWakeups + s.wifiWakeups
    val bytes = s.mobileBytes + s.wifiBytes
    Readings {
        Row {
            Kpi("${s.wakeupAlarms} 次", "唤醒闹钟$scope")
            Kpi("$netWakes 次", "网络唤醒$scope")
        }
        Row {
            Kpi(if (s.wakelockMs > 0) shortDuration(s.wakelockMs) else "0", "持有唤醒锁$scope")
            Kpi(if (bytes > 0) Fmt.bytes(bytes) else "0", "流量$scope")
        }
    }

    if (s.wakelocks.isNotEmpty()) {
        Section("唤醒锁$scope") {
            Prose(
                "持有唤醒锁合计 " + shortDuration(s.wakelockMs) + "，其中应用在后台时 " + shortDuration(s.wakelockBgMs) +
                    "。唤醒锁放开之前，熄屏后 CPU 也不会睡。"
            )
            val max = s.wakelocks[0].ms
            // 还没放开过的锁，次数是 0，不写
            for (w in s.wakelocks.take(8)) {
                BarRow(w.name, Fmt.tinyDuration(w.ms) + if (w.count > 0) " · ${w.count} 次" else "", w.ms.toDouble() / max)
            }
            val rest = s.wakelocks.size - 8
            Note(
                (if (rest > 0) "另有 $rest 把，时长都更短。" else "") +
                    "名称是应用自己起的。每把锁各算各的时长，几把同时持有时加起来会超过合计。"
            )
        }
    }

    if (bytes > 0 || netWakes > 0) {
        Section("网络$scope") {
            val bg = s.mobileBgBytes + s.wifiBgBytes
            val colors = listOf(MaterialTheme.colorScheme.primary, LocalAppColors.current.backgroundBar)
            if (bytes > 0) {
                StackedBar(doubleArrayOf((bytes - bg).toDouble(), bg.toDouble()), colors, { 1f }, Modifier.height(10.dp))
                Legend(listOf("应用在前台时", "应用在后台时"), colors, values = listOf(Fmt.bytes(bytes - bg), Fmt.bytes(bg)))
                Fact("移动数据", Fmt.bytes(s.mobileBytes) + "，其中后台 " + Fmt.bytes(s.mobileBgBytes))
                Fact("Wi-Fi", Fmt.bytes(s.wifiBytes) + "，其中后台 " + Fmt.bytes(s.wifiBgBytes))
                HorizontalDivider()
            }
            Fact("网络唤醒", "$netWakes 次")
            if (netWakes > 0) Fact("其中移动数据、Wi-Fi", "${s.mobileWakeups} 次、${s.wifiWakeups} 次")
            if (s.mobileActiveCount > 0) {
                Fact("移动网络射频为它工作", shortDuration(s.mobileActiveMs) + " · ${s.mobileActiveCount} 次")
            }
            Note("“网络唤醒”是手机休眠时，发给它的数据包把手机叫醒的次数；消息、推送的长连接收到数据都算。流量是收发合计。")
        }
    }

    if (s.jobs.isNotEmpty()) {
        Section("后台作业$scope") {
            val max = s.jobs[0].ms
            for (j in s.jobs.take(8)) BarRow(j.name, Fmt.tinyDuration(j.ms) + " · ${j.count} 次", j.ms.toDouble() / max)
            val rest = s.jobs.size - 8
            Note(
                (if (rest > 0) "另有 $rest 个，运行时间都更短。" else "") +
                    "作业是应用交给系统调度的后台任务：系统挑时机替它运行，手机休眠时会推迟。"
            )
        }
    }

    val hardware = buildList {
        if (s.gpsCount > 0) add("定位（GPS）" to shortDuration(s.gpsMs) + " · ${s.gpsCount} 次")
        if (s.wifiScans > 0) add("Wi-Fi 扫描" to shortDuration(s.wifiScanMs) + " · ${s.wifiScans} 次")
        if (s.cameraMs > 0) add("相机" to shortDuration(s.cameraMs) + " · ${s.cameraCount} 次")
        if (s.audioMs > 0) add("音频" to shortDuration(s.audioMs))
        if (s.videoMs > 0) add("视频" to shortDuration(s.videoMs))
        if (s.flashlightMs > 0) add("手电筒" to shortDuration(s.flashlightMs))
    }
    if (hardware.isNotEmpty()) {
        Section("用到的硬件$scope") { for ((name, value) in hardware) Fact(name, value) }
    }

    Section("唤醒闹钟$scope") {
        if (s.wakeupAlarms == 0) {
            Muted("统计期间没有用闹钟唤醒手机")
        } else {
            Prose("上次充电以来共 ${s.wakeupAlarms} 次。每次都会把熄屏休眠中的手机叫醒。")
            Counts(null, s.alarmTags, s.wakeupAlarms)
        }
    }
    if (r.alarms.isNotEmpty()) AlarmService(r.alarms, sys.uptimeMs)

    if (s.wakelocks.isEmpty() && bytes == 0L && netWakes == 0 && s.jobs.isEmpty() && hardware.isEmpty() && r.alarms.isEmpty()) {
        Muted("统计期间没有唤醒锁、流量、作业和硬件使用的记录。")
    }
}

/** 闹钟服务里的记录太多时先只列这么多。 */
private const val ALARMS_SHOWN = 8

/**
 * 闹钟服务里这个包的闹钟：每个一条，写明会不会唤醒手机、开机以来触发了几次、上次什么时候，以及此刻排着的下一次。
 * 和上面的“唤醒闹钟”不是同一段时间（那是上次充电以来，这里是开机以来），所以另起一节、标题里写明。
 */
@Composable
private fun AlarmService(alarms: List<Alarm>, uptimeMs: Long) {
    var all by remember { mutableStateOf(false) }
    val fired = alarms.sumOf { it.count }
    val waking = alarms.filter { it.wakeup }.sumOf { it.count }
    val pending = alarms.sumOf { it.pending }
    Section("闹钟服务的记录（开机 " + duration(uptimeMs) + "以来）") {
        Prose("触发 " + Fmt.count(fired) + " 次，其中会唤醒手机的 " + Fmt.count(waking) + " 次；此刻排着 $pending 个。")
        for (a in if (all) alarms else alarms.take(ALARMS_SHOWN)) AlarmLine(a)
        if (alarms.size > ALARMS_SHOWN) {
            TextButton(onClick = { all = !all }) { Text(if (all) "收起" else "显示全部 ${alarms.size} 个") }
        }
        Note(
            "带“唤醒”的闹钟到点会把休眠中的手机叫醒；“不唤醒”的等手机醒着时才触发。" +
                "不准时的闹钟，系统可以在允许的范围内往后推，和别的凑到一起触发。"
        )
    }
}

/** 一个闹钟：第一行是会不会唤醒、名称和次数，第二行是上次和下一次。 */
@Composable
private fun AlarmLine(a: Alarm) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val tone = (if (a.wakeup) Semantic.CAUTION else Semantic.NEUTRAL).tone()
            Label(if (a.wakeup) "唤醒" else "不唤醒", tone.container, tone.onContainer)
            Text(a.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(Fmt.tieUnits("${a.count} 次"), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        }
        Note(alarmTiming(a))
    }
}

/** “上次 6 分前；下次 1 分后，准时，每 5 分一次”。 */
internal fun alarmTiming(a: Alarm): String = buildString {
    append(if (a.lastAgoMs < 0) "还没触发过" else "上次 " + duration(a.lastAgoMs) + "前")
    append("；")
    if (a.pending == 0) {
        append("此刻没有排着")
        return@buildString
    }
    append(alarmNext(a))
    if (a.pending > 1) append("（同名的排着 ${a.pending} 个，这是最近的）")
}

/** 排着的闹钟的下一次：“下次 1 分后，准时，每 5 分一次”。 */
internal fun alarmNext(a: Alarm): String = buildString {
    append(
        when {
            a.nextInMs > 0 -> "下次 " + duration(a.nextInMs) + "后"
            a.wakeup -> "已到点"
            else -> "已到点，等手机醒着时触发"
        }
    )
    append(if (a.windowMs > 0) "，可推迟 " + duration(a.windowMs) else "，准时")
    if (a.repeatMs > 0) append("，每 " + duration(a.repeatMs) + "一次")
}

// ---------- 运行 ----------

@Composable
private fun Runtime(snap: Snapshot, r: Row, records: Records) {
    // 进到这一页、或这一页开着时数据刷新了一次（r 换了一个），去读进程记录
    LaunchedEffect(r) { records.load() }
    val data = records.data
    Section("此刻的进程（${r.running.size}）") {
        if (r.running.isEmpty()) Muted("当前没有运行")
        for (p in r.running) {
            val kb = data?.pss(p.pid) ?: -1
            Fact(p.name, Fmt.procState(p.state) + (if (p.frozen) "，已冻结" else "") + if (kb >= 0) " · " + Fmt.bytes(kb * 1024) else "")
        }
        if (r.running.isNotEmpty()) {
            val kbs = r.running.mapNotNull { p -> data?.pss(p.pid)?.takeIf { it >= 0 } }
            when {
                data == null && records.error == null -> Note("正在读取各进程占用的内存…")
                kbs.isNotEmpty() -> Note(
                    "内存是实际占用（PSS），合计 " + Fmt.bytes(kbs.sum() * 1024) + "：和别的进程共用的部分按进程数分摊。" +
                        "另一个常见的数（RSS）把共用的部分整份算进每个进程，会大得多。"
                )
            }
        }
    }
    if (r.services.isNotEmpty()) {
        Section("此刻的服务（${r.services.size}）") {
            for (s in r.services) Service(s, r.pkgs.firstOrNull().orEmpty())
        }
    }
    StartsAndEnds(snap, r, records)

    val s = r.stats
    val scope = uidScope(r)
    Section("冻结与解冻$scope") {
        if (s.freezes == 0 && s.thaws == 0) {
            Muted("冻结记录里没有它。系统常驻进程和带豁免的应用一般不会被冻结。")
            return@Section
        }
        Fact("被冻结", "${s.freezes} 次")
        Fact("被解冻", "${s.thaws} 次")
        if (s.deaths > 0) Fact("进程结束", "${s.deaths} 次")
        Counts("解冻原因", s.thawReasons, s.thaws)
        Counts("冻结原因", s.freezeReasons, s.freezes)
        Caption("最近的记录")
        for (e in s.recentFreeze) Prose(e, style = MaterialTheme.typography.bodySmall)
    }
}

/** 启动与结束的记录太多时先只列这么多。 */
private const val RECORDS_SHOWN = 10

/**
 * 系统事件日志里这一行的进程什么时候、怎么被拉起来，什么时候、因为什么结束。日志循环覆盖，只回看得到最近一段，开头写明从哪一刻起。
 * 先按方式和原因汇总次数，再逐条列出，新的在前。
 */
@Composable
private fun StartsAndEnds(snap: Snapshot, r: Row, records: Records) {
    val data = records.data
    Section("进程的启动与结束") {
        if (data == null) {
            Muted(records.error ?: "正在读取系统事件日志…")
            return@Section
        }
        val events = remember(data, r) { data.of(snap, r) }
        val now = remember(data) { System.currentTimeMillis() }
        val since = if (data.logFrom > 0) {
            "系统事件日志从 " + Fmt.clockSec(data.logFrom, now) + " 起（" + duration(now - data.logFrom) + "前）"
        } else {
            "系统事件日志里"
        }
        if (events.isEmpty()) {
            Muted("$since，没有它的进程启动或结束的记录。")
        } else {
            val starts = events.count { it.kind == ProcRecords.Kind.START }
            val ends = events.size - starts
            Prose("$since，它的进程启动 $starts 次、结束 $ends 次。")
            Counts("怎么被拉起的", ProcRecords.counts(events, true), starts)
            Counts("结束的原因", ProcRecords.counts(events, false), ends)
            Caption("逐条记录")
            var all by remember { mutableStateOf(false) }
            for (e in if (all) events else events.take(RECORDS_SHOWN)) RecordLine(e, r, now)
            if (events.size > RECORDS_SHOWN) {
                TextButton(onClick = { all = !all }) { Text(if (all) "收起" else "显示全部 ${events.size} 条") }
            }
        }
        Note(
            "“服务被绑定”“数据接口被读取”是别的进程要用它的服务或数据，系统不记录是谁；此刻谁绑着它的服务，见“此刻的服务”。" +
                "日志循环覆盖，手机越忙，能回看的时间越短。"
        )
    }
}

/** 一条记录：第一行是启动还是结束、哪个进程、什么时刻，第二行是方式或原因（启动的带上被拉起的组件）。 */
@Composable
private fun RecordLine(e: ProcRecords.Event, r: Row, now: Long) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val tone = Semantic.NEUTRAL.tone()
            Label(if (e.kind == ProcRecords.Kind.START) "启动" else "结束", tone.container, tone.onContainer)
            Text(procLabel(e.proc, r), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(Fmt.clockSec(e.at, now), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Note(e.what + if (e.component.isNotEmpty()) " · " + e.component else "")
    }
}

/** 进程名短一点：和包同名的写“主进程”，包名加冒号的只留冒号后面，其余原样。 */
private fun procLabel(proc: String, r: Row): String {
    for (p in r.pkgs) {
        if (proc == p) return "主进程"
        if (proc.startsWith("$p:")) return proc.substring(p.length)
    }
    return proc
}

/** 一个服务：名称与前台类型，下面一行是别的包里谁启动、谁绑定了它；self 是本行的包名。 */
@Composable
private fun Service(s: SvcNow, self: String) {
    Column {
        val fgs = if (s.foreground) "，前台服务" + (if (s.fgsTypes.isEmpty()) "" else "（${s.fgsTypes}）") else ""
        Prose(s.name.removePrefix(".") + fgs)
        val who = buildList {
            if (s.caller.isNotEmpty() && s.caller != self) add("由 ${s.caller} 启动或绑定")
            val others = s.clients.filter { it != self && !it.startsWith("$self:") }
            if (others.isNotEmpty()) add("被 " + others.joinToString("、") + " 绑定")
        }
        if (who.isNotEmpty()) Note(who.joinToString("；"))
    }
}

/** 计数列表：名称、次数和占比条，最多 8 项；title 为 null 时不加小标题。 */
@Composable
private fun Counts(title: String?, m: Map<String, Int>, total: Int) {
    if (m.isEmpty()) return
    if (title != null) Caption(title)
    for ((name, n) in top(m, 8)) BarRow(name, "$n 次", n.toDouble() / total)
}

// ---------- 原始 ----------

@Composable
private fun Raw(r: Row) {
    val raw = if (r.estimated()) r.uidRow.raw else r.raw
    Section("batterystats --usage" + if (r.estimated()) "（整个 " + Fmt.uid(r.uid) + "）" else "") {
        // 原文直接显示，不做“数字与单位不分行”的处理，复制出来和系统输出一致
        SelectionContainer {
            Text(
                raw.ifEmpty { "无" },
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineBreak = LineBreak.Simple,
                ),
            )
        }
    }
}
