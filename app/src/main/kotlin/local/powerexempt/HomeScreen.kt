package local.powerexempt

import android.graphics.drawable.Drawable
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FabPosition
import androidx.compose.material3.FloatingToolbarColors
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.FloatingToolbarExitDirection
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.launch

import local.powerexempt.Fmt.num
import local.powerexempt.Model.Row
import local.powerexempt.Model.Status
import local.powerexempt.Model.Tag

internal enum class Sort(val label: String) { TOTAL("总耗电"), BACKGROUND("后台耗电"), SCREEN_OFF("熄屏耗电"), WAKEUPS("唤醒次数") }

/** 首页的筛选、排序、搜索词和滚动位置；放在页面之外，切到详情再回来时还在。 */
internal class HomeState {
    /** 只看三方应用、只看此刻在运行的；两个都选就要同时满足。 */
    var thirdParty by mutableStateOf(false)
    var running by mutableStateOf(false)
    var sort by mutableStateOf(Sort.TOTAL)
    /**
     * 非空时应用列表按这个耗电分项排（在排序面板里选的，或从“分项”维度点进来的）：列表的范围缩到分到了这一项的应用，
     * 搜索、筛选和筛选面板里的数字都在这个范围里；行上显示的也是这一项的 mAh。选别的排序依据时清掉。
     */
    var comp by mutableStateOf<String?>(null)
    /** 列表看的维度；搜索、排序、筛选都是对应用列表的，用到它们时切回应用。 */
    var dim by mutableStateOf(Dim.APPS)
    /** 筛选用的标签，空表示不限；怎么算命中见 matchesTags。 */
    var tags by mutableStateOf<Set<Tag>>(emptySet())
    val query = TextFieldState()
    /** 正在输入搜索词：底部工具栏换成输入框，列表只留结果。 */
    var searching by mutableStateOf(false)
    val list = LazyListState()

    /** 维度切换那一项在列表里排第几（前面是概览，可能还有一条读取时的提示）。 */
    var switchIndex = 0

    /** 滚到应用列表的开头：概览让到上面去，维度切换贴着顶；搜索时列表里只有结果，滚到头。 */
    suspend fun scrollToList() {
        list.scrollToItem(if (searching) 0 else switchIndex)
    }

    /** 生效中的筛选条件个数。 */
    val conditions: Int get() = tags.size + (if (thirdParty) 1 else 0) + (if (running) 1 else 0)
}

/** 标签以外的筛选条件：应用属性与搜索词（q 已去空白、转小写）。 */
private fun passesBase(r: Row, state: HomeState, q: String): Boolean {
    if (state.thirdParty && !r.thirdParty) return false
    if (state.running && r.running.isEmpty()) return false
    return q.isEmpty() || matches(r, q)
}

private fun matches(r: Row, q: String): Boolean {
    if (r.label.lowercase(Locale.ROOT).contains(q)) return true
    if (r.uid.toString().contains(q)) return true
    // “uid 1000”“uid1000”“u0a270” 都能搜到
    if (Fmt.uid(r.uid).replace(" ", "").contains(q.replace(" ", ""))) return true
    return r.pkgs.any { it.lowercase(Locale.ROOT).contains(q) }
}

/**
 * 按某个分项排时，列表的范围就是分到了这一项的应用：其余的值都是 0，列出来只会让人以为它们也有份。
 * 搜索和筛选都在这个范围里进行；comp 为 null 表示没在按分项排，不限。
 */
private fun hasComp(r: Row, comp: String?): Boolean = comp == null || (r.comps[comp] ?: 0.0) >= Analysis.COMP_MIN

private fun wakeups(r: Row): Int = if (r.ownsUidStats()) r.stats.wakeupAlarms else 0

/** 行右上角显示的 mAh：按某个分项排时是这一项的，按后台或熄屏排序时显示对应值，其余显示总耗电。 */
private fun mah(r: Row, sort: Sort, comp: String?): Double = when {
    comp != null -> r.comps[comp] ?: 0.0
    sort == Sort.BACKGROUND -> r.background()
    sort == Sort.SCREEN_OFF -> r.screenOff
    else -> r.total
}

/** 排序依据：按唤醒排序时是唤醒闹钟数，其余是行上显示的 mAh。 */
private fun sortValue(r: Row, sort: Sort, comp: String?): Double =
    if (comp == null && sort == Sort.WAKEUPS) wakeups(r).toDouble() else mah(r, sort, comp)

/** 列表按什么排的说法：“总耗电”“屏幕耗电”。 */
private fun sortLabel(state: HomeState): String = state.comp?.let { Fmt.comp(it) + "耗电" } ?: state.sort.label

/**
 * 首页：不设标题栏，从上到下是概览、生效中的筛选条件、应用列表；底部的浮动工具栏里是搜索、排序、筛选、说明和刷新。
 * 搜索不另开窗口：工具栏原地换成输入框，列表只留匹配的行。
 * 概览下面可以换维度：应用，或按硬件分项、省电机制、唤醒来源归拢的内容（Dimensions.kt）；工具栏只在应用维度下显示。
 * selectedKey 是两栏时右栏显示的行，单栏时为 null（不显示选中）；onOpenUid 是从其他维度点一个 UID，连同要停在详情的哪一页；onOpenPkg 同它，按包名找。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HomePane(
    session: Session,
    state: HomeState,
    snackbar: SnackbarHostState,
    selectedKey: String?,
    onOpenRow: (Row) -> Unit,
    onOpenUid: (uid: Int, tab: Int) -> Unit,
    onOpenPkg: (pkg: String, tab: Int) -> Unit,
    onOpenSystem: () -> Unit,
    onOpenTimeline: () -> Unit,
    onOpenHelp: () -> Unit,
) {
    val snap = session.snapshot
    val scope = rememberCoroutineScope()
    val q = state.query.text.toString().trim().lowercase(Locale.ROOT)
    val shown = remember(snap, state.thirdParty, state.running, state.sort, state.comp, state.tags, q) {
        val comp = state.comp
        snap?.rows.orEmpty()
            .filter { passesBase(it, state, q) && hasComp(it, comp) && matchesTags(it, state.tags) }
            .sortedByDescending { sortValue(it, state.sort, comp) }
    }
    // 各分项的汇总算一次，“分项”维度和排序面板共用
    val components = remember(snap) { snap?.let(Analysis::components).orEmpty() }
    // 排序面板里可选的分项：分给了应用的那些（有的分项系统只算整机的量）
    val comps = remember(components) { components.filter { it.apps > 0 }.map { it.key } }
    val warned = snap != null && snap.warnings.isNotEmpty()
    SideEffect { state.switchIndex = if (warned) 2 else 1 }
    // 回到应用列表并滚到列表开头：从别的维度点进来，或用了只对应用列表有效的工具
    val toApps: () -> Unit = {
        state.dim = Dim.APPS
        scope.launch { state.scrollToList() }
    }
    // 耗电条按列表里最大的总耗电定长度
    val maxTotal = remember(shown) { shown.maxOfOrNull { it.total } ?: 0.0 }
    var picking by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    val motion = MaterialTheme.motionScheme

    // 搜索时系统返回键先收起搜索；搜索词一变就回到结果的开头
    BackHandler(enabled = state.searching) { state.searching = false }
    LaunchedEffect(q) { if (state.searching) state.list.scrollToItem(0) }

    val toolbarScroll = FloatingToolbarDefaults.exitAlwaysScrollBehavior(FloatingToolbarExitDirection.Bottom)
    Scaffold(
        modifier = Modifier.nestedScroll(toolbarScroll),
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            // 点搜索后工具栏原地换成输入框，列表直接按输入筛选，不另开窗口。
            // 过渡动画加在两者自己身上、外面不包容器：工具栏滚动隐藏时下滑的距离按父容器算，包一层就收不干净
            // 工具栏上的搜索、排序、筛选都是对应用列表的：换到别的维度时整条收起，切回应用再出现；刷新还可以下拉
            if (state.searching) {
                SearchToolbar(state.query, Modifier.appearing()) { state.searching = false }
            } else if (state.dim == Dim.APPS) {
                val colors = toolbarColors()
                HorizontalFloatingToolbar(
                    expanded = true,
                    modifier = Modifier.appearing(),
                    floatingActionButton = {
                        Tip("刷新") {
                            FloatingToolbarDefaults.VibrantFloatingActionButton(
                                onClick = session::refresh,
                                containerColor = colors.fabContainerColor,
                                contentColor = colors.fabContentColor,
                            ) {
                                Glyph(R.drawable.ph_arrow_clockwise, description = "刷新")
                            }
                        }
                    },
                    colors = colors,
                    scrollBehavior = toolbarScroll,
                ) {
                    Tip("搜索") {
                        IconButton(onClick = {
                            state.searching = true
                            toApps()
                        }) {
                            // 有搜索词在生效时带一个小圆点
                            BadgedBox(badge = { if (q.isNotEmpty()) Badge(containerColor = MaterialTheme.colorScheme.primary) }) {
                                Glyph(R.drawable.ph_magnifying_glass, description = "搜索")
                            }
                        }
                    }
                    Tip("排序") {
                        IconButton(onClick = { sorting = true }, enabled = snap != null) {
                            Glyph(R.drawable.ph_sort, description = "排序")
                        }
                    }
                    Tip("筛选") {
                        IconButton(onClick = {
                            picking = true
                            state.dim = Dim.APPS
                        }, enabled = snap != null) {
                            // 生效的筛选条件有几个就在角上标几
                            BadgedBox(badge = {
                                if (state.conditions > 0) {
                                    Badge(containerColor = MaterialTheme.colorScheme.primary) { Text("${state.conditions}") }
                                }
                            }) {
                                Glyph(R.drawable.ph_funnel, description = "筛选")
                            }
                        }
                    }
                    Tip("说明") {
                        IconButton(onClick = onOpenHelp) { Glyph(R.drawable.ph_question, description = "说明") }
                    }
                }
            }
        },
        floatingActionButtonPosition = FabPosition.Center,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        val dir = LocalLayoutDirection.current
        val top = padding.calculateTopPadding()
        val pull = rememberPullToRefreshState()
        // 第一次读取时概览卡片里已有加载指示，下拉刷新的指示只在已有数据时出现
        val refreshing = session.loading && snap != null
        // 摄像头孔的位置；两栏时不用：孔不在列表这一栏的正上方
        val hole = rememberCameraHole().takeIf { selectedKey == null }
        Box {
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = session::refresh,
                state = pull,
                indicator = {
                    // 认得的机型上、单栏时，指示从摄像头孔里流出来（画在最上层，见下面的 CameraDrop），这里就不放默认的
                    if (hole == null) {
                        PullToRefreshDefaults.LoadingIndicator(
                            state = pull, isRefreshing = refreshing,
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = top),
                        )
                    }
                },
            ) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = state.list,
                    // 上边让出状态栏（内容从它下面滚过），下边让出浮动工具栏和键盘
                    contentPadding = PaddingValues(
                        start = padding.calculateStartPadding(dir) + 12.dp, top = top + 8.dp,
                        end = padding.calculateEndPadding(dir) + 12.dp, bottom = padding.calculateBottomPadding() + 104.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                ) {
                    val count = if (snap == null) null else "${shown.size} / ${snap.rows.size} 项，按" + sortLabel(state) + "排列"
                    // 搜索时不分维度，只列应用
                    val apps = state.searching || state.dim == Dim.APPS
                    // 搜索时只留结果；还没输入搜索词时什么都不列
                    val rows = if (!apps || (state.searching && q.isEmpty())) emptyList() else shown
                    if (state.searching) {
                        if (count != null && q.isNotEmpty()) item(key = "count", contentType = "count") { Count(count) }
                    } else {
                        item(key = "hero", contentType = "hero") {
                            Hero(snap, session.status, session.loading, onOpenSystem, onOpenTimeline)
                        }
                        if (snap != null && snap.warnings.isNotEmpty()) {
                            item(key = "warnings", contentType = "warnings") { Warnings(snap.warnings) }
                        }
                        if (snap != null) {
                            item(key = "dims", contentType = "dims") {
                                DimSwitch(state.dim, Modifier.padding(top = 10.dp)) { state.dim = it }
                            }
                        }
                        // 换维度时，旧的内容淡出、新的淡入，快慢和详情里换内容时一样（应用的行自己带着进出的动画）。
                        // 每个维度一个单独的键：键不同才算换了一项，才有进出的过渡
                        if (apps) {
                            item(key = "active", contentType = "active") {
                                Column(
                                    Modifier.animateItem(motion.defaultEffectsSpec(), fadeOutSpec = motion.fastEffectsSpec()).padding(top = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Active(state) { picking = true }
                                    if (count != null) Count(count)
                                }
                            }
                        } else if (snap != null) {
                            item(key = "dim-" + state.dim.name, contentType = "dim") {
                                DimContent(
                                    state.dim, snap, components,
                                    onPickComp = {
                                        state.comp = it
                                        toApps()
                                    },
                                    onSortWakeups = {
                                        state.sort = Sort.WAKEUPS
                                        state.comp = null
                                        toApps()
                                    },
                                    onOpenUid = onOpenUid,
                                    onOpenPkg = onOpenPkg,
                                    modifier = Modifier.animateItem(motion.defaultEffectsSpec(), fadeOutSpec = motion.fastEffectsSpec()),
                                )
                            }
                        }
                    }
                    if (apps && snap != null && shown.isEmpty()) item(key = "empty", contentType = "empty") { Empty() }
                    itemsIndexed(rows, key = { _, r -> r.key() }, contentType = { _, _ -> "row" }) { i, r ->
                        AppRow(
                            r, session.icons[r.key()], state.sort, state.comp, maxTotal,
                            shapes = ListItemDefaults.segmentedShapes(i, rows.size),
                            selected = selectedKey?.let { it == r.key() },
                            onClick = {
                                state.searching = false
                                onOpenRow(r)
                            },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
        // 没有标题栏；状态栏后面垫一条不透明的页面底色，和其他页面的顶栏一样：内容滚到这里就被它挡住
        Box(Modifier.fillMaxWidth().height(top).background(MaterialTheme.colorScheme.surfaceContainer))
        if (hole != null) CameraDrop(pull, refreshing, hole, top)
        }
    }

    if (picking && snap != null) {
        // 各标签的数字按其他条件统计：应用属性、搜索词，以及按某个分项排时“分到了这一项”
        val counts = remember(snap, state.thirdParty, state.running, state.comp, q) {
            HashMap<Tag, Int>().also { m ->
                for (r in snap.rows) if (passesBase(r, state, q) && hasComp(r, state.comp)) for (t in r.tags()) m.merge(t, 1, Int::plus)
            }
        }
        FilterSheet(state, counts, shown.size) { picking = false }
    }
    if (sorting) {
        SortSheet(state, comps, onPick = {
            sorting = false
            toApps()
        }) { sorting = false }
    }
}

/** 浮动工具栏的配色：浅色用组件自带的鲜艳一套；深色下那套底色太艳，换成同色系里收着的底，只让刷新钮亮。 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun toolbarColors(): FloatingToolbarColors =
    if (!isSystemInDarkTheme()) FloatingToolbarDefaults.vibrantFloatingToolbarColors()
    else MaterialTheme.colorScheme.run {
        FloatingToolbarDefaults.vibrantFloatingToolbarColors(secondaryContainer, onSecondaryContainer, primary, onPrimary)
    }

/** 搜索时的工具栏：收起、输入框、清除；一出现输入框就取得焦点、弹出键盘。按键盘上的搜索键收起，搜索词仍然生效。 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SearchToolbar(query: TextFieldState, modifier: Modifier = Modifier, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    HorizontalFloatingToolbar(
        expanded = true,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp),
        colors = toolbarColors(),
        leadingContent = { IconButton(onClick = onClose) { Glyph(R.drawable.ph_arrow_left, description = "收起搜索") } },
        trailingContent = {
            IconButton(onClick = { query.clearText() }, enabled = query.text.isNotEmpty()) {
                Glyph(R.drawable.ph_x, description = "清除")
            }
        },
    ) {
        TextField(
            state = query,
            modifier = Modifier.weight(1f).focusRequester(focus),
            placeholder = { Text("搜索名称、包名或 UID", maxLines = 1) },
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            onKeyboardAction = { onClose() },
            // 输入框自己不要底色和下划线，融进工具栏
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            ),
        )
    }
}

/** 出现时淡入并从略小放大到位（带一点回弹）；只作用在自己身上，不多包一层布局。 */
@Composable
private fun Modifier.appearing(): Modifier {
    val progress = remember { Animatable(0f) }
    val spec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    LaunchedEffect(Unit) { progress.animateTo(1f, spec) }
    return graphicsLayer {
        alpha = progress.value.coerceIn(0f, 1f)
        scaleX = 0.85f + 0.15f * progress.value
        scaleY = scaleX
    }
}

/** 只有图标的按钮长按时显示名称。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Tip(text: String, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(text) } },
        state = rememberTooltipState(),
        content = content,
    )
}

/** 读取时没读到的部分。 */
@Composable
private fun Warnings(warnings: List<String>) {
    Surface(
        Modifier.fillMaxWidth().padding(top = 10.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Prose(warnings.joinToString("；"), Modifier.padding(horizontal = 16.dp, vertical = 12.dp), MaterialTheme.typography.bodySmall)
    }
}

/** 一次最多列出几个生效的标签，其余折成“还有 N 个”。 */
private const val MAX_ACTIVE_TAGS = 3

/**
 * 生效中的搜索词、应用属性和标签，各是一个条目，点一下就去掉；都没有时不占位置。
 * 排序依据（包括按某个分项排）不在这里：它写在下面的计数那一行里，要换就开排序面板。
 * 标签多时只列前几个，“还有 N 个”经 onMore 打开筛选面板。搜索、排序、筛选的入口都在底部工具栏。
 */
@Composable
private fun Active(state: HomeState, onMore: () -> Unit) {
    if (state.query.text.isEmpty() && state.conditions == 0) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.query.text.isNotEmpty()) {
            Removable("“${state.query.text}”", { Glyph(R.drawable.ph_magnifying_glass, Modifier.size(InputChipDefaults.IconSize)) }) {
                state.query.clearText()
            }
        }
        if (state.thirdParty) Removable("三方", null) { state.thirdParty = false }
        if (state.running) Removable("运行中", null) { state.running = false }
        for (tag in state.tags.take(MAX_ACTIVE_TAGS)) Removable(tag.name, null, tag.semantic.tone()) { state.tags -= tag }
        if (state.tags.size > MAX_ACTIVE_TAGS) {
            AssistChip(onClick = onMore, label = { Text("还有 ${state.tags.size - MAX_ACTIVE_TAGS} 个") })
        }
        // 条件不止一个时，可以一下全部去掉
        if (state.conditions + (if (state.query.text.isEmpty()) 0 else 1) > 1) {
            TextButton(onClick = {
                state.query.clearText()
                state.thirdParty = false
                state.running = false
                state.tags = emptySet()
            }) { Text("全部清除") }
        }
    }
}

/** 一个生效中的条件，点一下去掉；tone 非空时用它的底色和字色。 */
@Composable
private fun Removable(text: String, leading: @Composable (() -> Unit)?, tone: Tone? = null, onRemove: () -> Unit) {
    InputChip(
        selected = true,
        onClick = onRemove,
        label = { Text(text) },
        leadingIcon = leading,
        trailingIcon = { Glyph(R.drawable.ph_x, Modifier.size(InputChipDefaults.IconSize), description = "去掉") },
        colors = if (tone == null) InputChipDefaults.inputChipColors() else InputChipDefaults.inputChipColors(
            selectedContainerColor = tone.container, selectedLabelColor = tone.onContainer,
            selectedTrailingIconColor = tone.onContainer,
        ),
    )
}

/** 筛出的项数。 */
@Composable
private fun Count(text: String) {
    Text(
        text, Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Empty() {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(72.dp).clip(MaterialShapes.Ghostish.toShape()).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(R.drawable.ph_magnifying_glass, Modifier.size(28.dp), MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Text("没有符合条件的项", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * 列表行。每一行都是同样的五层，有没有数据都占位，上下几行才对得齐、好比较：
 * 名称（此刻在运行的后面跟状态）与耗电；包名与 UID；三段耗电条；后台占比、唤醒、解冻三格指标；一行标签。
 * selected 为 null 表示单栏，行不带“选中”的状态。
 */
@Composable
private fun AppRow(
    r: Row,
    icon: Drawable?,
    sort: Sort,
    comp: String?,
    maxTotal: Double,
    shapes: ListItemShapes,
    selected: Boolean?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright)
    val est = if (r.estimated()) "≈" else ""
    val leading = @Composable { AppIcon(icon, 44.dp) }
    val headline = @Composable {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // 名称和状态占满左边，耗电数字始终靠右；名称太长时省略，让出状态的位置
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    r.label, Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                // 此刻在运行的，名称后面跟一个状态；没在运行的不放，不影响下面几层对齐
                val status = r.status()
                if (status != Status.NONE) StatusPill(status)
            }
            Text(
                est + num(mah(r, sort, comp)),
                color = if (comp == null && sort == Sort.BACKGROUND) LocalAppColors.current.caution.color else MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleLarge.numeral(), maxLines = 1,
            )
        }
    }
    val supporting = @Composable {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val pkg = when (r.pkgs.size) {
                    0 -> ""
                    1 -> r.pkgs[0]
                    else -> "${r.pkgs.size} 个包"
                }
                // “未归属到包”的行没有包名，这里写它由什么组成
                val uid = Fmt.uid(r.uid) + (if (r.shared()) " 共用" else "") + if (r.residual) " · ${r.procs.size} 个原生进程" else ""
                Text(
                    if (pkg.isEmpty()) uid else "$pkg   $uid", Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                )
                Text(
                    when {
                        comp != null -> Fmt.comp(comp) + " mAh，共 " + est + num(r.total)
                        sort == Sort.WAKEUPS -> "mAh，唤醒 ${wakeups(r)} 次"
                        sort == Sort.BACKGROUND -> "后台 mAh，共 " + est + num(r.total)
                        sort == Sort.SCREEN_OFF -> "熄屏 mAh，共 " + est + num(r.total)
                        else -> "mAh，后台 " + est + num(r.background())
                    },
                    style = MaterialTheme.typography.labelSmall, maxLines = 1,
                )
            }
            // 前台 / 后台 / 屏幕 三段，长度相对列表里最大的一项
            val share = if (maxTotal > 0) (r.total / maxTotal).toFloat() else 0f
            StackedBar(barValues(r), barColors(), { share })
            Metrics(r)
            TagLine(r.tags())
        }
    }
    if (selected == null) {
        SegmentedListItem(
            onClick = onClick, shapes = shapes, modifier = modifier, colors = colors, verticalAlignment = Alignment.Top,
            leadingContent = leading, supportingContent = supporting, content = headline,
        )
    } else {
        SegmentedListItem(
            selected = selected, onClick = onClick, shapes = shapes, modifier = modifier, colors = colors,
            verticalAlignment = Alignment.Top, leadingContent = leading, supportingContent = supporting, content = headline,
        )
    }
}

/**
 * 三格指标，每行都在同样的位置：后台占耗电的比例、唤醒闹钟次数、被解冻次数。
 * 是 0 或没有这项统计（共享 UID 拆出来的包没有自己的唤醒和冻结记录）时照样占位，只是调淡。
 */
@Composable
private fun Metrics(r: Row) {
    val own = r.ownsUidStats()
    val muted = MaterialTheme.colorScheme.outline
    val normal = MaterialTheme.colorScheme.onSurfaceVariant
    val background = r.background()
    Row(Modifier.fillMaxWidth()) {
        Metric(
            R.drawable.ph_lightning, if (r.total > 0) "后台 " + Fmt.pct(background, r.total) else "后台 —",
            Modifier.weight(1f), if (background > 0) LocalAppColors.current.caution.color else muted,
        )
        val alarms = r.stats.wakeupAlarms
        Metric(R.drawable.ph_alarm, if (own) "唤醒 " + Fmt.count(alarms) else "唤醒 —", Modifier.weight(1f), if (own && alarms > 0) normal else muted)
        val thaws = r.stats.thaws
        Metric(R.drawable.ph_snowflake, if (own) "解冻 " + Fmt.count(thaws) else "解冻 —", Modifier.weight(1f), if (own && thaws > 0) normal else muted)
    }
}

/** 一行标签：放得下几个放几个，放不下时末尾写一共有几个；一个都没有也占这一行。 */
@Composable
private fun TagLine(tags: List<Tag>) {
    if (tags.isEmpty()) {
        // 和标签一样高，行与行的高度才一致
        Text(
            "不带标签", Modifier.padding(vertical = 3.dp),
            color = MaterialTheme.colorScheme.outline, style = MaterialTheme.typography.labelSmall, maxLines = 1,
        )
        return
    }
    OneLine(4.dp) {
        for (t in tags) TagLabel(t)
        Label("共 ${tags.size} 个", MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * 子项从左到右排成一行，不换行；最后一个子项是“还有更多”的提示，只在前面有子项放不下时才显示，放不下的不显示。
 * 提示的内容不随放下了几个而变，所以量一次就能排，不必先量再重组。
 */
@Composable
private fun OneLine(spacing: Dp, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier.fillMaxWidth()) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val more = placeables.last()
        val items = placeables.dropLast(1)
        val gap = spacing.roundToPx()
        val width = constraints.maxWidth
        var shown = items.size
        if (items.sumOf { it.width } + gap * (items.size - 1) > width) {
            // 放不下全部：从头数，给提示留出位置
            shown = 0
            var x = 0
            for (p in items) {
                if (x + p.width + gap + more.width > width) break
                x += p.width + gap
                shown++
            }
        }
        val height = placeables.maxOf { it.height }
        layout(width, height) {
            var x = 0
            for (i in 0 until shown) {
                items[i].placeRelative(x, (height - items[i].height) / 2)
                x += items[i].width + gap
            }
            if (shown < items.size) more.placeRelative(x, (height - more.height) / 2)
        }
    }
}
