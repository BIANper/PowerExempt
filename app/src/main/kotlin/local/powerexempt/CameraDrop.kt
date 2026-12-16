package local.powerexempt

import android.os.Build
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// 下拉刷新的指示从摄像头孔里流出来：只在认得的机型上、孔在屏幕顶部正中时用，其余情况是系统默认的样子。

/** Xiaomi 18 Fold 的设备代号（Build.DEVICE），各销售地区的型号不同、代号相同。 */
private const val DEVICE_18_FOLD = "lhasa"

/**
 * 摄像头孔在系统给的那个矩形里的位置。系统只给出包住孔的矩形，
 * 不给孔本身的圆：这里按这款机型定，圆心在矩形高度的 HOLE_CENTER_Y 处，直径是矩形宽度的 HOLE_DIAMETER 倍。
 * 和实物对不齐时改这两个数。
 */
private const val HOLE_CENTER_Y = 0.5f
private const val HOLE_DIAMETER = 1f

/** 摄像头孔在窗口里的圆心和半径（像素）。 */
internal class CameraHole(val center: Offset, val radius: Float)

/**
 * 这块屏幕上摄像头孔的位置；不是认得的机型、或孔不在屏幕顶部正中时为 null（18 Fold 内屏的孔在角上，不归列表这一栏）。
 * 折叠、旋转后重新取。
 */
@Composable
internal fun rememberCameraHole(): CameraHole? {
    val view = LocalView.current
    val config = LocalConfiguration.current
    val width = LocalWindowInfo.current.containerSize.width
    return remember(view, config, width) {
        if (Build.DEVICE != DEVICE_18_FOLD) return@remember null
        val rect = view.display?.cutout?.boundingRectTop ?: return@remember null
        if (rect.isEmpty || abs(rect.exactCenterX() - width / 2f) > rect.width() / 2f) return@remember null
        CameraHole(Offset(rect.exactCenterX(), rect.top + rect.height() * HOLE_CENTER_Y), rect.width() * HOLE_DIAMETER / 2f)
    }
}

/** 流出来的那一滴落定后的大小，和里面加载图案的大小。 */
private val DROP_SIZE = 44.dp
private val INDICATOR_SIZE = 30.dp
/** 那一滴落定时，上沿离状态栏下沿多远。 */
private val DROP_GAP = 10.dp

/**
 * 从摄像头孔里流出来的下拉刷新指示：往下拉，孔里鼓出一滴黑色，拉得越多这一滴越大、离孔越远，中间连着的一段越来越细，
 * 拉够了就断开，成一个圆片停在状态栏下面，里面是加载图案；刷新完缩回孔里。
 * 黑色和孔是同一个颜色，所以看上去是从孔里流出来的；断开以后孔的位置上什么都不画。放在整页的最上层、铺满这一栏：状态栏后面那条页面底色不能盖住它。
 * top 是状态栏的高度。位置和大小都只在绘制、摆放时读下拉的进度，拉动的每一帧不重组。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CameraDrop(state: PullToRefreshState, refreshing: Boolean, hole: CameraHole, top: Dp, modifier: Modifier = Modifier) {
    // 这一层在窗口里的位置：孔的坐标是按窗口给的
    var origin by remember { mutableStateOf(Offset.Zero) }
    // 拉过头时这一滴再往下多走一点，但不无限跟着
    val shape = { size: Float, topPx: Float, gap: Float, slack: Float ->
        val pulled = state.distanceFraction
        val eased = FastOutSlowInEasing.transform(pulled.coerceIn(0f, 1f))
        val center = hole.center - origin
        val restY = topPx + gap + size / 2f
        Drop(
            x = center.x, holeY = center.y,
            y = lerp(center.y, restY, eased) + (pulled - 1f).coerceIn(0f, 1f) * slack,
            // 刚出来时只有孔的一半大：位置估得差几像素也还在孔里面，看不出偏
            radius = lerp(hole.radius * 0.5f, size / 2f, eased),
            eased = eased,
        )
    }
    Box(
        modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() }.drawWithCache {
            val path = Path()
            val size = DROP_SIZE.toPx()
            val topPx = top.toPx()
            val gap = DROP_GAP.toPx()
            val slack = 16.dp.toPx()
            // 连在孔里的那一头只有孔的一半宽，而且只在还连着的时候画：系统不给孔本身的圆，位置是估的，
            // 画得和孔一样大，差几像素就会从孔边上露出来；窄的一头藏在孔里面，看上去仍是从孔里流出来的
            val root = hole.radius * 0.45f
            onDrawBehind {
                val d = shape(size, topPx, gap, slack)
                if (d.eased <= 0f) return@onDrawBehind
                drawCircle(Color.Black, d.radius, Offset(d.x, d.y))
                // 中间连着的一段：两侧向里收的弧线，腰随着拉动变细，拉到七成多时断开
                val waist = 2f * root * (1f - ((d.eased - 0.35f) / 0.4f).coerceIn(0f, 1f))
                if (waist > 0f && d.y - d.holeY > 1f) {
                    drawCircle(Color.Black, root, Offset(d.x, d.holeY))
                    val a = Math.toRadians(35.0)
                    val ax = root * cos(a).toFloat()
                    val ay = d.holeY + root * sin(a).toFloat()
                    val bx = d.radius * cos(a).toFloat()
                    val by = d.y - d.radius * sin(a).toFloat()
                    val mid = (ay + by) / 2f
                    path.rewind()
                    path.moveTo(d.x - ax, ay)
                    path.quadraticTo(d.x - waist / 2f, mid, d.x - bx, by)
                    path.lineTo(d.x + bx, by)
                    path.quadraticTo(d.x + waist / 2f, mid, d.x + ax, ay)
                    path.close()
                    drawPath(path, Color.Black)
                }
            }
        },
    ) {
        // 加载图案跟着那一滴走，滴长到一半以后才显出来；没在刷新时它的形状跟着拉动的进度变，刷新时自己转
        val place = Modifier.size(INDICATOR_SIZE)
            .offset {
                val d = shape(DROP_SIZE.toPx(), top.toPx(), DROP_GAP.toPx(), 16.dp.toPx())
                val half = INDICATOR_SIZE.toPx() / 2f
                IntOffset((d.x - half).roundToInt(), (d.y - half).roundToInt())
            }
            .graphicsLayer {
                val shown = ((FastOutSlowInEasing.transform(state.distanceFraction.coerceIn(0f, 1f)) - 0.5f) / 0.5f).coerceIn(0f, 1f)
                alpha = shown
                scaleX = 0.6f + 0.4f * shown
                scaleY = 0.6f + 0.4f * shown
            }
        if (refreshing) LoadingIndicator(place, color = Color.White)
        else LoadingIndicator(progress = { state.distanceFraction.coerceIn(0f, 1f) }, modifier = place, color = Color.White)
    }
}

/** 某一刻那一滴的样子：圆心的横坐标、孔的纵坐标、滴的圆心纵坐标和半径，以及拉动的进度（0–1，缓动过的）。 */
private class Drop(val x: Float, val holeY: Float, val y: Float, val radius: Float, val eased: Float)
