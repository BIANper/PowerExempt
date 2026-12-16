package local.powerexempt

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RichTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

import local.powerexempt.Fmt.num
import local.powerexempt.Model.Snapshot

// 读数面板：深色的一块，亮暗模式下都一样，底色同应用图标。首页的概览和应用详情里的关键数字都放在这种面板上，
// 分析和说明放在普通的浅色卡片里：一眼分得出哪里是读数、哪里是解释。面板上的数据色按这块深色面调过。
private val PanelStart = Color(0xFF26336F)
private val PanelEnd = Color(0xFF141B33)
internal val PanelText = Color(0xFFF2F5FF)
internal val PanelMuted = Color(0xFFB4BEDD)
/** 面板上的细线，以及用量条里没用掉的那一截。 */
internal val PanelLine = Color(0x24FFFFFF)
/** 面板里再分出来的一块（指标、入口）的底。 */
private val PanelInset = Color(0x14FFFFFF)

/** 读数面板的底：深蓝渐变，按 shape 裁出圆角。 */
internal fun Modifier.panel(shape: Shape): Modifier = clip(shape).background(Brush.linearGradient(listOf(PanelStart, PanelEnd)))

/** 用量条的分段：前四段各对应一个耗电分项，其余分项并入“其他”，最后是不在任何分项里的。 */
private val SEG_KEYS = listOf("screen", "cpu", "mobile_radio", "bluetooth")
private val SEG_NAMES = listOf("屏幕", "CPU", "移动网络", "蓝牙", "其他", "未分项")
private val SEG_COLORS = listOf(
    Color(0xFF4D86FF), Color(0xFF9B7BFF), Color(0xFF22C3B0), Color(0xFF5CC8FF), Color(0xFFFFB020), Color(0xFF8A93AD),
)
private const val SEG_OTHER = 4
private const val SEG_UNITEMIZED = 5

/** 时间条的两段：亮屏是亮的，熄屏是暗的（暗的那段在面板上的对比度仍不低于 3）。 */
private val TIME_COLORS = listOf(Color(0xFFF2F5FF), Color(0xFF8492C4))

/**
 * 首页顶部的概览，一块读数面板，从上到下：统计从哪一刻、多少电量算起；已耗电量和占电池的比例；按分项分段的用量条；
 * 已用的总时长，以及其中亮屏、熄屏各多久；时间线和系统概况的入口。
 * status 是右上角的一句状态（数据截至的时刻或读取进度）；还没有数据时，读取中显示加载指示，读不到显示 status。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Hero(
    snap: Snapshot?,
    status: String,
    loading: Boolean,
    onOpenSystem: () -> Unit,
    onOpenTimeline: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.fillMaxWidth().panel(MaterialTheme.shapes.extraLargeIncreased).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides PanelText) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("上次充电以来", Modifier.weight(1f), style = MaterialTheme.typography.titleMediumEmphasized)
                    if (snap != null) Text(status, color = PanelMuted, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
                if (snap != null && snap.startClock > 0) {
                    // 统计从哪一刻算起：系统是在拔下充电器、当时电量较高时清零的，不一定充到了 100%，所以把那一刻的电量写出来。
                    // 每个分句内部不换行，一行放不下时只在逗号后折行
                    Text(
                        Fmt.unbreakable(Fmt.clock(snap.startClock) + if (snap.startUnplugged) " 拔下充电器" else " 开始统计") +
                            if (snap.startLevel >= 0) "，" + Fmt.unbreakable("当时电量 ${snap.startLevel}%") else "",
                        color = PanelMuted, style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (snap == null) {
                Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                    if (loading) LoadingIndicator(color = PanelText)
                    else Text(status, color = PanelMuted, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                Readings(snap, onOpenSystem, onOpenTimeline)
            }
        }
    }
}

@Composable
private fun Readings(s: Snapshot, onOpenSystem: () -> Unit, onOpenTimeline: () -> Unit) {
    val pct = if (s.capacity > 0) minOf(100, (100 * s.drain / s.capacity).roundToInt()) else 0

    // 已耗电量，右边是它占电池的比例
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Row {
                RollingNumber(s.drain, Modifier.weight(1f, fill = false).alignByBaseline())
                Text(
                    "mAh", Modifier.alignByBaseline().padding(start = 6.dp),
                    color = PanelMuted, style = MaterialTheme.typography.titleMedium,
                )
            }
            Text(
                Fmt.unbreakable("已耗电") + "，" + Fmt.unbreakable("电池共 " + num(s.capacity) + " mAh"),
                color = PanelMuted, style = MaterialTheme.typography.labelLarge,
            )
        }
        Percent(pct, s)
    }

    val seg = remember(s) {
        DoubleArray(SEG_NAMES.size).also { seg ->
            for ((key, mah) in s.sys.globalComps) seg[SEG_KEYS.indexOf(key).takeIf { it >= 0 } ?: SEG_OTHER] += mah
            seg[SEG_UNITEMIZED] = s.sys.unitemized
        }
    }
    // 太小的分段不进图例
    val names = SEG_NAMES.mapIndexed { i, name -> name.takeIf { seg[i] >= 0.5 } }
    val values = seg.map { num(it) }
    val spoken = "已耗电 " + num(s.drain) + " mAh，占电池 " + pct + "%。" +
        names.indices.filter { names[it] != null }.joinToString("，") { names[it] + " " + values[it] }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // 整条是电池容量，亮起来的部分是已耗电量，按分项分段；它是这块面板上最主要的一条，比下面的时间条粗
        val share = if (s.capacity > 0) (s.drain / s.capacity).toFloat() else 0f
        // 长出来的过程只在绘制时读，每一帧只重画这一条
        val grown = animateFloatAsState(share, MaterialTheme.motionScheme.slowSpatialSpec(), label = "share")
        StackedBar(seg, SEG_COLORS, { grown.value }, Modifier.height(14.dp).semantics { contentDescription = spoken }, PanelLine)
        Legend(names, SEG_COLORS, values = values, textColor = PanelMuted, valueColor = PanelText)
    }

    // 用了多久，其中亮屏、熄屏各多久
    if (s.onBatteryMs > 0) {
        val on = (s.onBatteryMs - s.screenOffMs).coerceAtLeast(0)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // 三个时长放在一起：上面是总时长，条下面的两头是亮屏和熄屏，各自对着自己那一段
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("已用时间", Modifier.weight(1f), color = PanelMuted, style = MaterialTheme.typography.labelLarge)
                Text(Fmt.duration(s.onBatteryMs), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            }
            StackedBar(
                doubleArrayOf(on.toDouble(), s.screenOffMs.toDouble()), TIME_COLORS, { 1f },
                Modifier.semantics {
                    contentDescription = "已用 " + Fmt.duration(s.onBatteryMs) + "，亮屏 " + Fmt.duration(on) + "，熄屏 " + Fmt.duration(s.screenOffMs)
                },
                Color.Transparent,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TimeLabel(TIME_COLORS[0], "亮屏", Fmt.duration(on))
                Spacer(Modifier.weight(1f))
                TimeLabel(TIME_COLORS[1], "熄屏", Fmt.duration(s.screenOffMs))
            }
        }
    }

    // 两个入口，各通到按时间看的一页：时间线是这段时间里一刻一刻的经过，系统概况是整段合起来的数字
    Column(Modifier.clip(MaterialTheme.shapes.large).background(PanelInset)) {
        Entry("时间线", "电量曲线，熄屏时谁叫醒了手机", onOpenTimeline)
        Box(Modifier.padding(horizontal = 14.dp).fillMaxWidth().height(1.dp).background(PanelLine))
        Entry("系统概况", "亮屏与熄屏、休眠阶段、亮度与信号、小米推送", onOpenSystem)
    }
}

/** 面板上的一个入口：名称、一行说明，末尾带箭头。 */
@Composable
private fun Entry(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
            Text(subtitle, color = PanelMuted, style = MaterialTheme.typography.bodySmall)
        }
        Glyph(R.drawable.ph_caret_right, Modifier.size(18.dp), PanelMuted)
    }
}

/** 时间条上一段的说明：色点、名称、时长。 */
@Composable
private fun TimeLabel(color: Color, name: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(name, color = PanelMuted, style = MaterialTheme.typography.labelLarge)
        Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    }
}

/**
 * 总耗电的数字：从上次的值滚到新值，途中只显示整数；栏窄时（内屏两栏）字号自动缩小，不折行。
 * 单独成一个组件：滚动的每一帧只重组这个数字，不带着整张概览卡片重算。
 */
@Composable
private fun RollingNumber(value: Double, modifier: Modifier = Modifier) {
    val rolling by animateFloatAsState(value.toFloat(), MaterialTheme.motionScheme.slowEffectsSpec(), label = "drain")
    Text(
        if (rolling == value.toFloat()) num(value) else num(rolling.roundToInt().toDouble()),
        modifier,
        style = MaterialTheme.typography.displayLarge.numeral(), maxLines = 1,
        autoSize = TextAutoSize.StepBased(minFontSize = 28.sp, maxFontSize = MaterialTheme.typography.displayLarge.fontSize),
    )
}

/**
 * 占电池的比例。点一下弹出说明：这个比例按 mAh 算，和状态栏的电量百分比不是一个口径。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Percent(pct: Int, snap: Snapshot) {
    val note = rememberTooltipState(isPersistent = true)
    val scope = rememberCoroutineScope()
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = {
            RichTooltip(title = { Text("和状态栏的电量对不上") }) {
                val system = snap.sys.dischargePct
                Prose(
                    "这里是电量计实测的放电量 ÷ 电池容量，按 mAh 算。状态栏的百分比是系统换算后显示的，和剩余的 mAh 不严格成比例，" +
                        "两者相加常会比 100% 多出一两个点。" + if (system > 0) "同一段时间里，系统记的是掉了 $system%。" else ""
                )
            }
        },
        state = note,
    ) {
        Column(
            Modifier.clip(MaterialTheme.shapes.small).clickable(onClickLabel = "说明") { scope.launch { note.show() } }
                .heightIn(min = 48.dp).padding(horizontal = 4.dp),
            horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Bottom,
        ) {
            Text("$pct%", style = MaterialTheme.typography.headlineMedium.numeral(), maxLines = 1)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("占电池", color = PanelMuted, style = MaterialTheme.typography.labelLarge)
                // 小图标提示这里可以点开看说明
                Glyph(R.drawable.ph_info, Modifier.size(14.dp), PanelMuted)
            }
        }
    }
}
