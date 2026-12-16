package local.powerexempt

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.view.WindowManager
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider

import local.powerexempt.Model.Row
import local.powerexempt.Model.Semantic
import local.powerexempt.Model.Status
import local.powerexempt.Model.Tag

// 各页面共用的界面构件：图标、文字、分组容器、占比条、标签、弹层后面的模糊。

// ---------- 图标与文字 ----------

/** 资源里的图标；装饰性的不带描述。 */
@Composable
internal fun Glyph(@DrawableRes res: Int, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current, description: String? = null) {
    Icon(painterResource(res), description, modifier, tint)
}

/** 一段说明文字：数字和后面的单位不分行。 */
@Composable
internal fun Prose(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = Color.Unspecified,
) {
    Text(Fmt.tieUnits(text), modifier, color = color, style = style)
}

/** 段落下面的补充说明：小一号、淡一些。 */
@Composable
internal fun Note(text: String, modifier: Modifier = Modifier) {
    Prose(text, modifier, MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun BackButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) { Glyph(R.drawable.ph_arrow_left, description = "返回") }
}

/** 应用图标；没有包或查不到图标时，用多边饼干形的浅底托一个默认图标。 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AppIcon(icon: Drawable?, size: Dp, modifier: Modifier = Modifier) {
    if (icon != null) {
        Spacer(modifier.size(size).drawBehind {
            drawIntoCanvas {
                icon.setBounds(0, 0, this.size.width.toInt(), this.size.height.toInt())
                icon.draw(it.nativeCanvas)
            }
        })
    } else {
        Box(
            modifier.size(size).clip(MaterialShapes.Cookie9Sided.toShape()).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(R.drawable.ph_android_logo, Modifier.size(size * 0.55f), MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

// ---------- 分组与排版 ----------

/** 一组相关的内容：小标题在上，内容放进同一个圆角容器。 */
@Composable
internal fun Section(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            title, Modifier.padding(horizontal = 4.dp),
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmallEmphasized,
        )
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceBright) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
    }
}

/** 容器里的小标题，用来把一组行再分开。 */
@Composable
internal fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLargeEmphasized)
}

/** 一行“名称 …… 数值”。 */
@Composable
internal fun Fact(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    labelColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    valueColor: Color = Color.Unspecified,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(Fmt.tieUnits(label), Modifier.weight(1f), color = labelColor, style = style)
        Text(Fmt.tieUnits(value), color = valueColor, style = style, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End)
    }
}

/** 只有一段的占比条用的数值。 */
private val SINGLE = doubleArrayOf(1.0)

/** “名称 数值”加一条占比条；onClick 非空时整行可点，名称用主色。 */
@Composable
internal fun BarRow(
    label: String,
    value: String,
    fraction: Double,
    color: Color = MaterialTheme.colorScheme.primary,
    onClick: (() -> Unit)? = null,
) {
    // fraction 可能因除以零成为 NaN，按 0 处理
    val f = if (fraction.isNaN()) 0f else fraction.coerceIn(0.0, 1.0).toFloat()
    val row = if (onClick == null) Modifier else {
        Modifier.clip(MaterialTheme.shapes.small).clickable(onClick = onClick).heightIn(min = 48.dp)
    }
    Column(row.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)) {
        Fact(label, value, labelColor = if (onClick == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
        // 和列表行、概览里的是同一种条，全应用的条只有一个样子
        StackedBar(SINGLE, listOf(color), { f })
    }
}

/** 一组可点的说明，各占一行，末尾带箭头。 */
@Composable
internal fun Links(links: List<Pair<String, () -> Unit>>, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        links.forEachIndexed { i, (text, onClick) ->
            SegmentedListItem(
                onClick = onClick,
                shapes = ListItemDefaults.segmentedShapes(i, links.size),
                colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
                trailingContent = { Glyph(R.drawable.ph_caret_right, Modifier.size(18.dp)) },
            ) {
                Prose(text)
            }
        }
    }
}

/** Scaffold 给的让位里除下边以外的部分：加在滚动区外面，让出顶栏和两侧的系统栏。下边的见 ScrollPage。 */
@Composable
internal fun PaddingValues.exceptBottom(): PaddingValues {
    val dir = LocalLayoutDirection.current
    return PaddingValues(start = calculateStartPadding(dir), top = calculateTopPadding(), end = calculateEndPadding(dir))
}

/**
 * 详情、系统概况、说明各页的滚动内容。bottom 是下边要让出的高度（导航条、键盘），加在滚动范围里面而不是外面：
 * 内容滚动时从导航条后面经过，滚到底时最后一项停在导航条上方。
 */
@Composable
internal fun ScrollPage(bottom: Dp, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 16.dp + bottom),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        content = content,
    )
}

// ---------- 占比条 ----------

/**
 * 分段用量条：各段和剩余的底轨都是独立的圆角块，中间留缝，整条两端全圆，样式同 Material 3 的进度条。
 * 各段按数值占比依次排开，合计占整条宽度的 fraction（0–1）。
 * fraction 到绘制时才取：它带动画时每一帧只重画这一条，不重组用到它的界面。
 */
@Composable
internal fun StackedBar(
    values: DoubleArray,
    colors: List<Color>,
    fraction: () -> Float,
    modifier: Modifier = Modifier,
    trackColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
) {
    Spacer(modifier.fillMaxWidth().height(8.dp).drawWithCache {
        // 各块共用一条路径，画之前清空重用，不是每块、每帧新建
        val path = Path()
        val gap = maxOf(2.dp.toPx(), size.height / 4f)
        // 让出缝以后不足 2dp 的段画不出来，跳过；最后一段之后如果还放得下底轨，就再留一道缝
        val min = gap + 2.dp.toPx()
        onDrawBehind {
            val w = size.width
            val sum = values.sum()
            val filled = if (sum > 0) w * fraction().coerceIn(0f, 1f) else 0f
            var last = -1
            for (i in values.indices) if (filled * values[i] / sum >= min) last = i
            val track = w - filled >= min
            var x = 0f
            var first = true
            for (i in 0..last) {
                val len = (filled * values[i] / sum).toFloat()
                if (len >= min) {
                    // 没有底轨时最后一段画到头，否则右边让出一道缝
                    val end = i == last && !track
                    piece(path, x, if (end) w else x + len - gap, first, end, colors[i])
                    first = false
                }
                x += len
            }
            if (track) piece(path, if (last < 0) 0f else filled, w, last < 0, true, trackColor)
        }
    })
}

/** 画一块：整条的最左、最右端是半圆，块与块相邻的一侧是小圆角。path 是拿来重用的，原有内容会被清掉。 */
private fun DrawScope.piece(path: Path, left: Float, right: Float, roundLeft: Boolean, roundRight: Boolean, color: Color) {
    val full = size.height / 2f
    val inner = minOf(full, 2.dp.toPx())
    val l = CornerRadius(if (roundLeft) full else inner)
    val r = CornerRadius(if (roundRight) full else inner)
    path.rewind()
    path.addRoundRect(RoundRect(Rect(left, 0f, right, size.height), l, r, r, l))
    drawPath(path, color)
}

/** 图例：圆点加名称，values 非空时后面跟加粗的数值；names 里为 null 的项跳过。每项整体换行。 */
@Composable
internal fun Legend(
    names: List<String?>,
    colors: List<Color>,
    modifier: Modifier = Modifier,
    values: List<String?>? = null,
    textColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        names.forEachIndexed { i, name ->
            if (name == null) return@forEachIndexed
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(8.dp).background(colors[i], CircleShape))
                Text(name, color = textColor, style = MaterialTheme.typography.labelMedium)
                values?.get(i)?.let { Text(it, color = valueColor, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

/** 耗电条三段的图例、颜色与数值：前台、后台合计、不分前后台（屏幕等）。 */
internal val BAR_LEGEND = listOf("前台", "后台（含前台服务、缓存）", "屏幕等不分前后台")

@Composable
@ReadOnlyComposable
internal fun barColors(): List<Color> =
    listOf(MaterialTheme.colorScheme.primary, LocalAppColors.current.backgroundBar, MaterialTheme.colorScheme.outline)

internal fun barValues(r: Row): DoubleArray = doubleArrayOf(r.state("fg"), r.background(), r.stateless())

// ---------- 标签与状态 ----------

/** 标签上的图标，相近的类型共用：Doze 与省电模式用月亮，自启动、后台运行、后台数据用开关。 */
internal fun groupIcon(group: String): Int = when (group) {
    Tags.G_IDLE, Tags.G_SAVER -> R.drawable.ph_moon
    Tags.G_BUCKET -> R.drawable.ph_hourglass_medium
    Tags.G_SP -> R.drawable.ph_bed
    Tags.G_FREEZE -> R.drawable.ph_snowflake
    Tags.G_PUSH -> R.drawable.ph_bell_ringing
    Tags.G_LOCATION -> R.drawable.ph_map_pin
    else -> R.drawable.ph_power
}

/**
 * 不可点的小标签：圆角矩形的色底，可带图标。
 * 列表每行有好几个，所以底色直接画在这一行上，不套 Surface：它每个都要多一层容器和一个裁剪图层。
 */
@Composable
internal fun Label(text: String, container: Color, content: Color, @DrawableRes icon: Int = 0) {
    Row(
        Modifier.background(container, MaterialTheme.shapes.small).padding(horizontal = 7.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != 0) Glyph(icon, Modifier.size(13.dp), content)
        Text(text, color = content, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

/** 列表行里的标签，不单独响应点击（点整行进详情）。 */
@Composable
internal fun TagLabel(tag: Tag) {
    val tone = tag.semantic.tone()
    Label(tag.name, tone.container, tone.onContainer, groupIcon(tag.group))
}

/** 可点的标签（详情、说明里用）：点开看完整解释。text 是标签上的字，默认是标签全名。 */
@Composable
internal fun TagChip(tag: Tag, modifier: Modifier = Modifier, text: String = tag.name) {
    var open by remember { mutableStateOf(false) }
    val tone = tag.semantic.tone()
    SuggestionChip(
        onClick = { open = true },
        label = { Text(text) },
        modifier = modifier,
        icon = { Glyph(groupIcon(tag.group), Modifier.size(SuggestionChipDefaults.IconSize)) },
        colors = SuggestionChipDefaults.suggestionChipColors(
            containerColor = tone.container, labelColor = tone.onContainer, iconContentColor = tone.onContainer,
        ),
        border = null,
    )
    if (open) TagInfoDialog(tag) { open = false }
}

/** 把列表筛成只带某个标签的应用；由最外层提供。 */
internal val LocalFilterByTag = staticCompositionLocalOf<(Tag) -> Unit> { {} }

@Composable
internal fun TagInfoDialog(tag: Tag, onDismiss: () -> Unit) {
    val filterByTag = LocalFilterByTag.current
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("知道了") } },
        dismissButton = {
            TextButton(onClick = {
                onDismiss()
                filterByTag(tag)
            }) { Text("只看带它的应用") }
        },
        title = { Text(tag.name) },
        text = {
            BlurBehind()
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Prose(tag.desc)
                Prose(tag.more)
                Prose("类型：" + tag.group)
            }
        },
    )
}

internal fun statusIcon(s: Status): Int = when (s) {
    Status.TOP -> R.drawable.ph_eye
    Status.FGS -> R.drawable.ph_push_pin
    Status.FROZEN -> R.drawable.ph_snowflake
    Status.BACKGROUND -> R.drawable.ph_arrows_clockwise
    else -> R.drawable.ph_pause_circle
}

/** 运行状态的颜色：前台用主色，前台服务和后台运行要注意，已冻结是安全，缓存不强调。 */
@Composable
@ReadOnlyComposable
internal fun Status.tone(): Tone = when (this) {
    Status.TOP -> MaterialTheme.colorScheme.run { Tone(primary, primaryContainer, onPrimaryContainer) }
    Status.FGS, Status.BACKGROUND -> Semantic.CAUTION.tone()
    Status.FROZEN -> Semantic.SAFE.tone()
    else -> Semantic.NEUTRAL.tone()
}

/** 运行状态：全圆的药丸，和圆角矩形的标签区分开。同 Label，底色直接画，不套 Surface。 */
@Composable
internal fun StatusPill(status: Status) {
    val tone = status.tone()
    Row(
        Modifier.background(tone.container, CircleShape).padding(start = 8.dp, end = 10.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Glyph(statusIcon(status), Modifier.size(14.dp), tone.onContainer)
        Text(status.label, color = tone.onContainer, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    }
}

/** 小指标：图标加文字。 */
@Composable
internal fun Metric(
    @DrawableRes icon: Int,
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Glyph(icon, Modifier.size(14.dp), color)
        Text(Fmt.tieUnits(text), color = color, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

// ---------- 模糊 ----------

/** 系统此刻是否允许跨窗口模糊（省电模式下会关掉）。 */
@Composable
internal fun windowBlurEnabled(): Boolean {
    val wm = LocalContext.current.getSystemService(WindowManager::class.java)
    return remember(wm) { wm.isCrossWindowBlurEnabled }
}

/** 放在对话框或底部弹层的内容里：系统允许时，把后面的界面模糊掉。 */
@Composable
internal fun BlurBehind() {
    if (!windowBlurEnabled()) return
    val view = LocalView.current
    val radius = with(LocalDensity.current) { 24.dp.roundToPx() }
    LaunchedEffect(view) {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@LaunchedEffect
        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        window.attributes = window.attributes.apply { blurBehindRadius = radius }
    }
}

// ---------- 其他 ----------

/** 包的应用信息；已停用或已对当前用户卸载的也能查到，查不到返回 null。 */
internal fun appInfo(pm: PackageManager, pkg: String): ApplicationInfo? = try {
    pm.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES)
} catch (e: PackageManager.NameNotFoundException) {
    null
}

/** 应用名，查不到时用包名。 */
internal fun appLabel(pm: PackageManager, pkg: String): String = appInfo(pm, pkg)?.loadLabel(pm)?.toString() ?: pkg

/** 按次数降序取前 n 项。 */
internal fun top(m: Map<String, Int>, n: Int): List<Map.Entry<String, Int>> = m.entries.sortedByDescending { it.value }.take(n)
