package io.github.onemorething3d.pulsa.ui

import android.graphics.BlurMaskFilter
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.PorterDuff
import android.graphics.Shader
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.CornerRadius
import kotlin.math.exp
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import io.github.onemorething3d.pulsa.R
import io.github.onemorething3d.pulsa.UiState
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/*
 * DeviceHero, rebuilt from the Vendict app (humidyPulsa/_comp/DeviceHero.js).
 * The product photo zooms into the head when the humidifier is on; the five LEDs under the cap glow
 * in the mood-light colour and mist rises from the two nozzles. All geometry is in image-relative
 * units (0..1 of the 840 px photo), projected through the same zoom as the photo.
 */

private object Head { const val LEFT = 0.358f; const val RIGHT = 0.638f; const val TOP = 0.098f; const val CENTER_Y = 0.2f }

private const val ZOOM = 2.2f
/** Tablet zoom: the whole product still fits, grown from its base. */
private const val WIDE_ZOOM = 1.35f
/** Product base in the photo (it spans 0.098..0.905). */
private const val PRODUCT_BOTTOM = 0.905f
/** How far the mist climbs above the cap at 100 % (photo units; at 10 % it is 3/4 of this). */
private const val MIST_RISE = 0.3f
/** The seam where the LED ring sits (photo y), and the top of the side acrylic plates. */
private const val SEAM_Y = 0.3005f
/** Where the side-plate glow has faded out (well above the button panel, near the top of the head). */
private const val GLOW_FADE_TOP = 0.135f
/** Acrylic plates left and right of the cut-out window (photo x); the window between them doesn't diffuse. */
private const val PLATE_L_IN = 0.402f
private const val PLATE_R_IN = 0.594f
/** The real LEDs lean blue (white comes out close to sky blue), so the drawing gets a cooler white balance:
 *  every colour is multiplied by these channel gains, then scaled back so its strongest channel keeps its
 *  level (same brightness). Only the drawing changes; the hue sent to the device stays as chosen. */
private val LED_WB = floatArrayOf(0.6f, 0.84f, 1f)
/** The device drives its LEDs with the RGB from hue/saturation as linear PWM, while the screen reads the
 *  same numbers as gamma-encoded sRGB. So the white mixed into a not-fully-saturated colour looks much
 *  stronger on the device: red at 85 % saturation shows pink (user 2026-12-06). Encoding the linear PWM
 *  values for the screen reproduces that; pure white (1,1,1) and fully saturated colours don't move. */
private const val LED_GAMMA = 1f / 2.2f
private fun ledLook(c: Color): Color {
    val r = c.red * LED_WB[0]; val g = c.green * LED_WB[1]; val b = c.blue * LED_WB[2]
    val peak = maxOf(r, g, b)
    if (peak <= 0f) return c
    val k = maxOf(c.red, c.green, c.blue) / peak
    fun enc(x: Float) = (x * k).coerceIn(0f, 1f).pow(LED_GAMMA)
    return Color(enc(r), enc(g), enc(b), c.alpha)
}
/** Whole mist motion runs this much faster than the original's timing (user 2026-12-06: "좀 빠르게"). */
private const val ANIM_SPEED = 1.3f
/** Alternate: each side sprays this long before the other takes over (original timing, 3 s). */
private const val ALT_HALF = 3000f
/** Alternate: the hand-over itself is snappy (user 2026-12-06: keep the 3 s period, switch sides fast). */
private const val ALT_FADE = 120f
private const val PER_NOZZLE = 36
private val NOZZLES = floatArrayOf(
    Head.LEFT + (Head.RIGHT - Head.LEFT) * 0.2857143f,
    Head.LEFT + (Head.RIGHT - Head.LEFT) * 0.7142857f,
)
private val RAINBOW = listOf(
    Color(0xFFFF0000), Color(0xFFFFFF00), Color(0xFF00FF00), Color(0xFF00FFFF),
    Color(0xFF0000FF), Color(0xFFFF00FF), Color(0xFFFF0000),
)
private val EaseInOutCubic = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)

private class Particle(val x: Float, val period: Float, val offset: Float, val angle: Float, val radius: Float)

private val PARTICLES: List<List<Particle>> = (0..1).map { side ->
    (0 until PER_NOZZLE).map { i ->
        val u = ((i * 0.618034f + side * 0.5f) % 1f) * 2f - 1f
        val v = ((i * 53 + side * 17) % 89) / 88f
        val period = 880f + v * 120f
        Particle(
            x = NOZZLES[side],
            period = period,
            offset = i / PER_NOZZLE.toFloat() * period + side * 350f,
            angle = u * abs(u) * 0.045f,
            radius = 0.012f + v * 0.005f,
        )
    }
}

/** Mood-light colour from hue (0..360) and saturation (0..100), value fixed at 1 like the original. */
fun hueSat(hue: Number?, sat: Number?): Color {
    val h = ((hue?.toFloat() ?: 0f) % 360f + 360f) % 360f
    val s = ((sat?.toFloat() ?: 0f) / 100f).coerceIn(0f, 1f)
    return Color.hsv(h, s, 1f)
}

fun UiState.solidColor() = hueSat(params["Solid Hue"] as? Number, params["Solid Saturation"] as? Number)

fun UiState.pulseColors(): List<Color> =
    (1..3).filter { params["Pulse Color $it Use"] != false }
        .map { hueSat(params["Pulse Color $it"] as? Number, params["Pulse Color $it Saturation"] as? Number) }

// Original: 10^(level/100 - 1) with a 0.15 floor, which leaves the lowest level barely visible.
// Keep the same curve shape but lift the bottom: 0.45 at 10 %, ~0.58 at 50 %, 1 at 100 %.
private fun mistStrength(level: Float): Float {
    val c = (10f.pow(level.coerceIn(10f, 100f) / 100f - 1f) - 0.1259f) / (1f - 0.1259f)
    return 0.45f + 0.55f * c
}

/** Everything that decides how the mood light looks; a change cross-fades from the old look. */
private data class LightLook(val mode: String?, val solid: Color, val pulse: List<Color>, val strength: Float) {
    /** Colour and opacity at time [t] (ms); opacity 0 when the light is off. */
    fun at(t: Float): Pair<Color, Float> = when (mode) {
        null, "Off" -> solid to 0f
        "Solid" -> solid to strength
        "Pulse" -> {
            val phase = (t % (4000f * pulse.size)) / 4000f
            val f = phase - floor(phase)
            pulse[min(pulse.size - 1, floor(phase).toInt())] to
                strength * if (f < 0.5f) (f * 2).pow(2) else ((1 - f) * 2).pow(2)
        }
        else -> {
            val h = (t % 5400f) / 5400f * 6f
            val i = floor(h).toInt().coerceIn(0, 5)
            lerp(RAINBOW[i], RAINBOW[i + 1], h - i) to strength
        }
    }
}

/** Per-frame state of the mist, smoothed so level / channel / preset changes glide instead of jumping. */
private class MistSim {
    var lastT = -1f
    val level = FloatArray(2)
    val on = FloatArray(2)
    /** Each particle's own clock (0..1 per cycle), advanced by dt so a speed change never jumps. */
    val phase = Array(2) { side -> FloatArray(PER_NOZZLE) { i -> PARTICLES[side][i].let { it.offset / it.period } } }
    /** Fades a particle in or out when the level adds or drops it. */
    val weight = Array(2) { FloatArray(PER_NOZZLE) }
}

/**
 * Phone ([closeUp]): the photo zooms 2.2x into the head when on, the bottom fades out, and [bleed] extends
 * the effects layer upward (behind the battery row) so the mist isn't cut at the photo's top edge.
 * Tablet: the whole product always shows. Off, it sits centred in [height] + [bleed]; on, it grows 1.35x
 * from its base, which slides to the bottom edge, and the mist rises into the room [bleed] leaves above.
 */
@Composable
fun DeviceHero(
    s: UiState, active: Boolean, height: Dp = 260.dp, bleed: Dp = 0.dp,
    closeUp: Boolean = true,
    /** How far the mist may draw above this box (over whatever sits above it) so it is never cut. */
    overflow: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val on = active && s.bool("Power")
    val zoom by animateFloatAsState(if (on) 1f else 0f, tween(700, easing = EaseInOutCubic), label = "zoom")
    var delayedOn by remember { mutableStateOf(on) }
    LaunchedEffect(on) { delay(750); delayedOn = on }
    val density = LocalDensity.current
    val geo = with(density) {
        val h = height.toPx(); val b = bleed.toPx()
        if (closeUp) Geo(ZOOM, 0.5f, top = b) { z -> z * ((0.1f * h) + (0.5f - Head.CENTER_Y) * h * ZOOM - 16.dp.toPx()) }
        // Base (photo y 0.905) always 3 % of h above the bottom edge; switching on grows the product upward.
        else Geo(WIDE_ZOOM, PRODUCT_BOTTOM, top = b) { _ -> (1f - PRODUCT_BOTTOM - 0.03f) * h }
    }

    Box(modifier.fillMaxWidth().height(height + bleed)) {
        Box(
            Modifier.padding(top = if (closeUp) bleed else 0.dp).fillMaxWidth()
                .height(if (closeUp) height else height + bleed).clipToBounds()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    // Phone: zoomed, the photo runs past the bottom edge; fade it out instead of a hard cut.
                    if (closeUp && zoom > 0f) drawRect(
                        Brush.verticalGradient(0.8f to Color.Black, 1f to Color.Black.copy(alpha = 1f - zoom)),
                        blendMode = BlendMode.DstIn,
                    )
                },
            contentAlignment = Alignment.TopCenter,
        ) {
            Image(
                painterResource(R.drawable.pulsa_device), contentDescription = "휴미디 펄사",
                contentScale = ContentScale.Fit,
                modifier = Modifier.requiredSize(height).graphicsLayer {
                    transformOrigin = TransformOrigin(0.5f, geo.pivot)
                    translationY = (if (closeUp) 0f else geo.top) + geo.ty(zoom)
                    val sc = 1f + (geo.zoom - 1f) * zoom
                    scaleX = sc; scaleY = sc
                },
            )
        }
        if (on && delayedOn) HeroEffects(s, height, bleed, overflow, geo) { zoom }
    }
}

/**
 * One reused Paint and the blur filters by radius, so drawing a frame (60 a second while the humidifier
 * is on) doesn't make a dozen new Paint and BlurMaskFilter objects each time. The pieces are drawn one
 * after another, so one Paint, reset before each, is enough.
 */
private class HeroPaints {
    private val paint = android.graphics.Paint()
    private val blurs = HashMap<Int, BlurMaskFilter>()
    fun fresh(): android.graphics.Paint = paint.apply { reset(); isAntiAlias = true }
    /** Radius kept to 1/4 px: the zoom animation passes many sizes, after that it settles on one. */
    fun blur(radius: Float): BlurMaskFilter {
        val key = (radius * 4).toInt().coerceAtLeast(1)
        if (blurs.size > 64) blurs.clear()
        return blurs.getOrPut(key) { BlurMaskFilter(key / 4f, BlurMaskFilter.Blur.NORMAL) }
    }
}

/** Where the photo is: zoom target, scale pivot (photo y), top of the photo box, and the y shift at a zoom fraction. */
private class Geo(val zoom: Float, val pivot: Float, val top: Float, val ty: (Float) -> Float)

@Composable
private fun HeroEffects(s: UiState, height: Dp, bleed: Dp, overflow: Dp, geo: Geo, zoom: () -> Float) {
    // Shared clock (ms since the effects appeared), like the original's frame clock.
    var clock by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val start = withFrameMillis { it }
        while (true) withFrameMillis { clock = it - start }
    }
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, tween(1300, easing = FastOutSlowInEasing)) }

    // Mood light: brightness 1..100 maps to 0.12..0.72 (user 2026-12-06: much fainter at the lowest setting,
    // moderately soft at the highest). The glow then follows a^0.75, the line the cube (see the drawing).
    val look = LightLook(
        s.str("Light Mode"), s.solidColor(), s.pulseColors().ifEmpty { listOf(s.solidColor()) },
        0.12f + 0.6f * ((s.int("Brightness", 100) - 1) / 99f).coerceIn(0f, 1f),
    )
    var lookFrom by remember { mutableStateOf(look) }
    var lookTo by remember { mutableStateOf(look) }
    val lookMix = remember { Animatable(1f) }
    LaunchedEffect(look) {
        if (look == lookTo) return@LaunchedEffect
        lookFrom = lookTo; lookTo = look
        lookMix.snapTo(0f)
        lookMix.animateTo(1f, tween(450, easing = FastOutSlowInEasing))
    }

    val channel = s.str("Mist Channel") ?: "Both"
    // The device doesn't report which side is spraying or which pulse colour is showing, so the drawing
    // restarts its cycle when the mode is set (the device starts its own cycle then too) to stay roughly in step.
    var altAnchor by remember { mutableLongStateOf(0L) }
    LaunchedEffect(channel) { if (channel == "Alternate") altAnchor = clock }
    var lightAnchor by remember { mutableLongStateOf(0L) }
    LaunchedEffect(look.mode, look.pulse) { lightAnchor = clock }
    val levels = floatArrayOf(s.int("Mist Level Left", 100).toFloat(), s.int("Mist Level Right", 100).toFloat())
    val sim = remember { MistSim() }
    val paints = remember { HeroPaints() }

    // The canvas reaches [overflow] above the box (layout size unchanged) so the plume ends on its own,
    // fading with each particle's life; only the very top of that extra band is softened, as a safety net.
    Canvas(
        Modifier
            .layout { m, c ->
                val extra = overflow.roundToPx()
                val hPx = (height + bleed).roundToPx()
                val p = m.measure(Constraints.fixed(c.maxWidth, hPx + extra))
                layout(p.width, hPx) { p.place(0, -extra) }
            }
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val fadeEnd = (overflow.toPx() * 0.5f).coerceAtMost(this.size.height)
                if (fadeEnd > 0f) drawRect(
                    Brush.verticalGradient(0f to Color.Transparent, fadeEnd / this.size.height to Color.Black, 1f to Color.Black),
                    blendMode = BlendMode.DstIn,
                )
            },
    ) {
        val t = clock.toFloat()
        val dt = if (sim.lastT < 0f) -1f else (t - sim.lastT).coerceIn(0f, 100f)
        sim.lastT = t
        /** Exponential approach toward a target; snaps on the first frame. */
        fun ease(cur: Float, target: Float, tau: Float) = if (dt < 0f) target else cur + (target - cur) * (1f - exp(-dt / tau))

        val z0 = zoom()
        val size = height.toPx()
        val ox = (this.size.width - size) / 2f
        val oy = geo.top + overflow.toPx()
        val z = 1f + (geo.zoom - 1f) * z0
        val tyz = geo.ty(z0)
        fun px(x: Float) = ox + size / 2f + (x - 0.5f) * size * z
        fun py(y: Float) = oy + geo.pivot * size + (y - geo.pivot) * size * z + tyz

        // 1) Mood light. The LEDs sit on the seam under the translucent window (photo y 0.300): the seam is
        //    brightest, a glow climbs the side plates, and a little spills onto the collar below.
        run {
            val lt = t - lightAnchor
            val (c1, a1) = lookFrom.at(lt)
            val (c2, a2) = lookTo.at(lt)
            val m = lookMix.value
            val color = ledLook(when { a1 <= 0f -> c2; a2 <= 0f -> c1; else -> lerp(c1, c2, m) })
            val alpha = (a1 + (a2 - a1) * m) * z0
            if (alpha <= 0.003f) return@run
            val a = alpha.coerceIn(0f, 1f)
            // To the eye (photo 2026-12-06) the diffused glow dominates and stays strong when dimmed, while the
            // thin LED line drops off quickly: glow follows a^0.75, the line a³.
            val ga = a.pow(0.75f)
            val la = a * a * a
            val bloomK = (la / ga).coerceIn(0f, 1f)   // the halo hugging the line dims like the line
            // The whole ring lights up, so the seam line runs edge to edge: l..r is the head's real outline in the
            // photo (measured: Head.LEFT/RIGHT sit a hair inside it, the right side more), so no unlit strip remains.
            val l = px(Head.LEFT - 0.0005f); val r = px(Head.RIGHT + 0.0012f)
            val seam = py(SEAM_Y)
            val lineH = max(1.5f, 0.0045f * size * z)
            // Every piece of light is feathered (blurred edges), so nothing ends in a hard cut.
            val feather = max(2f, 0.007f * size * z)
            fun glow(x0: Float, y0: Float, x1: Float, y1: Float, vertical: Boolean, stops: List<Pair<Float, Float>>, blur: Float = feather) =
                drawIntoCanvas { canvas ->
                    val paint = paints.fresh().apply {
                        maskFilter = paints.blur(blur)
                        shader = LinearGradient(
                            if (vertical) 0f else x0, if (vertical) y0 else 0f, if (vertical) 0f else x1, if (vertical) y1 else 0f,
                            stops.map { color.copy(alpha = it.second).toArgb() }.toIntArray(),
                            stops.map { it.first }.toFloatArray(), Shader.TileMode.CLAMP,
                        )
                        this.alpha = (ga * 255).toInt()
                    }
                    canvas.nativeCanvas.drawRect(x0, y0, x1, y1, paint)
                }
            // Side acrylic plates diffuse the light upward: strongest at the seam, fading out near the top of the head.
            val top = py(GLOW_FADE_TOP)
            val plate = listOf(
                0f to 0f, 0.25f to 0.1f, 0.5f to 0.28f, 0.75f to 0.5f, 0.9f to 0.68f, 1f to 0.8f,
            )
            // The light stays inside the product's outline (its real edge); only the inner edges are feathered.
            // Plates run a little past the seam so the blur doesn't dim their brightest bottom.
            clipRect(left = l, right = r) {
            for ((x0, x1) in listOf(l - feather to px(PLATE_L_IN), px(PLATE_R_IN) to r + feather))
                glow(x0, top, x1, seam + feather, true, plate.map { (f, v) -> f * (seam - top) / (seam + feather - top) to v } + (1f to 0.8f))
            // The plates' light fades gradually into the window instead of stopping at its frame.
            val spill = 0.03f * size * z
            for ((edge, dir) in listOf(px(PLATE_L_IN) to 1f, px(PLATE_R_IN) to -1f)) {
                val x0 = minOf(edge, edge + dir * spill); val x1 = maxOf(edge, edge + dir * spill)
                drawIntoCanvas { canvas ->
                    val v = LinearGradient(0f, top, 0f, seam,
                        plate.map { color.copy(alpha = it.second * 0.7f).toArgb() }.toIntArray(),
                        plate.map { it.first }.toFloatArray(), Shader.TileMode.CLAMP)
                    val h = LinearGradient(edge, 0f, edge + dir * spill, 0f,
                        intArrayOf(android.graphics.Color.BLACK, 0x60000000, 0x00000000), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
                    val paint = paints.fresh().apply {
                        maskFilter = paints.blur(feather)
                        shader = ComposeShader(v, h, PorterDuff.Mode.DST_IN)
                        this.alpha = (ga * 255).toInt()
                    }
                    canvas.nativeCanvas.drawRect(x0, top, x1, seam + feather, paint)
                }
            }
            // The window between the plates doesn't diffuse: only a low, faint haze that blends into the plates.
            val haze = top + (seam - top) * 0.72f
            glow(px(PLATE_L_IN) - feather, haze, px(PLATE_R_IN) + feather, seam + feather * 0.5f, true, listOf(0f to 0f, 0.5f to 0.1f, 0.85f to 0.3f, 1f to 0.36f))
            // Below the seam the light spills a little onto the white collar and fades out.
            val under = lineH * 12f
            glow(l - feather, seam - lineH, r + feather, seam + under, true,
                listOf(0f to 0.7f, 0.12f to 0.55f, 0.35f to 0.3f, 0.65f to 0.13f, 1f to 0f), blur = feather * 0.8f)
            // Bloom around the line, both sides.
            glow(l - feather, seam - lineH * 2.4f, r + feather, seam + lineH * 1.2f, true,
                listOf(0f to 0f, 0.55f to 0.45f * bloomK, 0.75f to 0.5f * bloomK, 1f to 0f), blur = lineH * 2f)
            // The LED line itself, brightest, with softly tapered ends.
            val bright = lerp(color, Color.White, 0.3f)
            drawIntoCanvas { canvas ->
                val paint = paints.fresh().apply {
                    maskFilter = paints.blur(lineH * 0.35f)
                    shader = LinearGradient(
                        l, 0f, r, 0f,
                        intArrayOf(bright.copy(alpha = 0.4f).toArgb(), bright.toArgb(), bright.toArgb(), bright.copy(alpha = 0.4f).toArgb()),
                        floatArrayOf(0f, 0.04f, 0.96f, 1f), Shader.TileMode.CLAMP,
                    )
                    this.alpha = (la * 0.85f * 255).toInt()
                }
                canvas.nativeCanvas.drawRect(l, seam - lineH, r, seam, paint)
            }
            }
        }

        // 2) Which nozzle is spraying (Alternate swaps every ALT_HALF ms with a quick ALT_FADE ms hand-over).
        val a = ((t - altAnchor) % (2 * ALT_HALF)) / (2 * ALT_HALF)
        val fadeA = ALT_FADE / (2 * ALT_HALF)
        val leftAlt = if (a < 0.5f) (a / fadeA).coerceIn(0f, 1f) else (1f - (a - 0.5f) / fadeA).coerceIn(0f, 1f)
        val sideTarget = when (channel) {
            "Left" -> floatArrayOf(1f, 0f)
            "Right" -> floatArrayOf(0f, 1f)
            "Alternate" -> floatArrayOf(leftAlt, 1f - leftAlt)
            else -> floatArrayOf(1f, 1f)
        }
        for (side in 0..1) {
            sim.on[side] = ease(sim.on[side], sideTarget[side], if (channel == "Alternate") 40f else 250f)
            sim.level[side] = ease(sim.level[side], levels[side], 300f)
        }
        val shown = ((appear.value - 0.3076923f) / (1f - 0.3076923f)).coerceIn(0f, 1f)
        // The original is tuned for a white page; on the dark page the same mist reads as solid blobs.
        val mistGain = if (C.dark) 0.45f else 1f
        val sideOpacity = FloatArray(2) { z0 * shown * mistStrength(sim.level[it]) * sim.on[it] * mistGain }

        // 3) Haze: a pale cloud sitting on each nozzle, breathing slightly.
        for (side in 0..1) {
            val op = sideOpacity[side]
            if (op <= 0.001f) continue
            val cx = px(NOZZLES[side])
            val f = ((sim.level[side] - 10f) / 90f).coerceIn(0f, 1f)
            val r = MIST_RISE * 0.42f * size * z * (0.75f + 0.25f * f)
            val c = Offset(cx, py(Head.TOP - MIST_RISE * 0.2f))
            drawCircle(
                Brush.radialGradient(
                    0f to C.mist.copy(alpha = 0.9f), 0.45f to C.mist.copy(alpha = 0.35f), 1f to C.mist.copy(alpha = 0f),
                    center = c, radius = r,
                ),
                // Drawn around the gradient centre (the original used a circle 0.04 higher, which leaves a
                // hard rim where the gradient hasn't reached 0 yet; invisible on white, visible on dark).
                radius = r, center = c, alpha = (op * (0.62f + 0.1f * sin(t / 400f))).coerceIn(0f, 1f),
            )
        }

        // 4) Particles: up to 36 per nozzle, eased upward, growing and fading, blurred.
        drawIntoCanvas { canvas ->
            val paint = paints.fresh().apply { maskFilter = paints.blur(max(0.5f, size * 0.016f * 1.7f)) }
            val base = C.mist.toArgb() and 0x00FFFFFF
            for (side in 0..1) {
                val op = sideOpacity[side]
                // Beyond the original (which only changes opacity): the mist level also sets how many
                // particles rise, how high, how fast and how big. f = 0 at 10 %, 1 at 100 %.
                val f = ((sim.level[side] - 10f) / 90f).coerceIn(0f, 1f)
                val count = (18 + 18 * f).toInt()
                val rise = MIST_RISE * (0.75f + 0.25f * f)
                val speed = 1.3f - 0.3f * f
                val grow = 2.6f + 1.0f * f
                PARTICLES[side].forEachIndexed { i, p ->
                    sim.phase[side][i] = (sim.phase[side][i] + max(dt, 0f) * ANIM_SPEED / (p.period * speed)) % 1f
                    // evenly spread subset so a low level is sparse, not bursty
                    val inSet = (i + 1) * count / PER_NOZZLE != i * count / PER_NOZZLE
                    sim.weight[side][i] = ease(sim.weight[side][i], if (inSet) 1f else 0f, 350f)
                    if (op <= 0.001f) return@forEachIndexed
                    val prog = 1f - (1f - sim.phase[side][i]).pow(3)
                    // Holds its opacity longer than the original's straight fade, so the plume reads taller.
                    val fade = if (prog < 0.15f) prog / 0.15f else 1f - ((prog - 0.15f) / 0.85f).pow(1.5f)
                    val al = (fade * 0.45f * op * sim.weight[side][i]).coerceIn(0f, 1f)
                    if (al <= 0.003f) return@forEachIndexed
                    paint.color = base or ((al * 255).toInt() shl 24)
                    canvas.nativeCanvas.drawCircle(
                        px(p.x + p.angle * prog), py(Head.TOP - rise * prog),
                        p.radius * size * z * (1f + prog * grow), paint,
                    )
                }
            }
        }
    }
}
