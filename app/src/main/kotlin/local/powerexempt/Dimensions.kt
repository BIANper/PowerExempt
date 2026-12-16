package local.powerexempt

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

import local.powerexempt.Analysis.Comp
import local.powerexempt.Analysis.Device
import local.powerexempt.Fmt.num
import local.powerexempt.Fmt.pct
import local.powerexempt.Fmt.shortDuration
import local.powerexempt.Model.Snapshot
import local.powerexempt.Model.SystemInfo
import local.powerexempt.Model.UidStats

// 首页列表的其他维度：同一份数据不按应用列，而是按硬件分项、省电机制、唤醒来源归拢。
// 每个维度是几节带占比条的内容，能点的行会回到应用列表，并按这一行排序或筛选。

/** 首页列表看的维度。 */
internal enum class Dim(val label: String) { APPS("应用"), COMPS("分项"), MECHS("机制"), WAKES("唤醒") }

/**
 * 维度的切换：一条凹下去的槽里放四格，选中的那格下面垫着一块浮起来的白片，和下面的卡片是同一种面。
 * 换一格时白片滑过去，到位就停，不回弹；字的颜色跟着渐变。
 * 不用现成的描边分段按钮：它的线框和页面上其他东西不是一套。
 */
@Composable
internal fun DimSwitch(selected: Dim, modifier: Modifier = Modifier, onSelect: (Dim) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val count = Dim.entries.size
    // 白片的位置（第几格，带小数）只在绘制时读：滑动的每一帧只重画这一条，不重组。
    // 用效果类的动效而不是空间类的：主题里空间类的带回弹，这里要它到位就停
    val position = animateFloatAsState(selected.ordinal.toFloat(), motion.defaultEffectsSpec(), label = "dim")
    val pill = scheme.surfaceBright
    Row(
        // 槽用比页面底色更深的一档，亮暗两种模式下都是往下凹；白片用卡片的颜色，两种模式下都比槽亮
        modifier.fillMaxWidth().clip(CircleShape).background(scheme.surfaceDim).padding(4.dp)
            .drawBehind {
                val cell = size.width / count
                drawRoundRect(pill, Offset(position.value * cell, 0f), Size(cell, size.height), CornerRadius(size.height / 2))
            }
            .selectableGroup(),
    ) {
        for (dim in Dim.entries) {
            val on = dim == selected
            val color by animateColorAsState(if (on) scheme.onSurface else scheme.onSurfaceVariant, motion.fastEffectsSpec(), label = "label")
            Box(
                // 连同槽的内边距一共 48dp 高，够得上最小的点按范围
                Modifier.weight(1f).heightIn(min = 40.dp).clip(CircleShape)
                    .selectable(selected = on, role = Role.Tab, onClick = { onSelect(dim) }),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    dim.label, color = color,
                    style = MaterialTheme.typography.labelLarge, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, maxLines = 1,
                )
            }
        }
    }
}

/**
 * 选中维度的内容；应用维度由列表自己画，不走这里。components 是各分项的汇总（和排序面板共用，由调用方算一次），onPickComp 是点了某个分项，onSortWakeups 是要看按唤醒次数排的应用列表，
 * onOpenUid 是点了一个应用，连同要停在详情的哪一页；onOpenPkg 同它，只是按包名找（闹钟是按包记的）。modifier 由列表给，带着这一项进出时的淡入淡出。
 */
@Composable
internal fun DimContent(
    dim: Dim,
    snap: Snapshot,
    components: List<Comp>,
    onPickComp: (String) -> Unit,
    onSortWakeups: () -> Unit,
    onOpenUid: (uid: Int, tab: Int) -> Unit,
    onOpenPkg: (pkg: String, tab: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 点应用进详情时停在放着相关内容的那一页：蓝牙的扫描记录在“耗电”，闹钟、唤醒锁和网络在“活动”，冻结在“运行”
    val toPower: (Int) -> Unit = { onOpenUid(it, TAB_POWER) }
    val toActivity: (Int) -> Unit = { onOpenUid(it, TAB_ACTIVITY) }
    val toRuntime: (Int) -> Unit = { onOpenUid(it, TAB_RUNTIME) }
    // 折算与对照只跟这一次读到的数据有关，算一次
    val d = remember(snap) { Analysis.device(snap) }
    Column(modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        when (dim) {
            Dim.COMPS -> {
                Components(snap, d, components, onPickComp)
                Bluetooth(snap, toPower)
            }
            Dim.MECHS -> {
                if (d.groups.isNotEmpty()) Groups(d)
                Mechanisms(snap)
            }
            Dim.WAKES -> {
                val sys = snap.sys
                if (d.wakeups > 0) WakeReasons(d, sys)
                TopApps(
                    snap, "唤醒闹钟最多的应用", { it.wakeupAlarms.toLong() }, toActivity, d.alarmNote,
                    footer = { TextButton(onClick = onSortWakeups) { Text("在应用列表里按唤醒次数看全部") } },
                )
                UpcomingAlarms(snap) { onOpenPkg(it, TAB_ACTIVITY) }
                TopApps(
                    snap, "网络唤醒最多的应用", { (it.mobileWakeups + it.wifiWakeups).toLong() }, toActivity,
                    "手机休眠时，发给应用的网络数据把手机叫醒的次数；消息、推送的长连接收到数据都算。",
                )
                TopApps(
                    snap, "持有唤醒锁最久的应用", { it.wakelockMs }, toActivity,
                    "唤醒锁放开之前，熄屏后 CPU 也不会睡。" +
                        if (sys.wakelockMs > 0) "所有应用合计 " + shortDuration(sys.wakelockMs) + "（几个同时持有的不重复算）。" else "",
                ) { shortDuration(it) }
                if (sys.kernelWakelocks.isNotEmpty()) KernelWakelocks(sys)
                if (sys.freezeFrom.isNotEmpty()) Freezing(snap, toRuntime)
                if (d.wakeups == 0 && d.alarms == 0 && sys.freezeFrom.isEmpty()) {
                    Prose("统计期间没有唤醒和冻结的记录。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Dim.APPS -> Unit
        }
    }
}

// ---------- 分项 ----------

/** 电花在哪类硬件上、各是谁用的；点一项，应用列表按这一项的耗电排。 */
@Composable
private fun Components(snap: Snapshot, d: Device, comps: List<Comp>, onPick: (String) -> Unit) {
    val y = snap.sys
    Section("耗电分项（系统估算）") {
        // 估算能解释实测放电的多少：看下面的数字时心里有个底
        Prose(d.coverageNote)
        for (c in comps) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // 系统没有分给任何应用的分项不能点：点了也没有应用可列
                BarRow(
                    Fmt.comp(c.key), num(c.mah) + " mAh · " + pct(c.mah, snap.drain), c.mah / snap.drain,
                    onClick = if (c.apps > 0) ({ onPick(c.key) }) else null,
                )
                val off = if (c.screenOff >= 0.05) "熄屏期间 " + num(c.screenOff) + " mAh。" else ""
                Note(
                    off + when {
                        y.btEvenSplit && c.key == "bluetooth" ->
                            "系统近乎平均地分给了 ${y.btSplitCount} 项，各约 " + num(y.btSplitEach) + " mAh，看不出实际是谁在用。是哪几项、各自实际扫描了多久，见下面“蓝牙”一节。"
                        c.apps == 0 -> "系统只算了整机的量，没有分给任何应用。"
                        c.top.isEmpty() -> "分到 ${c.apps} 项，每项都不到 0.05 mAh。"
                        else -> "分到 ${c.apps} 项，最多：" + c.top.joinToString("、") + "。"
                    } + if (c.key == "mobile_radio" && c.apps > 0) {
                        "系统大致按各应用收发的数据包数分，不按射频实际为谁工作了多久；应用详情的“耗电”页把两个比例摆在一起。"
                    } else {
                        ""
                    }
                )
            }
        }
        val raw = comps.map { it.key }.filterNot { Fmt.knownComp(it) }
        if (raw.isNotEmpty()) Note(raw.joinToString("、") { "“$it”" } + "是系统原名，这里还没有对应的中文名。")
        BarRow("未分项", num(y.unitemized) + " mAh · " + pct(y.unitemized, snap.drain), y.unitemized / snap.drain)
        Note("没有归到任何分项和应用的部分。" + if ("wifi" !in y.globalComps) "分项里没有 WLAN，Wi-Fi 的耗电很可能在这里。" else "")
        Note("点一个分项，应用列表只留分到这一项的应用，按这一项的耗电排列；也可以直接在应用列表的排序面板里选。")
    }
}

/** 有没有蓝牙扫描方面的记录：自己扫过、交给系统代扫过，或在后台发起扫描被系统拒绝过。 */
private fun scanned(s: UidStats): Boolean = s.btScanMs > 0 || s.btScans > 0 || s.btPiScans.isNotEmpty() || s.btControlled > 0

/**
 * 蓝牙单独一节，紧跟在分项后面：系统把蓝牙耗电近乎平均地分给几项时，分项里的数字看不出谁在用，
 * 这里把分到耗电的每一项和它实际的扫描记录摆在一起；没分到耗电但有扫描记录的也列出。点一行进它的详情。
 */
@Composable
private fun Bluetooth(snap: Snapshot, onOpenUid: (Int) -> Unit) {
    val y = snap.sys
    // 共享 UID 的蓝牙耗电记在“未归属到包”那一行上，UID 级的扫描记录也在那一行
    val split = if (y.btEvenSplit) snap.rows.filter { Analysis.splitBluetooth(it, y) >= 1 } else emptyList()
    val splitUids = split.map { it.uid }.toSet()
    val others = snap.uidStats.entries.filter { it.key !in splitUids && scanned(it.value) }.sortedByDescending { it.value.btScanMs }
    if (split.isEmpty() && others.isEmpty()) return
    val max = maxOf(split.maxOfOrNull { it.stats.btScanMs } ?: 0L, others.maxOfOrNull { it.value.btScanMs } ?: 0L)
    val marks = scanMarks(split.map { it.stats } + others.map { it.value })
    Section("蓝牙：分到的耗电和实际的扫描") {
        if (split.isNotEmpty()) {
            Prose(
                "系统估算蓝牙共 " + num(y.globalComps["bluetooth"] ?: 0.0) + " mAh，近乎平均地分给了下面 ${split.size} 项，各约 " +
                    num(y.btSplitEach) + " mAh，与实际用量无关。实际用了多少，看各自的扫描记录。"
            )
            for (r in split) ScanRow(r.label, r.uid, r.stats, max, "分到 " + num(Analysis.splitBluetooth(r, y)) + " mAh。", marks, onOpenUid)
        }
        if (others.isNotEmpty()) {
            Caption(if (split.isEmpty()) "有扫描记录的" else "没分到耗电、但有扫描记录的")
            for ((uid, s) in others) ScanRow(uidName(snap, uid), uid, s, max, "", marks, onOpenUid)
        }
        Note("扫描是找设备的过程；手环、耳机等已连接设备的通信不计在扫描里，所以没有扫描记录不等于没用蓝牙。")
        // 两个说法各占一行，前面的角标和上面行里的对应；上面没有哪一行用到的不解释
        if (marks.delegated.isNotEmpty()) Note(marks.delegated + " " + DELEGATED_SCAN)
        if (marks.rejected.isNotEmpty()) Note(marks.rejected + " " + REJECTED_SCAN)
    }
}

/** “代为扫描”“被系统拒绝”两个说法的解释，分项维度和应用详情里共用。 */
internal const val DELEGATED_SCAN = "“代为扫描”是应用把扫描条件交给系统，由系统在后台持续扫描，扫到再唤醒应用；应用进程不在时扫描照常进行。"
internal const val REJECTED_SCAN = "“被系统拒绝”是应用不在前台、也没有前台服务时发起扫描，被 HyperOS 的蓝牙服务拦下，这一次扫描没有开始。"

/** 两个说法的角标：行里写到它们时跟在后面，下面的解释以同一个角标开头。没有记录用到的说法没有角标，也不解释。 */
internal class ScanMarks(val delegated: String, val rejected: String)

/** 按出现的先后编号：有代为扫描的记录它就是 ¹，被拒绝的顺延。 */
internal fun scanMarks(stats: List<UidStats>): ScanMarks {
    val delegated = stats.any { it.btPiScans.isNotEmpty() }
    val rejected = stats.any { it.btControlled > 0 }
    return ScanMarks(if (delegated) "¹" else "", if (!rejected) "" else if (delegated) "²" else "¹")
}

/** 一项的蓝牙扫描：条的长短是实际扫描时长，下面一行是 lead（分到多少耗电）加扫描的次数、后台时长、代为扫描和被拒绝的次数。 */
@Composable
private fun ScanRow(name: String, uid: Int, s: UidStats, max: Long, lead: String, marks: ScanMarks, onOpenUid: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BarRow(
            name, if (s.btScanMs > 0) "扫描 " + shortDuration(s.btScanMs) else "没有扫描记录",
            if (max > 0) s.btScanMs.toDouble() / max else 0.0,
            onClick = { onOpenUid(uid) },
        )
        val parts = buildList {
            if (s.btScans > 0) add("扫描 ${s.btScans} 次，其中后台 " + shortDuration(s.btScanBgMs))
            if (s.btPiScans.isNotEmpty()) add("交给系统代为扫描 ${s.btPiScans.size} 次" + marks.delegated)
            if (s.btControlled > 0) add("在后台发起扫描被系统拒绝 ${s.btControlled} 次" + marks.rejected)
        }
        if (lead.isNotEmpty() || parts.isNotEmpty()) Note(lead + parts.joinToString("；"))
    }
}

// ---------- 机制 ----------

/**
 * 一套机制一节，里面每个标签一行：带它的有几项，这些项的后台耗电合计。条的长短在所有标签之间可比，颜色同标签。
 * 点一行，应用列表只留带这个标签的。
 */
@Composable
private fun Mechanisms(snap: Snapshot) {
    val uses = remember(snap) { Analysis.mechanismUse(snap) }
    val filterByTag = LocalFilterByTag.current
    val max = uses.values.maxOfOrNull { l -> l.maxOf { it.background } } ?: 0.0
    Note(
        "下面一套机制一节，每个标签一行：带它的项数，和这些项的后台耗电合计（不含系统均摊的蓝牙）。" +
            "一个应用可以同时带几个标签，各行不能相加。点一行，应用列表只留带这个标签的。",
        Modifier.padding(horizontal = 4.dp),
    )
    for ((group, tags) in uses) {
        Section(group) {
            for (u in tags) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    BarRow(
                        u.tag.name, "${u.rows} 项 · 后台 " + num(u.background) + " mAh",
                        if (max > 0) u.background / max else 0.0,
                        color = u.tag.semantic.tone().color,
                        onClick = { filterByTag(u.tag) },
                    )
                    Note("熄屏 " + num(u.screenOff) + " mAh" + if (u.top.isEmpty()) "" else "。后台最多：" + u.top.joinToString("、"))
                }
            }
        }
    }
}

/** 三方应用按带的标签分组：后台耗电落在带豁免的应用上，还是不带豁免的应用上。 */
@Composable
private fun Groups(d: Device) {
    val total = d.groups.sumOf { it.background }
    Section("豁免与后台耗电（三方应用）") {
        Prose(d.groupNote)
        for (g in d.groups) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BarRow("${g.name} · ${g.apps} 个", num(g.background) + " mAh", g.background / total)
                Note(
                    "熄屏 " + num(g.screenOff) + " mAh，唤醒闹钟 " + Fmt.count(g.alarms) + " 次，被解冻 " + Fmt.count(g.thaws) + " 次" +
                        if (g.top.isEmpty()) "" else "。后台最多：" + g.top.joinToString("、")
                )
            }
        }
        Note("同时带红色和橙色标签的算在强豁免一组。要看具体是哪些应用，点下面各节里的标签。")
    }
}

// ---------- 唤醒 ----------

@Composable
private fun WakeReasons(d: Device, y: SystemInfo) {
    Section("唤醒来源（内核记录）") {
        Prose(d.wakeNote)
        for (s in d.sources) BarRow(s.name, Fmt.count(s.count) + " 次 · " + pct(s.count.toDouble(), d.wakeups.toDouble()), s.count.toDouble() / d.wakeups)
        Note("按原因名称里的关键字归类：定时器是闹钟和实时时钟，基带是移动网络，认不出的归“其他”。下面是原始记录里次数最多的。")
        for (s in y.wakeReasons.take(10)) {
            if (s.count <= 0) continue
            val source = Analysis.wakeSource(s.name).takeIf { it != Analysis.SOURCE_OTHER }
            Fact(
                s.name, (if (source == null) "" else "$source · ") + "${s.count} 次",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}


@Composable
private fun KernelWakelocks(y: SystemInfo) {
    val max = y.kernelWakelocks[0].ms
    Section("内核唤醒锁（按持有时长）") {
        Note("内核里阻止手机挂起的锁。PowerManagerService.WakeLocks 是所有应用唤醒锁的合计。")
        for (s in y.kernelWakelocks.take(8)) {
            BarRow(s.name, shortDuration(s.ms) + " · ${s.count} 次", s.ms.toDouble() / max)
        }
    }
}

@Composable
private fun Freezing(snap: Snapshot, onOpenUid: (Int) -> Unit) {
    val y = snap.sys
    val total = y.thawReasons.values.sum()
    Section("冻结与解冻（${y.freezeFrom} 至 ${y.freezeTo}）") {
        Note(
            "后台应用会被冻结（进程完全停住），有消息、闹钟或被调用时再解冻；解冻越频繁，越常在后台被叫醒。" +
                "此刻冻结着 ${y.frozenNow} 个进程。"
        )
        Caption("解冻原因")
        for ((reason, n) in top(y.thawReasons, 6)) BarRow(reason, "$n 次", n.toDouble() / total)
    }
    TopApps(snap, "被解冻最多的应用", { it.thaws.toLong() }, onOpenUid)
}

/**
 * 按 amount 取值最大的 10 个 UID，点了打开对应应用；一个都没有时不显示。lead 是开头的一句总述，footer 是列表后面另加的内容，
 * text 把数值写成字（默认是次数）。
 */
@Composable
private fun TopApps(
    snap: Snapshot,
    title: String,
    amount: (UidStats) -> Long,
    onOpenUid: (Int) -> Unit,
    lead: String = "",
    footer: @Composable () -> Unit = {},
    text: (Long) -> String = { "$it 次" },
) {
    val apps = snap.uidStats.entries.filter { amount(it.value) > 0 }.sortedByDescending { amount(it.value) }
    if (apps.isEmpty()) return
    val max = amount(apps[0].value)
    Section(title) {
        if (lead.isNotEmpty()) Prose(lead)
        for ((uid, s) in apps.take(10)) {
            val n = amount(s)
            BarRow(uidName(snap, uid), text(n), n.toDouble() / max, onClick = { onOpenUid(uid) })
        }
        footer()
    }
}

/** 接下来最先到点的这么多个。 */
private const val UPCOMING = 8

/**
 * 此刻排着的、会把手机叫醒的闹钟，按到点的先后：接下来是谁、什么时候叫醒手机。前面几节都是已经发生的，这一节是排好了还没发生的。
 * 点一行进那个应用的“活动”页。
 */
@Composable
private fun UpcomingAlarms(snap: Snapshot, onOpenPkg: (String) -> Unit) {
    val waking = remember(snap) { snap.alarms.filter { it.wakeup && it.pending > 0 }.sortedBy { it.nextInMs } }
    if (waking.isEmpty()) return
    // 闹钟是按包记的：名称用包所在那一行的
    val labels = remember(snap) { HashMap<String, String>().also { m -> for (r in snap.rows) for (p in r.pkgs) m[p] = r.label } }
    Section("接下来的唤醒闹钟（此刻排着 ${waking.sumOf { it.pending }} 个）") {
        for (a in waking.take(UPCOMING)) {
            Column(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { onOpenPkg(a.pkg) }.heightIn(min = 48.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
            ) {
                Fact(
                    labels[a.pkg] ?: a.pkg, if (a.nextInMs > 0) Fmt.duration(a.nextInMs) + "后" else "已到点",
                    labelColor = MaterialTheme.colorScheme.primary,
                )
                Note(a.name + "，" + alarmNext(a).substringAfter("，"))
            }
        }
        val rest = waking.size - UPCOMING
        Note(
            (if (rest > 0) "另有 $rest 个排在后面。" else "") +
                "到点时间是此刻的安排：不准时的闹钟，系统会在允许的范围内往后推，和别的凑到一起触发；休眠越深推得越多。"
        )
    }
}
