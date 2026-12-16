package local.powerexempt

import android.content.pm.ActivityInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.Display
import android.view.RoundedCorner
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tan

/** 一块屏上过渡的参数：rest 是不开合时的合页读数；离 rest 不到 dead 度是闲置区，微微开合不启动过渡；到 full 度时虚化和压暗最强。 */
private enum class FoldScreen(val rest: Float, val dead: Float, val full: Float) {
    /** 预留展平时的传感器误差，进度照 iPhone Duo，合上 90° 到最强。 */
    Inner(rest = 180f, dead = 10f, full = 90f),

    /** 外屏过渡在 30° 时最强，实际切屏角度取决于机型。 */
    Cover(rest = 0f, dead = 6f, full = 30f),
}

/** 这一栏相对眼睛最多按转过这么多度来变形（合上 90° 时到）：再往后画面已经压到最暗，变形再大只显得假。 */
private const val MAX_TILT = 45f

/** 虚化分成几档叠起来，近似“离合页越远越糊”的连续变化。 */
private const val LEVELS = 4

/** 虚化半径按到合页距离的这个次方增长，取值照 iPhone Duo 的复刻。 */
private const val FALLOFF = 1.35f

/** 外缘在进度到顶时压暗到这个程度：压暗只是配合虚化，不能把虚化的画面盖成黑的。 */
private const val DIM = 0.45f

/** 合页读数是整数度，手不动时也会在相邻两个值之间跳：变化不超过这么多度不跟。 */
private const val BACKLASH = 1f

/** 合页读数的最短间隔（微秒），和屏幕刷新的间隔差不多。 */
private const val SAMPLING_US = 8_000

/** 两次读数差得比这还多，不是手合出来的，是隔了一阵才回来：不补帧，直接跳过去。 */
private const val JUMP = 25f

/** 加速度计读到的力的大小偏离重力超过这么多（m/s²），就算手机在被甩动：这时的合页读数不可信。走路、平稳地开合都到不了这个数。 */
private const val SHAKE = 2.5f

/** 甩动停下以后，过这么久（纳秒）才重新相信合页读数。 */
private const val CALM_NS = 300_000_000L

/** 合页小于这个角度就放开方向锁：马上要切到外屏，锁着会被带过去。 */
private const val UNLOCK_BELOW = 30f

/**
 * 开合手机时的过渡，跟着合页角度实时变化。动的是屏不是页面：画面按角度投影，看上去仍留在原来的平面上；越靠外越虚、越暗。
 * 内屏只在两栏（enabled）时处理合页左边那一栏；外屏整屏处理，在切屏之前就到最强，接上内屏刚亮起时的样子。
 */
@Composable
internal fun FoldTransition(enabled: Boolean, content: @Composable () -> Unit) {
    val hinge = currentWindowAdaptiveInfoV2().windowPosture.hingeList.firstOrNull()
    // 刚换屏时合页信息可能还没到，先当它是竖的
    val vertical = hinge?.isVertical ?: true
    val view = LocalView.current
    val angle = hingeAngle()
    // 画面跟的角度：用弹簧在两次读数之间补帧
    val shown = remember(angle == null) { Animatable(angle ?: 0f) }
    val spring = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    LaunchedEffect(angle) {
        if (angle == null) return@LaunchedEffect
        if (abs(angle - shown.value) > JUMP) shown.snapTo(angle) else shown.animateTo(angle, spring)
    }
    LockRotation(enabled && vertical && angle != null && angle > UNLOCK_BELOW && 180f - angle > FoldScreen.Inner.dead)

    val whole = rememberGraphicsLayer()
    val blurred = listOf(rememberGraphicsLayer(), rememberGraphicsLayer(), rememberGraphicsLayer(), rememberGraphicsLayer())
    val page = rememberGraphicsLayer()
    Box(Modifier.drawWithContent {
        // 动的是哪块屏：两栏是内屏（合页左边那一栏）；单栏时看屏幕是不是外屏那种 D 形（整屏），合拢不动时不用查
        val hingeOnLeft = if (enabled || angle == null || shown.value <= FoldScreen.Cover.dead) null else view.display?.hingeOnLeft()
        val screen = when {
            angle == null || !vertical -> null
            enabled -> FoldScreen.Inner
            hingeOnLeft != null -> FoldScreen.Cover
            else -> null
        }
        // 离开静止位置多少度：出了闲置区，再走同样多的度数追上真实角度，之后一直按真实角度算，画面才像留在原地没动
        val moved = screen?.let { abs(shown.value - it.rest) } ?: 0f
        val fold = screen?.let { moved * ((moved - it.dead) / it.dead).coerceIn(0f, 1f) } ?: 0f
        if (screen == null || fold < 0.5f) {
            drawContent()
            return@drawWithContent
        }
        // 这一栏从屏幕左边到 reach，下面都按“合页在它右边”来画；外屏正着拿时合页在屏幕左边，就把画布左右翻过来
        val reach = when (screen) {
            FoldScreen.Cover -> size.width
            FoldScreen.Inner -> hinge?.bounds?.center?.x?.takeIf { it < size.width } ?: (size.width / 2)
        }
        val flip = hingeOnLeft == true
        fun DrawScope.side(block: DrawScope.() -> Unit) = if (flip) scale(-1f, 1f, Offset(reach / 2, 0f), block) else block()

        val mid = size.height / 2
        val strength = (fold / screen.full).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        // 眼睛在两半屏正中，两半各合过来一半：这一栏相对眼睛只转了合页走过角度的一半
        val tilt = (fold / 2).coerceAtMost(MAX_TILT) * PI.toFloat() / 180
        // 眼睛离合页约 30 厘米（1900dp）；留在原来平面上的画面每离合页一像素就按这个比例缩小
        val shrink = tan(tilt) / 1900.dp.toPx()

        // 第一步：在平面上把这一栏的虚化做好。图层要一个个按顺序录，不能在一个图层的录制里再录另一个
        whole.record { this@drawWithContent.drawContent() }
        val pane = IntSize(reach.roundToInt(), size.height.roundToInt())
        blurred.forEachIndexed { i, layer ->
            val radius = 24.dp.toPx() * strength * (i + 1) / LEVELS
            layer.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
            layer.record(pane) { side { drawLayer(whole) } }
        }
        page.clip = true
        page.record(pane) {
            side { drawLayer(whole) }
            blurred.forEachIndexed { i, layer ->
                // 这一档从上一档的位置开始淡入，到自己的位置完全盖住
                val start = reach * (i.toFloat() / LEVELS).pow(1 / FALLOFF)
                val full = reach * ((i + 1f) / LEVELS).pow(1 / FALLOFF)
                val fade = Brush.horizontalGradient(0f to Color.Black, 1f to Color.Transparent, startX = reach - full, endX = reach - start)
                drawIntoCanvas { canvas ->
                    canvas.saveLayer(Rect(Offset.Zero, size), Paint())
                    drawLayer(layer)
                    drawRect(fade, blendMode = BlendMode.DstIn)
                    canvas.restore()
                }
            }
            // 上下两条边往里淡成黑色：淡出的宽度和这条边被收进来的距离相当，都是离合页越远越宽，所以用绕合页两端的扇形渐变
            val span = atan(mid * shrink) / (2 * PI.toFloat())
            drawRect(Brush.sweepGradient(0.5f - span to Color.Transparent, 0.5f to Color.Black, center = Offset(reach, 0f)))
            drawRect(Brush.sweepGradient(0.5f to Color.Black, 0.5f + span to Color.Transparent, center = Offset(reach, size.height)))
        }

        // 第二步：别处照原样画；这一栏按“从眼睛看过去画面还在原来的平面上”投到转过来的屏上，画面收进去后露出的地方是纯黑
        drawLayer(whole)
        val area = Size(reach, size.height)
        drawRect(Color.Black, size = area)
        val lens = Matrix().apply {
            // 屏斜过来看着变窄，画面横向要拉开来抵消；至少拉到外缘不离开屏幕边，免得露出一条硬边
            this[0, 0] = max(1 / cos(tilt), 1 + shrink * reach)
            this[0, 3] = -shrink
        }
        side {
            withTransform({
                translate(reach, mid)
                transform(lens)
                translate(-reach, -mid)
            }) { drawLayer(page) }
            // 压暗从离合页两成处起往外缘渐强，和虚化同一条曲线（取中间一点近似）
            val dim = DIM * strength
            val half = Color.Black.copy(alpha = dim * 0.5f.pow(FALLOFF))
            drawRect(Brush.horizontalGradient(0.2f to Color.Transparent, 0.6f to half, 1f to Color.Black.copy(alpha = dim), startX = reach, endX = 0f), size = area)
        }
    }) {
        content()
    }
}

/** 外屏是 D 形，靠合页一侧的圆角小得多：返回合页是否在屏幕左边；左右圆角差不多大（内屏，或外屏横着拿）时为 null。 */
private fun Display.hingeOnLeft(): Boolean? {
    val left = getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: return null
    val right = getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)?.radius ?: return null
    return if (min(left, right) * 2 < max(left, right)) left < right else null
}

/** 开合过程中锁住屏幕方向，免得合到一半画面自己转过去；结束后放开。 */
@Composable
private fun LockRotation(locked: Boolean) {
    val activity = LocalActivity.current ?: return
    DisposableEffect(locked) {
        if (locked) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        onDispose { if (locked) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
}

/**
 * 合页角度（0 合上，180 展平），界面在前台时监听；还没读到或没有这个传感器时为 null。离开前台后留着最后的值，换屏那一下才接得上。
 *
 * 部分设备使用加速度计估算合页角度，甩动可能导致读数跳变。
 * 同时监听加速度计，当合加速度明显偏离重力时，
 * 这期间的合页读数先不跟，只记下最后一个；甩完静下来一小会儿，再把记下的那个补上。
 * 正常开合时手是稳的，不会被当成甩动。
 */
@Composable
private fun hingeAngle(): Float? {
    val context = LocalContext.current
    var angle by remember { mutableStateOf<Float?>(null) }
    LifecycleResumeEffect(Unit) {
        val manager = context.getSystemService(SensorManager::class.java)
        // 上一次读到在甩动的时刻；甩动期间压着没跟的最后一个合页读数
        var shakenAt = Long.MIN_VALUE / 2
        var held: Float? = null
        val follow = { raw: Float -> angle = angle?.coerceIn(raw - BACKLASH, raw + BACKLASH) ?: raw }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                // 两种传感器给的时间戳不一定是同一个起点，都按收到的时刻算
                val now = SystemClock.elapsedRealtimeNanos()
                if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
                    val (x, y, z) = event.values
                    if (abs(sqrt(x * x + y * y + z * z) - SensorManager.GRAVITY_EARTH) > SHAKE) {
                        shakenAt = now
                    } else if (now - shakenAt >= CALM_NS) {
                        held?.let(follow)
                        held = null
                    }
                } else if (angle != null && now - shakenAt < CALM_NS) {
                    held = event.values[0]
                } else {
                    held = null
                    follow(event.values[0])
                }
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
            }
        }
        manager.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE)?.let {
            manager.registerListener(listener, it, SAMPLING_US)
            // 没有合页传感器的机器上用不着加速度计，不去听
            manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { accel ->
                manager.registerListener(listener, accel, SensorManager.SENSOR_DELAY_GAME)
            }
        }
        onPauseOrDispose { manager.unregisterListener(listener) }
    }
    return angle
}
