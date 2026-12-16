package local.powerexempt

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import java.util.TimeZone
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

import local.powerexempt.Fmt.duration
import local.powerexempt.Fmt.num
import local.powerexempt.Fmt.pct
import local.powerexempt.Fmt.shortDuration
import local.powerexempt.History.Period
import local.powerexempt.History.Scope
import local.powerexempt.Model.Snapshot

// 时间线：上次充电以来一刻一刻的经过，来自电池历史。首页和系统概况给的是整段合起来的数字，这里看得出是哪一段掉得快、那一段里发生了什么。
// 电池历史整段导出要近一秒，进到这一页才读（Session.loadHistory）。

/** 曲线和它下面的面，按读数面板的深色底调的。 */
private val CurveLine = Color(0xFFF2F5FF)
private val CurveFill = Color(0xFF4D86FF)
/** 三条状态带：亮屏、熄屏时 CPU 醒着、插着充电器。 */
private val ScreenBand = Color(0xFFF2F5FF)
private val AwakeBand = Color(0xFFFFB020)
private val ChargeBand = Color(0xFF22C3B0)

/** 不短于这么久的熄屏才单独列成一段。 */
private const val MIN_PERIOD = 10 * 60_000L
/** 熄屏的段太多时只列最长的这么多段。 */
private const val MAX_PERIODS = 8

/**
 * snap 为 null 表示首页的数据还没读到；onOpenUid 是点应用名时打开该 UID 的详情，连同要停在哪一页；
 * onBack 为 null 表示两栏，不显示返回；snackbar 只在单栏时给。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun TimelinePane(
    session: Session,
    snap: Snapshot?,
    onOpenUid: (uid: Int, tab: Int) -> Unit,
    onBack: (() -> Unit)?,
    snackbar: SnackbarHostState?,
) {
    // 进到这一页时读一次；这一页开着、首页的数据又刷新了，再跟着读一次
    LaunchedEffect(session.loads) { session.loadHistory() }
    val h = session.history
    val error = session.historyError
    val surface = MaterialTheme.colorScheme.surfaceContainer
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("时间线", style = MaterialTheme.typography.titleLargeEmphasized) },
                subtitle = { Text("上次充电以来的经过") },
                navigationIcon = { if (onBack != null) BackButton(onBack) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = surface, scrolledContainerColor = surface),
            )
        },
        snackbarHost = { if (snackbar != null) SnackbarHost(snackbar) },
        containerColor = surface,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        when {
            snap != null && h != null && h.levels.size > 0 && h.to > h.from -> {
                ScrollPage(padding.calculateBottomPadding(), Modifier.padding(padding.exceptBottom())) { Timeline(h, snap, onOpenUid) }
            }
            else -> Box(Modifier.fillMaxSize().padding(padding).padding(24.dp), contentAlignment = Alignment.Center) {
                when {
                    error != null -> Prose(error, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    h != null -> Prose("电池历史里没有上次充电以来的记录。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> LoadingIndicator()
                }
            }
        }
    }
}

@Composable
private fun Timeline(h: History, snap: Snapshot, onOpenUid: (Int, Int) -> Unit) {
    val all = remember(h) { h.offPeriods(MIN_PERIOD) }
    // 段太多时留最长的几段，仍按时间先后排
    val periods = remember(all) {
        if (all.size <= MAX_PERIODS) all else all.sortedByDescending { it.ms() }.take(MAX_PERIODS).sortedBy { it.from }
    }
    // 选中的一段熄屏；没选时下面几节算的是全程
    var selected by remember(h) { mutableStateOf<Period?>(null) }
    val picked = selected
    val scope = remember(h, picked) { if (picked == null) h.scope(h.from, h.to) else h.scope(picked.from, picked.to) }
    // 各节标题后面带上范围：选了一段就写这一段的起止
    val range = if (picked == null) "" else "（" + Fmt.time(picked.from) + " – " + Fmt.time(picked.to) + "）"

    Chart(h, picked)
    // 历史只留最近的一部分时，最早的一条比统计开始晚得多
    if (snap.startClock > 0 && h.from - snap.startClock > 5 * 60_000L) {
        Note(
            "系统只留着 " + Fmt.clock(h.from) + " 以后的电池历史，统计开始（" + Fmt.clock(snap.startClock) + "）到那之前的经过已经不在了。",
            Modifier.padding(horizontal = 4.dp),
        )
    }
    Periods(periods, all.size, picked) { selected = if (picked === it) null else it }
    Awake(scope, range)
    if (scope.reasons > 0) Reasons(scope, range)
    if (scope.netWakes.isNotEmpty()) NetWakes(scope, range, snap) { onOpenUid(it, TAB_ACTIVITY) }
    val holds = scope.holds.filter { it.ms >= 1000 }
    if (holds.isNotEmpty()) Holds(holds, range, snap) { onOpenUid(it, TAB_ACTIVITY) }
    if (scope.screenWakes.isNotEmpty()) ScreenWakes(scope, range, snap)
}

// ---------- 曲线 ----------

/**
 * 读数面板：上面一行读数，中间是电量曲线，下面几条状态带和时间刻度。在曲线上点一下或按住左右拖，读数换成那一刻的；
 * selected 是下面选中的一段熄屏，曲线上用一块浅色标出。
 */
@Composable
private fun Chart(h: History, selected: Period?) {
    // 看的是哪一刻；null 表示没在看，读数显示全程
    var cursor by remember(h) { mutableStateOf<Long?>(null) }
    val span = h.to - h.from
    val charging = h.plugged.isNotEmpty()

    // 纵轴取整到 10%，至少留 20% 的范围：掉得少的时候曲线也不会被放大成悬崖
    val top = minOf(100, ceil(h.levels.maxOf { it[1] } / 10.0).toInt() * 10)
    val bottom = minOf(top - 20, floor((h.levels.minOf { it[1] } - 1) / 10.0).toInt() * 10).coerceAtLeast(0)
    val gridStep = if (top - bottom <= 40) 10 else 20

    val measurer = rememberTextMeasurer()
    val label = MaterialTheme.typography.labelSmall.copy(color = PanelMuted)
    val spoken = "电量曲线：" + Fmt.clock(h.from) + " 是 ${h.levels.first()[1]}%，" + Fmt.clock(h.to) + " 是 ${h.levels.last()[1]}%"

    CompositionLocalProvider(LocalContentColor provides PanelText) {
        Column(
            Modifier.fillMaxWidth().panel(MaterialTheme.shapes.extraLarge).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 读数自己去取光标的位置：拖动时只重组读数这一小块，图只重画
            Readout(h, { cursor }) { cursor = null }
            val bands = if (charging) 3 else 2
            Spacer(
                Modifier.fillMaxWidth().height(CURVE_TOP + CURVE_HEIGHT + BAND_GAP + BAND_PITCH * bands + AXIS_HEIGHT)
                    .semantics { contentDescription = spoken }
                    .pointerInput(h) { detectTapGestures { cursor = h.from + (it.x / size.width * span).toLong().coerceIn(0, span) } }
                    .pointerInput(h) {
                        detectHorizontalDragGestures { change, _ ->
                            cursor = h.from + (change.position.x / size.width * span).toLong().coerceIn(0, span)
                            change.consume()
                        }
                    }
                    .drawWithCache {
                        // 曲线、各条带子的深浅、刻度的文字只在尺寸或数据变了时重算；拖动时每一帧只重画
                        val w = size.width
                        val curveTop = CURVE_TOP.toPx()
                        val curveBottom = curveTop + CURVE_HEIGHT.toPx()
                        val x = { t: Long -> ((t - h.from).toDouble() / span * w).toFloat() }
                        val y = { level: Float -> curveBottom - (level - bottom) / (top - bottom) * (curveBottom - curveTop) }

                        val line = Path()
                        h.levels.forEachIndexed { i, p -> if (i == 0) line.moveTo(x(p[0]), y(p[1].toFloat())) else line.lineTo(x(p[0]), y(p[1].toFloat())) }
                        line.lineTo(w, y(h.levels.last()[1].toFloat()))
                        val area = Path().apply {
                            addPath(line)
                            lineTo(w, curveBottom)
                            lineTo(x(h.levels.first()[0]), curveBottom)
                            close()
                        }
                        val fill = Brush.verticalGradient(listOf(CurveFill.copy(alpha = 0.5f), CurveFill.copy(alpha = 0f)), curveTop, curveBottom)

                        val grid = (bottom..top step gridStep).map { it to measurer.measure("$it%", label) }

                        // 带子按 2dp 一格算深浅：熄屏后的唤醒大多只有几秒，一段段画出来比一个像素还窄
                        val bins = (w / 2.dp.toPx()).toInt().coerceAtLeast(1)
                        val bandTop = curveBottom + BAND_GAP.toPx()
                        val pitch = BAND_PITCH.toPx()
                        val bandHeight = BAND_HEIGHT.toPx()
                        val strips = buildList {
                            add(h.density(h.screenOn, bins) to ScreenBand)
                            add(h.density(h.awakeOff, bins) to AwakeBand)
                            if (charging) add(h.density(h.plugged, bins) to ChargeBand)
                        }
                        val clips = strips.indices.map { i ->
                            Path().apply {
                                addRoundRect(RoundRect(Rect(0f, bandTop + i * pitch, w, bandTop + i * pitch + bandHeight), CornerRadius(bandHeight / 2)))
                            }
                        }
                        val bandsBottom = bandTop + (strips.size - 1) * pitch + bandHeight

                        // 时间刻度落在整点上，间隔取到全程不超过五个
                        val hours = listOf(1, 2, 3, 4, 6, 12, 24, 48).firstOrNull { span / (it * 3_600_000.0) <= 5 } ?: 72
                        val step = hours * 3_600_000L
                        val offset = TimeZone.getDefault().getOffset(h.from)
                        val ticks = generateSequence((h.from + offset + step - 1) / step * step - offset) { it + step }
                            .takeWhile { it <= h.to }
                            .map { it to measurer.measure(Fmt.time(it), label) }.toList()
                        val hairline = 1.dp.toPx()

                        onDrawBehind {
                            for ((level, _) in grid) {
                                val gy = y(level.toFloat())
                                drawLine(PanelLine, Offset(0f, gy), Offset(w, gy), hairline)
                            }
                            selected?.let { p ->
                                val left = x(p.from)
                                val right = x(p.to)
                                drawRect(PanelText.copy(alpha = 0.14f), Offset(left, curveTop), Size(right - left, bandsBottom - curveTop))
                                drawLine(PanelMuted, Offset(left, curveTop), Offset(left, bandsBottom), hairline)
                                drawLine(PanelMuted, Offset(right, curveTop), Offset(right, bandsBottom), hairline)
                            }
                            drawPath(area, fill)
                            drawPath(line, CurveLine, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                            // 刻度的文字靠右、写在各自那条线的上方：电量是从左上往右下掉的，右上这一角通常空着，不压着曲线
                            for ((level, text) in grid) {
                                drawText(text, topLeft = Offset(w - text.size.width, y(level.toFloat()) - text.size.height - 2.dp.toPx()))
                            }
                            strips.forEachIndexed { i, (density, color) -> band(density, color, bandTop + i * pitch, bandHeight, clips[i]) }
                            for ((t, text) in ticks) {
                                val tx = x(t)
                                drawLine(PanelLine, Offset(tx, curveTop), Offset(tx, bandsBottom), hairline)
                                drawText(text, topLeft = Offset((tx - text.size.width / 2f).coerceIn(0f, w - text.size.width), bandsBottom + 4.dp.toPx()))
                            }
                            cursor?.let { t ->
                                val cx = x(t)
                                drawLine(PanelText, Offset(cx, curveTop), Offset(cx, bandsBottom), hairline)
                                drawCircle(PanelEndDot, 6.dp.toPx(), Offset(cx, y(levelOnCurve(h, t))))
                                drawCircle(PanelText, 4.dp.toPx(), Offset(cx, y(levelOnCurve(h, t))))
                            }
                        }
                    }
            )
            Legend(
                listOf("亮屏", "熄屏时 CPU 醒着", "充电".takeIf { charging }), listOf(ScreenBand, AwakeBand, ChargeBand),
                textColor = PanelMuted,
            )
            Text("在曲线上点一下或按住左右拖，看某一刻的电量和状态。", color = PanelMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** 图上各部分的高度：曲线上方给最高一条刻度的文字留的空、曲线、曲线到带子的间隔、每条带子的高和间距、时间刻度的文字。 */
private val CURVE_TOP = 16.dp
private val CURVE_HEIGHT = 132.dp
private val BAND_GAP = 10.dp
private val BAND_HEIGHT = 6.dp
private val BAND_PITCH = 10.dp
private val AXIS_HEIGHT = 14.dp

/** 光标圆点外面的一圈，和面板的底色接近，让圆点从曲线上分出来。 */
private val PanelEndDot = Color(0xFF1B2550)

/** 一条状态带：底是一条淡的轨，上面每一格按 density（这一格里占了多大比例）定深浅；clip 是这条带子的圆角外形。 */
private fun DrawScope.band(density: FloatArray, color: Color, top: Float, height: Float, clip: Path) {
    clipPath(clip) {
        drawRect(PanelLine, Offset(0f, top), Size(size.width, height))
        val cell = size.width / density.size
        for (i in density.indices) {
            val d = density[i]
            // 占得再少也要看得见；多少用平方根拉开，几秒钟的唤醒不至于淡到没有
            if (d > 0f) drawRect(color.copy(alpha = 0.3f + 0.7f * sqrt(d)), Offset(i * cell, top), Size(cell + 0.5f, height))
        }
    }
}

/** t 时刻曲线上的高度：曲线是把电量变化的各点连起来的，中间按直线取。 */
private fun levelOnCurve(h: History, t: Long): Float {
    val points = h.levels
    val i = points.indexOfLast { it[0] <= t }
    if (i < 0) return points.first()[1].toFloat()
    if (i == points.size - 1) return points[i][1].toFloat()
    val a = points[i]
    val b = points[i + 1]
    return a[1] + (b[1] - a[1]) * (t - a[0]).toFloat() / (b[0] - a[0])
}

/** 面板顶上的读数：没在看某一刻时是全程的起止电量；在看时是那一刻的电量、时刻和状态，右边的叉取消。两种情况占的高度一样。 */
@Composable
private fun Readout(h: History, at: () -> Long?, onClear: () -> Unit) {
    val cursor = at()
    Row(Modifier.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            val big = MaterialTheme.typography.headlineSmall.numeral()
            if (cursor == null) {
                Text("${h.levels.first()[1]}% → ${h.levels.last()[1]}%", style = big, maxLines = 1)
                Text(Fmt.clock(h.from) + " 至 " + Fmt.clock(h.to), color = PanelMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            } else {
                val charge = h.chargeAt(cursor)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${h.levelAt(cursor)}%", Modifier.alignByBaseline(), style = big, maxLines = 1)
                    if (charge >= 0) {
                        Text(
                            Fmt.tieUnits("电量计 " + num(charge) + " mAh"), Modifier.alignByBaseline(),
                            color = PanelMuted, style = MaterialTheme.typography.labelLarge, maxLines = 1,
                        )
                    }
                }
                val state = when {
                    History.within(h.plugged, cursor) -> "插着充电器"
                    History.within(h.screenOn, cursor) -> "亮屏"
                    History.within(h.awake, cursor) -> "熄屏，CPU 醒着"
                    else -> "熄屏，CPU 睡着"
                }
                Text(Fmt.clock(cursor) + "，" + state, color = PanelMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
        }
        if (cursor != null) IconButton(onClick = onClear) { Glyph(R.drawable.ph_x, description = "不看这一刻") }
    }
}

// ---------- 熄屏的各段 ----------

/**
 * 各段熄屏，一段一行：起止和时长，下面是这一段放了多少电、CPU 醒了多久。点一行选中它（再点一次取消）：
 * 曲线上标出这一段，后面几节只算这一段。total 是全部的段数，列出来的可能只是其中最长的几段。
 */
@Composable
private fun Periods(periods: List<Period>, total: Int, selected: Period?, onPick: (Period) -> Unit) {
    Section("熄屏的各段") {
        if (periods.isEmpty()) {
            Prose("没有连续 10 分钟以上的熄屏。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Section
        }
        for (p in periods) PeriodRow(p, p === selected) { onPick(p) }
        Note(
            (if (total > periods.size) "连续 10 分钟以上的熄屏共 $total 段，只列最长的 ${periods.size} 段。" else "只列连续 10 分钟以上的。") +
                "点一段，曲线上标出它，下面几节只算这一段；再点一次回到全程。" +
                "放电量按电量计的读数算，读数隔几分钟才记一次，时段越短越粗。"
        )
    }
}

@Composable
private fun PeriodRow(p: Period, selected: Boolean, onClick: () -> Unit) {
    val tint by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        MaterialTheme.motionScheme.fastEffectsSpec(), label = "period",
    )
    Column(
        Modifier.fillMaxWidth()
            // 选中的底色比文字宽出一圈，文字仍和卡片里别的内容对齐
            .drawBehind {
                val out = 8.dp.toPx()
                drawRoundRect(tint, Offset(-out, 0f), Size(size.width + 2 * out, size.height), CornerRadius(12.dp.toPx()))
            }
            .clip(MaterialTheme.shapes.small)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = 56.dp).padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Fact(Fmt.clock(p.from) + " – " + Fmt.time(p.to), duration(p.ms()), labelColor = MaterialTheme.colorScheme.primary)
        val drain = when {
            p.plugged -> "期间插过充电器，电量 ${p.levelFrom}% → ${p.levelTo}%"
            p.mah >= 0 -> "放电 " + num(p.mah) + " mAh，平均 " + num(Fmt.mA(p.mah, p.ms())) + " mA"
            else -> "电量 ${p.levelFrom}% → ${p.levelTo}%"
        }
        Note(
            drain + "；CPU 醒着 " + shortDuration(p.awakeMs) + "（" + pct(p.awakeMs.toDouble(), p.ms().toDouble()) + "），被叫醒 " +
                Fmt.count(p.wakeups) + " 次"
        )
    }
}

// ---------- 选中范围里发生了什么 ----------

/** 熄屏时 CPU 醒了多久：一条占比条和一句折算。 */
@Composable
private fun Awake(s: Scope, range: String) {
    Section("熄屏时 CPU 醒了多久$range") {
        if (s.offMs > 0) {
            val share = s.awakeMs.toFloat() / s.offMs
            StackedBar(doubleArrayOf(1.0), listOf(LocalAppColors.current.backgroundBar), { share }, Modifier.height(10.dp))
        }
        Prose(Analysis.awake(s))
        Note("熄屏后没事可做时 CPU 会睡下去，这时耗电最低；被叫醒一次，要醒几秒才能再睡。亮屏时 CPU 一直醒着，不算在内。")
    }
}

/** 内核记下的唤醒原因：按来源归类，再列出次数最多的原始记录。 */
@Composable
private fun Reasons(s: Scope, range: String) {
    Section("被什么叫醒$range") {
        Prose(Analysis.reasons(s))
        for (source in s.sources) {
            BarRow(source.name, Fmt.count(source.count) + " 次 · " + pct(source.count.toDouble(), s.reasons.toDouble()), source.count.toDouble() / s.reasons)
        }
        Note("按原因名称里的关键字归类：定时器是闹钟和实时时钟，基带是移动网络，认不出的归“其他”。下面是原始记录里次数最多的。")
        val top = s.sources.flatMap { source -> source.reasons.map { source.name to it } }.sortedByDescending { it.second.count }.take(8)
        for ((source, reason) in top) {
            Fact(
                reason.name, (if (source == Analysis.SOURCE_OTHER) "" else "$source · ") + "${reason.count} 次",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** 被发给哪个应用的网络数据叫醒：按应用，点一行进它的“活动”页。 */
@Composable
private fun NetWakes(s: Scope, range: String, snap: Snapshot, onOpenUid: (Int) -> Unit) {
    val total = s.netWakes.sumOf { it.count }
    val max = s.netWakes[0].count
    Section("网络数据叫醒手机$range") {
        Prose("共 " + Fmt.count(total) + " 次：手机睡着时，发给下面这些应用的数据包到了，把它叫醒。")
        for (c in s.netWakes.take(8)) BarRow(uidName(snap, c.uid), "${c.count} 次", c.count.toDouble() / max, onClick = { onOpenUid(c.uid) })
        if (s.netWakes.size > 8) Note("另有 ${s.netWakes.size - 8} 个应用，次数都更少。")
    }
}

/** 连续持有超过一分钟的唤醒锁：谁的、叫什么、多久。 */
@Composable
private fun Holds(holds: List<History.Held>, range: String, snap: Snapshot, onOpenUid: (Int) -> Unit) {
    val max = holds[0].ms
    Section("长时间不放的唤醒锁$range") {
        for (hold in holds.take(8)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BarRow(uidName(snap, hold.uid), shortDuration(hold.ms) + " · ${hold.count} 次", hold.ms.toDouble() / max, onClick = { onOpenUid(hold.uid) })
                Note(hold.name)
            }
        }
        Note("一把唤醒锁连续持有满一分钟，系统才在历史里记一笔，时长从满一分钟那一刻算起。持有期间 CPU 不会睡。")
    }
}

/** 屏幕是被什么点亮的：系统记的原因写法很细，认得出的按同一种说法合并计数，下面附上原文和发起的应用。 */
@Composable
private fun ScreenWakes(s: Scope, range: String, snap: Snapshot) {
    val total = s.screenWakes.sumOf { it.count }
    val groups = remember(s) {
        s.screenWakes.groupBy { Analysis.screenWake(it.text) }.entries.sortedByDescending { e -> e.value.sumOf { it.count } }
    }
    Section("屏幕被点亮 $total 次$range") {
        for ((name, items) in groups.take(8)) {
            val n = items.sumOf { it.count }
            val raw = items.map { it.text }.distinct()
            val who = items.map { uidName(snap, it.uid) }.distinct()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BarRow(name, "$n 次", n.toDouble() / total)
                // 没认出来的，上面一行已经是原文，不再重复
                val original = if (raw.size == 1 && raw[0] == name) "" else raw.take(3).joinToString("、") + (if (raw.size > 3) " 等" else "") + "；"
                Note(original + "由 " + who.joinToString("、") + " 发起")
            }
        }
    }
}
