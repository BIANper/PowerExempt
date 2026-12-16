package local.powerexempt

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RichTooltip
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

import local.powerexempt.Model.Row
import local.powerexempt.Model.Tag

/** 带选中标签里的任意一个就算；没选时都通过。 */
internal fun matchesTags(r: Row, selected: Set<Tag>): Boolean = selected.isEmpty() || selected.any { r.hasTag(it) }

/** 面板展开到最高时，上沿离状态栏下沿多远。 */
private val SHEET_TOP_GAP = 8.dp

/**
 * 筛选、排序两个面板共用的外框，和各页面是同一套样子：页面的底色，标题与一行说明（样式同页面的顶栏），
 * 下面是带小标题的白色圆角卡片（Section）。action 放在标题右边，footer 固定在底部、不随内容滚动（null 表示没有）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(
    title: String,
    subtitle: String,
    onDismiss: () -> Unit,
    action: @Composable () -> Unit = {},
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // 内容多时也不顶到屏幕顶部：让出状态栏，再留一道空。外屏上边是大圆角，面板贴到顶会和屏幕的圆角挤在一起，
        // 留出这一截，面板自己的圆角和上面压暗的页面都看得见，知道它是盖在页面上的一层
        modifier = Modifier.statusBarsPadding().padding(top = SHEET_TOP_GAP),
        // 不停在半高，直接展开到内容的高度
        sheetState = rememberBottomSheetState(SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        BlurBehind()
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLargeEmphasized)
                    Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
                action()
            }
            // 中间放不下时自己滚动，底部的按钮始终可见
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
                content = content,
            )
            // 滚动的内容和底部的按钮之间留一道空，卡片不贴着按钮被截断
            if (footer != null) Box(Modifier.padding(top = 12.dp)) { footer() }
        }
    }
}

/**
 * 筛选面板：条目都可以多选，改动立即作用到列表。
 * 第一节是应用的属性；第二节一行一个机制，条目是它的各个状态和带这个标签的项数（counts），点机制名整行选中或取消。
 */
@Composable
internal fun FilterSheet(state: HomeState, counts: Map<Tag, Int>, shown: Int, onDismiss: () -> Unit) {
    Sheet(
        "筛选", "符合的有 $shown 项", onDismiss,
        action = {
            TextButton(
                onClick = {
                    state.thirdParty = false
                    state.running = false
                    state.tags = emptySet()
                },
                enabled = state.conditions > 0,
            ) { Text("清除") }
        },
        footer = {
            // 和首页的悬浮工具栏同一个颜色：它们是同一级的操作面
            val bar = toolbarColors()
            Button(
                onClick = onDismiss, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = bar.toolbarContainerColor, contentColor = bar.toolbarContentColor),
            ) { Text("完成") }
        },
    ) {
        Section("应用") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice("三方", state.thirdParty) { state.thirdParty = !state.thirdParty }
                Choice("运行中", state.running) { state.running = !state.running }
            }
        }
        Section("标签") {
            Column {
                for (tags in Tags.byGroup().values) {
                    // 机制名就是标签名“·”前面的一段；只有一个状态的机制，名称不用可点
                    val all = state.tags.containsAll(tags)
                    Line(
                        tags[0].name.substringBefore('·'),
                        onClick = if (tags.size > 1) ({ state.tags = if (all) state.tags - tags.toSet() else state.tags + tags }) else null,
                    ) {
                        for (t in tags) TagChoice(t, counts[t] ?: 0, t in state.tags) {
                            state.tags = if (t in state.tags) state.tags - t else state.tags + t
                        }
                    }
                }
            }
            Note("带任意一个选中的标签就算符合。数字是带这个标签的项数；点蓝色的机制名整行选中或取消，长按标签看说明。")
        }
    }
}

/**
 * 排序面板，样子同筛选面板：第一节是整体的几种排序依据，第二节是按某个硬件分项的耗电排（comps，耗电多的在前）。
 * 只能选一个，选了立即生效并收起（onPick）。
 */
@Composable
internal fun SortSheet(state: HomeState, comps: List<String>, onPick: () -> Unit, onDismiss: () -> Unit) {
    Sheet("排序", "应用列表按选中的一项从大到小排", onDismiss) {
        Section("整体") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (sort in Sort.entries) {
                    Choice(sort.label, state.comp == null && state.sort == sort) {
                        state.sort = sort
                        state.comp = null
                        onPick()
                    }
                }
            }
        }
        if (comps.isNotEmpty()) {
            Section("分项耗电") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (key in comps) {
                        Choice(Fmt.comp(key), state.comp == key) {
                            state.comp = key
                            onPick()
                        }
                    }
                }
            }
        }
    }
}

/** 面板里的一行：左边是名称（onClick 非空时可点，用主色），右边的条目放不下就折行。排法同详情里“各套机制下的状态”。 */
@Composable
private fun Line(name: String, onClick: (() -> Unit)?, content: @Composable () -> Unit) {
    Row {
        val label = Modifier.width(76.dp).heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
        Box(if (onClick == null) label else label.clickable(onClick = onClick), contentAlignment = Alignment.CenterStart) {
            Text(
                name, style = MaterialTheme.typography.labelLarge,
                color = if (onClick == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
            )
        }
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

/**
 * 一个可勾选的条目：前面是 icon（0 表示没有），选中时换成对勾；tone 非空时用它的底色和字色，选中再加一圈描边。
 * 带 tone 和 icon 时就是应用里标签的样子。
 */
@Composable
private fun Choice(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    tone: Tone? = null,
    @DrawableRes icon: Int = 0,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(text) },
        modifier = modifier,
        leadingIcon = when {
            selected -> ({ Glyph(R.drawable.ph_check, Modifier.size(FilterChipDefaults.IconSize)) })
            icon != 0 -> ({ Glyph(icon, Modifier.size(FilterChipDefaults.IconSize)) })
            else -> null
        },
        colors = if (tone == null) FilterChipDefaults.filterChipColors() else FilterChipDefaults.filterChipColors(
            containerColor = tone.container, labelColor = tone.onContainer,
            selectedContainerColor = tone.container, selectedLabelColor = tone.onContainer,
            iconColor = tone.onContainer, selectedLeadingIconColor = tone.onContainer,
        ),
        border = when {
            tone == null -> FilterChipDefaults.filterChipBorder(true, selected)
            selected -> BorderStroke(2.dp, tone.color)
            else -> null
        },
    )
}

/** 一个标签状态：底色按语义；没有命中项的调淡，长按看说明。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TagChoice(tag: Tag, count: Int, selected: Boolean, onClick: () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { RichTooltip(title = { Text(tag.name) }) { Prose(tag.desc) } },
        state = rememberTooltipState(isPersistent = true),
    ) {
        Choice(
            tag.name.substringAfter('·') + "  " + count, selected,
            Modifier.alpha(if (count == 0) 0.4f else 1f), tag.semantic.tone(), groupIcon(tag.group), onClick,
        )
    }
}
