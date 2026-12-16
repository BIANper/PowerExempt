package local.powerexempt

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.TreeMap
import kotlinx.coroutines.launch

import local.powerexempt.Fmt.duration
import local.powerexempt.Model.Snapshot
import local.powerexempt.Model.SystemInfo
import local.powerexempt.Model.Tag

private val TABS = listOf("机制关系", "数据与标签")

/**
 * 说明页，分两页：“机制关系”讲各套省电机制并带本机当前的数字，“数据与标签”解释各项数据的含义和每个标签。
 * snap 为 null（还没读到数据）时只显示通用说明，不显示本机数字。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HelpPane(snap: Snapshot?, onBack: (() -> Unit)?) {
    val pager = rememberPagerState { TABS.size }
    val scope = rememberCoroutineScope()
    val surface = MaterialTheme.colorScheme.surfaceContainer
    Scaffold(
        topBar = {
            Column(Modifier.background(surface)) {
                TopAppBar(
                    title = { Text("说明", style = MaterialTheme.typography.titleLargeEmphasized) },
                    navigationIcon = { if (onBack != null) BackButton(onBack) },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = surface),
                )
                PrimaryTabRow(selectedTabIndex = pager.currentPage, containerColor = surface) {
                    TABS.forEachIndexed { i, title ->
                        Tab(
                            selected = pager.currentPage == i,
                            onClick = { scope.launch { pager.animateScrollToPage(i) } },
                            text = { Text(title) },
                            unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        containerColor = surface,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        HorizontalPager(pager, Modifier.padding(padding.exceptBottom())) { page ->
            ScrollPage(padding.calculateBottomPadding()) {
                if (page == 0) Mechanisms(snap) else DataAndTags(snap?.sys?.btEvenSplit == true)
            }
        }
    }
}

// ---------- 机制关系 ----------

@Composable
private fun Mechanisms(snap: Snapshot?) {
    Prose("安卓和小米叠加了好几套后台省电机制，管的范围和生效时机各不相同。一个应用能不能在后台运行、熄屏后能不能联网，要几层一起看。")

    Section("层级总览") {
        Layer("整机", "省电模式（手动或按电量开启）→ Doze（熄屏静置后自动进入）")
        Layer("安卓 · 按应用", "待机分组（按使用频率给配额）→ 后台限制（用户开关，最严）→ 后台数据（只管移动数据）")
        Layer("小米 · 按应用", "自启动（能否被动拉起）→ SmartPower 休眠（闲置后压缩、拦截）→ 冻结（进程直接停住）")
        Layer("绕过通道", "Doze 白名单 · 前台服务 · 小米推送：分别让应用在上面几层里保留联网、运行或收消息的能力")
        Note("同一层里越靠右越严格。几层是叠加关系：任何一层拦下都会生效，豁免也要看是哪一层的豁免。")
    }

    Section("熄屏后一条消息是怎么到达的") {
        Numbered(
            "应用自己的长连接：手机进入 Doze 后被断网，除非应用在 Doze 白名单里，或挂着前台服务。",
            "进程被冻结时，收到网络包、闹钟或被其他进程调用会临时解冻，处理完再冻结。",
            "进程不在或连不上时，服务端改走小米推送，由推送服务以应用的名义代发通知，应用不用运行。",
            "被推迟的同步和定时任务，在 Doze 的维护窗口里集中执行。",
        )
    }

    Mech(
        "省电模式",
        "整机开关，手动或按电量自动开启。开启后后台应用断网，作业和闹钟推迟，熄屏后可能限制定位；" +
            "带“省电模式·豁免”或 Doze 豁免标签的应用不受限。",
        snap?.takeIf { it.sys.powerSaveMs > 0 }?.let {
            "统计期间开启了 " + duration(it.sys.powerSaveMs) + "（占用电池时间的 " +
                Fmt.pct(it.sys.powerSaveMs.toDouble(), it.onBatteryMs.toDouble()) + "）。"
        },
        Tags.IDLE_EXC,
    )
    Mech(
        "Doze（熄屏休眠）",
        "熄屏且没充电时进入。浅度 Doze 不要求静止，深度 Doze 要求手机静止不动。" +
            "期间非豁免应用断网、唤醒锁失效、闹钟和任务推迟到维护窗口；窗口间隔越拉越长，拿起手机或亮屏就退出。",
        snap?.let { dozeNow(it.sys) },
        Tags.IDLE_SYS, Tags.IDLE_USER, Tags.IDLE_REMOVED,
    )
    Mech(
        "待机分组",
        "安卓按使用频率把每个应用放进一个分组，分组决定后台作业、闹钟、联网的配额，越少用配额越少。亮屏时也生效。",
        snap?.let { bucketsNow(it) },
        Tags.BUCKET_EXEMPT, Tags.BUCKET_RESTRICTED,
    )
    Mech(
        "后台限制",
        "用户手动打开的开关，比待机分组更严：后台不能运行作业和闹钟，不能从后台启动前台服务；" +
            "应用离开前台时，它的前台服务会被系统停掉。",
        snap?.let { "${count(it, Tags.BG_RESTRICTED)} 个应用开了后台限制" + names(it, Tags.BG_RESTRICTED) + "。" },
        Tags.BG_RESTRICTED,
    )
    Mech(
        "后台数据",
        "只管移动数据等按流量计费的网络：可以禁止某个应用在后台用移动数据，或在“省流量模式”下允许个别应用继续使用。WLAN 不受影响。",
        snap?.let { "豁免 ${count(it, Tags.NET_WL)} 项，受限 ${count(it, Tags.NET_BL)} 项。" },
        Tags.NET_WL, Tags.NET_BL,
    )
    Mech(
        "自启动（小米）",
        "应用没被你打开时，能不能被开机、系统广播或其他应用拉起。关掉后只能由你主动打开，或由系统推送等特许通道唤醒。",
        snap?.let { "${count(it, Tags.AUTOSTART)} 个应用允许自启动。" },
        Tags.AUTOSTART,
    )
    Mech(
        "SmartPower 休眠（小米）",
        "应用退到后台闲置一段时间后被转入“休眠”：内存被压缩，涉及它的闹钟、服务、Provider " +
            "和广播按名单类别拦截。名单里的应用或进程不休眠，或只放开其中一类。",
        snap?.let {
            "整个应用豁免的 ${count(it, Tags.SP_HIBERNATION)} 个、只豁免个别进程的 ${count(it, Tags.SP_PROC)} 个、" +
                "临时豁免的 ${count(it, Tags.SP_DYNAMIC)} 个。"
        },
        Tags.SP_HIBERNATION, Tags.SP_PROC, Tags.SP_DYNAMIC, Tags.SP_ALARM, Tags.SP_SERVICE, Tags.SP_BROADCAST,
    )
    Mech(
        "冻结（小米）",
        "把后台应用的进程直接冻住，不再分配 CPU；收到网络包、闹钟、被调用、推送时临时解冻。" +
            "启动应用、极致省电、过热等场景还会短时间批量冻结后台应用。",
        snap?.let { freezeNow(it) },
        Tags.FREEZE_ALLOW, Tags.FREEZE_WAKE,
    )
    Mech(
        "前台服务",
        "应用挂一个常驻通知把自己升为“前台”，系统给它前台待遇：Doze 期间仍能联网、保持唤醒，" +
            "待机分组的配额也不适用。音乐、导航、VPN、手环连接常用。",
        snap?.let { fgsNow(it) },
    )
    Mech(
        "小米推送（绕过通道）",
        "系统级消息通道：推送服务本身在 Doze 白名单里、待机分组豁免、允许自启动、休眠豁免。" +
            "集成了它的应用即使被清理、被冻结或没开自启动，也能收到通知；关掉对应通知渠道才能挡住。",
        snap?.let { "${count(it, Tags.MIPUSH)} 个应用集成了小米推送。" },
        Tags.MIPUSH,
    )

    Section("限制一个应用，由轻到重") {
        Numbered(
            "关自启动：不再被开机、广播或其他应用拉起。",
            "电池优化改回“优化”：移出 Doze 白名单。",
            "打开后台限制：后台的作业、闹钟和前台服务都停。",
        )
        Note("要保留消息，先确认它集成了小米推送。")
    }
}

@Composable
private fun Layer(name: String, desc: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(name, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLargeEmphasized)
        Prose(desc, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Numbered(vararg steps: String) {
    steps.forEachIndexed { i, step -> Prose("${i + 1}. $step", style = MaterialTheme.typography.bodySmall) }
}

/** 一个机制：标题、说明、本机现状（null 则不显示）、相关标签。 */
@Composable
private fun Mech(title: String, desc: String, now: String?, vararg tags: Tag) {
    Section(title) {
        Prose(desc, style = MaterialTheme.typography.bodySmall)
        if (now != null) Prose("本机：$now", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        if (tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (t in tags) TagChip(t) }
    }
}

/** 键是 dumpsys deviceidle 的参数名；进入深度 Doze 要依次走完静置、感应、定位几个阶段。 */
private fun dozeNow(y: SystemInfo): String? {
    val s = y.idleSettings
    fun ms(key: String): Long = s[key] ?: 0L
    val sb = StringBuilder()
    if ("light_after_inactive_to" in s) {
        sb.append("浅度：熄屏 ").append(duration(ms("light_after_inactive_to"))).append("后进入，休眠间隔从 ")
            .append(duration(ms("light_idle_to"))).append("拉长到最长 ").append(duration(ms("light_max_idle_to"))).append("。")
    }
    if ("idle_to" in s) {
        val enter = ms("inactive_to") + ms("sensing_to") + ms("locating_to") + ms("idle_after_inactive_to")
        sb.append("深度：熄屏且静止约 ").append(duration(enter)).append("后进入，休眠间隔从 ")
            .append(duration(ms("idle_to"))).append("拉长到最长 ").append(duration(ms("max_idle_to"))).append("。")
    }
    if (y.deepIdleMs > 0) {
        sb.append("统计期间深度 Doze 共 ").append(duration(y.deepIdleMs)).append("、进入 ").append(y.deepIdleCount)
            .append(" 次，浅度 ").append(duration(y.lightIdleMs)).append("。")
    }
    return sb.toString().ifEmpty { null }
}

private fun bucketsNow(snap: Snapshot): String? {
    val perBucket = TreeMap<Int, Int>()
    for (r in snap.rows) for (b in r.buckets.values) perBucket.merge(b, 1, Int::plus)
    if (perBucket.isEmpty()) return null
    return "有耗电或带标签的应用里：" + perBucket.entries.joinToString("、") { Fmt.bucket(it.key) + " " + it.value } + "。"
}

private fun freezeNow(snap: Snapshot): String {
    val freezes = snap.uidStats.values.sumOf { it.freezes }
    val thaws = snap.uidStats.values.sumOf { it.thaws }
    // 启动和场景结束时的批量解冻不算，取其余里最常见的原因
    val reason = top(snap.sys.thawReasons, 5).map { it.key }
        .firstOrNull { it != RuntimeParser.THAW_LAUNCH_END && it != RuntimeParser.THAW_SCENE_END }
    return "此刻有 ${snap.sys.frozenNow} 个进程被冻结；记录期间冻结 $freezes 次、解冻 $thaws 次。" +
        if (reason == null) "" else "除启动时的批量冻结外，最常见的解冻原因是“$reason”。"
}

private fun fgsNow(snap: Snapshot): String {
    val apps = snap.rows.filter { it.foregroundServices() > 0 }.map { it.label }
    if (apps.isEmpty()) return "此刻没有应用在跑前台服务。"
    return "此刻 ${apps.size} 个应用在跑前台服务：" + apps.take(6).joinToString("、") + (if (apps.size > 6) " 等" else "") + "。"
}

private fun count(snap: Snapshot, t: Tag): Int = snap.rows.count { it.hasTag(t) }

private fun names(snap: Snapshot, t: Tag): String {
    val l = snap.rows.filter { it.hasTag(t) }.map { it.label }
    return if (l.isEmpty()) "" else "（" + l.joinToString("、") + "）"
}

// ---------- 数据与标签 ----------

@Composable
private fun DataAndTags(btEvenSplit: Boolean) {
    Section("统计从什么时候算起") {
        Prose(
            "所有数字都是系统的耗电统计，从它上一次清零算起。清零不是在充到 100% 时发生的：" +
                "拔下充电器、且当时电量较高（通常九成以上）时，统计清零重来。首页最上面写的就是这一次清零的时刻和当时的电量。"
        )
        Prose("只充了一会儿、电量不高就拔下，统计不会清零，而是接着之前的继续累计。")
    }
    Section("耗电") {
        Prose(
            "系统对上次充电以来的估算（mAh），只按 UID 统计。几个包共用一个 UID 时（如 uid 1000），" +
                "按各包进程的 CPU 时间分摊，数值前带“≈”；分不到包的部分记作“未归属到包”。"
        )
    }
    Section("分项") {
        Prose(
            "系统把耗电按硬件分成屏幕、CPU、移动网络、蓝牙等几项，先估出整机每一项用了多少，再按各应用对这类硬件的使用量分下去：" +
                "CPU 按运行时间，屏幕按在前台显示的时间，移动网络大致按收发的数据包数。"
        )
        Prose(
            "移动网络不按射频实际为谁工作了多久分：收发的包多、但每次只占用射频一会儿的应用，分到的会比它让射频开着的时间所占的比例高。" +
                "应用详情的“耗电”页把它占的包数和射频工作时长摆在一起。"
        )
        Prose(
            "有的分项只有整机的量、不分给应用，比如息屏显示。" +
                (if (btEvenSplit) "蓝牙在本机上是近乎平均地分给几项的，和实际用量无关。" else "") +
                "分下去的合计也不一定等于整机的量。"
        )
        Prose("按某个分项排序时，列表只留分到了这一项的应用。")
    }
    Section("前台与后台") {
        Prose("按系统记录的进程状态划分：")
        Prose("前台：界面显示在屏幕上。")
        Prose("前台服务：带常驻通知在后台运行，比如音乐、导航、VPN。")
        Prose("后台：没有界面和前台服务，但进程在干活，比如推送、同步、定时任务、被其他应用调用。")
        Prose("缓存：留在内存里待复用的进程，正常不该再干活，有耗电说明它还在运行。")
        Prose("后台合计 = 后台 + 前台服务 + 缓存。屏幕耗电不分前后台，单独算。“熄屏”是另一个角度：熄屏期间的耗电，和前后台有重叠。")
    }
    Section("唤醒的几种记录") {
        Prose("唤醒闹钟：应用定的闹钟到点，把休眠中的手机叫醒。系统的耗电统计按 UID 记次数，从上次充电算起。")
        Prose(
            "闹钟服务的记录：闹钟服务自己按包记的，除了次数，还有不唤醒手机的闹钟、上次触发的时间和此刻排着的下一次。" +
                "它从开机算起，和上一条不是同一段时间，两边的次数对不上是正常的。"
        )
        Prose("网络唤醒：手机休眠时，发给应用的网络数据把手机叫醒的次数；消息、推送的长连接收到数据都算。")
        Prose(
            "唤醒锁：应用持有它的期间，熄屏后 CPU 也不睡。应用详情里是按名称的持有时长；" +
                "时间线里“长时间不放的唤醒锁”只有连续持有满一分钟的，时长从满一分钟那一刻算起。"
        )
    }
    Section("时间线") {
        Prose("来自系统的电池历史：电量每变一次、屏幕每开关一次、CPU 每睡醒一次都有一条记录。整段读出来要近一秒，所以进到那一页才读，首页刷新时不读。")
        Prose("曲线是电量百分比。各段的放电量（mAh）按电量计的读数算；读数隔几分钟才记一次，中间按前后两次读数连线估，时段越短越粗。")
        Prose("“熄屏时 CPU 醒着” = CPU 醒着的时段 − 亮屏的时段。“被叫醒”只数熄屏时从睡着到醒来的那一下；亮屏前的那一下也算。")
        Prose("系统只留最近的一部分历史。统计很久没有清零时，最早的一段可能已经不在，页面上会写明从哪一刻开始有记录。")
    }
    Section("进程的启动与结束、内存") {
        Prose("应用详情的“运行”页另读两样：系统事件日志里进程的启动与结束，以及此刻每个进程实际占用的内存。各要两三秒，进到那一页才读，首页刷新时不读。")
        Prose(
            "启动记录写明是怎么被拉起的：打开界面、服务被启动或被绑定、收到广播、数据接口被读取。" +
                "被绑定、被读取时，系统不记录是谁发起的；此刻谁绑着它的服务，看同一页的“此刻的服务”。"
        )
        Prose("结束记录写明原因，比如上滑清理、锁屏清理、空闲清理，括号里是系统原文。“没有记录原因”的是进程自己退出、崩溃或被内存回收。")
        Prose("事件日志循环覆盖，只留最近一段：手机越忙，能回看的时间越短，页面上写明从哪一刻起。和耗电统计不是同一段时间。")
        Prose("内存是 PSS：和别的进程共用的部分按进程数分摊，各进程加起来不会重复。另一个常见的数 RSS 把共用部分整份算进每个进程，会大得多。")
    }
    Section("折算与对照") {
        Prose("系统概况、时间线、首页的几个维度和应用详情里的“解读”只做三件事：做除法、排名次、把相关的数字摆在一起。")
        Prose("只陈述结果，不判断高低：多少算多，各人的标准不一样。")
        Prose("平均电流 = 放电量 ÷ 时长。每小时用掉电池的百分之几 = 平均电流 ÷ 电池容量。")
        Prose("“没进入休眠” = 熄屏合计 − 深度休眠 − 浅度休眠，时长和放电量都这样减。")
        Prose("“每 N 分一次” = 熄屏时长 ÷ 次数：唤醒只在手机睡着时才有意义，所以按熄屏时长折算。")
        Prose("“占各项合计”的分母是列表里所有项的估算之和；“相当于整机熄屏实测放电”的分母是电量计的实测值。估算只覆盖实测的一部分，两个口径不要相加。")
        Prose("带限制类标签的应用，解读里会把限制和统计期间的后台耗电写在一起。耗电从上次充电后算起，限制若是中途打开的，之前的也算在内。")
    }
    Section("标签") {
        Prose(
            "名字是“机制·状态”，比如“Doze·用户豁免”：前半是哪种机制，也是标签的类型；后半是应用在该机制下的状态。" +
                "颜色按语义：红是强豁免，橙是一般豁免，灰只说明能力，绿是受限。"
        )
    }
    for ((group, tags) in Tags.byGroup()) {
        Section(group) {
            val intro = Tags.GROUP_INTRO[group].orEmpty()
            if (intro.isNotEmpty()) Prose(intro, style = MaterialTheme.typography.bodySmall)
            for (t in tags) {
                Column {
                    TagChip(t)
                    Prose(t.desc, style = MaterialTheme.typography.bodySmall)
                    Note(t.more)
                }
            }
        }
    }
}
