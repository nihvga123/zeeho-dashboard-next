package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.blur.Backdrop
import io.github.suqi8.coui.kmp.blur.BlurColors
import io.github.suqi8.coui.kmp.blur.BlurDefaults
import io.github.suqi8.coui.kmp.blur.LayerBackdrop
import io.github.suqi8.coui.kmp.blur.MaterialBlendMode
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.blur.MaterialBlurStyle
import io.github.suqi8.coui.kmp.blur.ProgressiveBlur
import io.github.suqi8.coui.kmp.blur.TopAppBarGlowDefaults
import io.github.suqi8.coui.kmp.blur.ViewBlurStyle
import io.github.suqi8.coui.kmp.blur.blur
import io.github.suqi8.coui.kmp.blur.couiMaterialBlur
import io.github.suqi8.coui.kmp.blur.couiMaterialBlurRadius
import io.github.suqi8.coui.kmp.blur.couiViewBlur
import io.github.suqi8.coui.kmp.blur.isRuntimeShaderSupported
import io.github.suqi8.coui.kmp.blur.drawBackdrop
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.blur.noiseDither
import io.github.suqi8.coui.kmp.blur.progressiveTextureBlurEffect
import io.github.suqi8.coui.kmp.blur.runtimeShaderEffect
import kotlin.math.roundToInt
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.effect.LocalPopupMaterialBlur
import io.github.suqi8.coui.kmp.effect.MaterialBackdropProvider
import io.github.suqi8.coui.kmp.effect.MaterialBackdropSpec
import io.github.suqi8.coui.kmp.effect.MaterialBlurBlendMode
import io.github.suqi8.coui.kmp.effect.MaterialBlurProvider
import io.github.suqi8.coui.kmp.effect.MaterialBlurSpec
import io.github.suqi8.coui.kmp.theme.COUITheme

/** Whether the COUI 17 material blur is used at all (wire it to a user setting). */
val LocalCouiBlurEnabled = staticCompositionLocalOf { true }

/** The backdrop sampling the current page, provided by [CouiPageScaffold] for overlays. */
val LocalPageBackdrop = staticCompositionLocalOf<Backdrop?> { null }

internal val PureProgressiveBlurColors = BlurColors()
internal val BottomProgressiveBlur = ProgressiveBlur(angle = 270f, startFraction = 0f, endFraction = 1f, curve = 3f)

/**
 * 动效负载标记：手指滑动惯性、点图标切页过渡、面板弹出/收起期间进入负载。
 * 负载期间全宽毛玻璃再降一档采样精度（1/4 → 1/8）、后台定时刷新暂缓，动效停下即恢复；
 * 静止后的画面与原来一致，交互手感与既有功能都不受影响。
 * 用计数而不是布尔：滑动未停就点开面板时两边的负载会叠加，谁先结束都不会误清。
 */
internal object CouiMotionLoad {
    private val count = mutableIntStateOf(0)
    val busy: Boolean get() = count.intValue > 0

    fun acquire() { count.intValue += 1 }
    fun release() { count.intValue = (count.intValue - 1).coerceAtLeast(0) }
}

/**
 * 动效进行中把模糊采样再降一档（1/4 → 1/8）。必须在 drawBackdrop 的 effects 块里调用：
 * 库会在绘制期观察这里读到的状态，变化时只重建模糊效果，不触发任何重组。
 */
internal fun motionDownscaleFactor(base: Int): Int =
    if (CouiMotionLoad.busy) (base * 2).coerceAtMost(8) else base

/**
 * Same look as coui-blur's `progressiveTextureBlur`, but blurred from a coarser (1/4) sampled
 * texture. The full-width top/bottom glass bars still look identical, while their GPU cost
 * drops to a fraction, keeping 120/144 Hz scrolling smooth.
 */
internal fun Modifier.progressiveTextureBlur(
    backdrop: Backdrop,
    shape: Shape,
    blurRadius: Float,
    gradient: ProgressiveBlur,
    noiseCoefficient: Float,
    colors: BlurColors,
    downscaleFactor: Int = 4,
): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = { shape },
    effects = {
        progressiveTextureBlurEffect(
            blurRadius,
            blurRadius,
            gradient,
            noiseCoefficient,
            colors,
        )
        this.downscaleFactor = motionDownscaleFactor(downscaleFactor)
    },
)

/** Draws an underlay backdrop (wallpaper/artwork) beneath a transparent foreground layer backdrop. */
private class CompositeBackdrop(
    private val underlay: Backdrop,
    private val foreground: Backdrop,
) : Backdrop {
    override val isCoordinatesDependent: Boolean
        get() = underlay.isCoordinatesDependent || foreground.isCoordinatesDependent

    override val offsetResidualX: Float
        get() = foreground.offsetResidualX

    override val offsetResidualY: Float
        get() = foreground.offsetResidualY

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
        downscaleFactor: Int,
    ) {
        with(underlay) { drawBackdrop(density, coordinates, layerBlock, downscaleFactor) }
        with(foreground) { drawBackdrop(density, coordinates, layerBlock, downscaleFactor) }
    }
}

/**
 * Returns a single-pass backdrop recording content over [backgroundColor], or null when blur is off.
 *
 * 与 webnext 的 rememberPageBackdrop 一致，走库的「录一次复用」路径：默认路径每帧把整页内容
 * 画两遍（一遍上屏、一遍录进模糊采样层）；这里先录进内容层，上屏和模糊采样共用同一份，
 * 滑动/面板动画期间渲染线程只需画一遍页面。画面内容不变，只是不再重复劳动。
 */
@Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
@Composable
fun rememberPageBackdrop(
    backgroundColor: Color = COUITheme.colorScheme.backgroundWithCard,
): LayerBackdrop? {
    if (!LocalCouiBlurEnabled.current || !isRuntimeShaderSupported()) return null
    val background = backgroundColor
    val graphicsLayer = rememberGraphicsLayer()
    return remember(graphicsLayer, background) {
        LayerBackdrop(
            graphicsLayer = graphicsLayer,
            onDraw = onDraw@{
                drawRect(background)
                drawContent()
            },
            backgroundColor = { background },
            recordsContentOnce = { true },
        )
    }
}

/** Pair of the layer recorded on page content and the backdrop sampled by chrome/overlays. */
@Immutable
internal class PageBackdropPair(
    val capture: LayerBackdrop,
    val sample: Backdrop,
)

/**
 * Records page content once without re-recording the wallpaper underlay into the page layer.
 * When [underlay] is present, [PageBackdropPair.capture] stays transparent and [PageBackdropPair.sample]
 * composites [underlay] directly beneath [PageBackdropPair.capture] in the consumer's coordinates.
 */
@Composable
internal fun rememberPageBackdropPair(underlay: Backdrop?): PageBackdropPair? {
    val capture = rememberPageBackdrop(
        backgroundColor = if (underlay != null) Color.Transparent else COUITheme.colorScheme.backgroundWithCard,
    ) ?: return null
    val sample = remember(underlay, capture) {
        if (underlay != null) CompositeBackdrop(underlay, capture) else capture
    }
    return remember(capture, sample) { PageBackdropPair(capture, sample) }
}

/**
 * Records page content separately from floating navigation and provides the page backdrop to that sibling.
 */
@Composable
internal fun CouiNavigationMaterialHost(
    navigationBar: @Composable BoxScope.() -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val backdrops = rememberPageBackdropPair(LocalMediaWallpaperBackdrop.current)
    val sampleBackdrop = backdrops?.sample
    val material = rememberMaterialBackdropProvider(sampleBackdrop)
    val popup = rememberPopupMaterialBlur(sampleBackdrop)
    Box(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()
            .then(if (backdrops != null) Modifier.layerBackdrop(backdrops.capture) else Modifier)) {
            CompositionLocalProvider(LocalMaterialBackdrop provides null) { content() }
        }
        CompositionLocalProvider(
            LocalPageBackdrop provides sampleBackdrop,
            LocalMaterialBackdrop provides material,
            LocalPopupMaterialBlur provides popup,
        ) {
            if (sampleBackdrop != null && LocalCouiBlurEnabled.current && isRuntimeShaderSupported()) {
                val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(68.dp + navBottom)
                        .progressiveTextureBlur(
                            backdrop = sampleBackdrop,
                            shape = RectangleShape,
                            blurRadius = TopAppBarGlowDefaults.BlurRadiusPx / LocalDensity.current.density,
                            gradient = BottomProgressiveBlur,
                            noiseCoefficient = 0f,
                            colors = PureProgressiveBlurColors,
                        ),
                )
            }
            Box(Modifier.fillMaxSize(), content = navigationBar)
        }
    }
}

/**
 * Bridges a backdrop to coui-ui's `LocalMaterialBackdrop` (buttons, floating bars, FAB, toolbar).
 * The backdrop must record what is behind those elements, never the elements themselves.
 */
@Composable
fun rememberMaterialBackdropProvider(backdrop: Backdrop?): MaterialBackdropProvider? {
    val active = LocalCouiBlurEnabled.current && backdrop != null && isRuntimeShaderSupported()
    return remember(backdrop, active) {
        if (active && backdrop != null) {
            MaterialBackdropProvider { spec, shape ->
                Modifier.couiViewBlur(backdrop = backdrop, style = spec.toViewBlurStyle(), shape = shape)
            }
        } else {
            null
        }
    }
}

/** Bridges a backdrop to coui-ui's `LocalPopupMaterialBlur` (dropdowns, list popups, context menus). */
@Composable
fun rememberPopupMaterialBlur(backdrop: Backdrop?): MaterialBlurProvider? {
    val active = LocalCouiBlurEnabled.current && backdrop != null && isRuntimeShaderSupported()
    return remember(backdrop, active) {
        if (active && backdrop != null) {
            MaterialBlurProvider { spec, shape ->
                Modifier.couiMaterialBlur(backdrop = backdrop, style = spec.toMaterialBlurStyle(), shape = shape)
            }
        } else {
            null
        }
    }
}

/**
 * Same COUI 17 material blur as `couiMaterialBlur`, but blurred from a coarser (1/4) sampled
 * texture: the panel glass looks identical while the GPU cost of blurring a full-screen panel
 * drops to a fraction, keeping the open/close animation at 120 frames.
 */
fun Modifier.couiMaterialBlurDownscaled(
    backdrop: Backdrop,
    style: MaterialBlurStyle,
    shape: Shape = RectangleShape,
    blurRadiusScale: Float = 1f,
    noiseCoefficient: Float = MaterialBlurDefaults.NoiseCoefficient,
    downscaleFactor: Int = 4,
): Modifier = drawBackdrop(
    backdrop = backdrop,
    shape = { shape },
    effects = {
        this.downscaleFactor = motionDownscaleFactor(downscaleFactor)
        val scale = blurRadiusScale.coerceIn(0f, 1f)
        val radiusPx = (style.blurRadiusPx * scale).roundToInt().toFloat()
        val radius = couiMaterialBlurRadius(radiusPx).coerceIn(0f, BlurDefaults.MaxBlurRadius * density)
        if (radius > 0f) {
            noiseDither(noiseCoefficient)
            blur(radius, radius)
        }
        runtimeShaderEffect("COUIMaterialBlend", MaterialBlendShader, "child") {
            val mix = style.mixColor
            val blend = style.blendColor
            setFloatUniform("uMixColor", mix.red, mix.green, mix.blue, mix.alpha * scale)
            setFloatUniform("uBlendColor", blend.red, blend.green, blend.blue, blend.alpha * scale)
            val colorDodge = style.blendMode == MaterialBlendMode.ColorDodge ||
                style.blendMode == MaterialBlendMode.GlowColorDodge
            val luminosity = style.blendMode == MaterialBlendMode.GlowOverlay ||
                style.blendMode == MaterialBlendMode.GlowColorDodge
            setFloatUniform("uColorDodge", if (colorDodge) 1f else 0f)
            setFloatUniform("uLuminosity", if (luminosity) 1f else 0f)
        }
    },
)

private const val MaterialBlendShader = """
uniform shader child;
uniform float4 uMixColor;
uniform float4 uBlendColor;
uniform float uColorDodge;
uniform float uLuminosity;

float overlay(float s, float d) {
    return (d < 0.5) ? 2.0 * s * d : 1.0 - 2.0 * (1.0 - s) * (1.0 - d);
}

float3 overlay(float3 s, float3 d) {
    return float3(overlay(s.x, d.x), overlay(s.y, d.y), overlay(s.z, d.z));
}

float colorDodge(float s, float d) {
    return d / max(1.0 - s, 1e-4);
}

float3 colorDodge(float3 s, float3 d) {
    return float3(colorDodge(s.x, d.x), colorDodge(s.y, d.y), colorDodge(s.z, d.z));
}

float3 luminosity(float3 s, float3 d) {
    float dLum = dot(d, float3(0.3, 0.59, 0.11));
    float sLum = dot(s, float3(0.3, 0.59, 0.11));
    float3 c = d + (sLum - dLum);
    float minC = min(min(c.x, c.y), c.z);
    float maxC = max(max(c.x, c.y), c.z);
    if (minC < 0.0) {
        return sLum + ((c - sLum) * sLum) / (sLum - minC);
    } else if (maxC > 1.0) {
        return sLum + ((c - sLum) * (1.0 - sLum)) / (maxC - sLum);
    }
    return c;
}

half4 main(float2 coord) {
    half4 src = child.eval(coord);
    float a = float(src.a);
    if (a <= 0.0) {
        return src;
    }
    float3 inColor = float3(src.rgb) / a;
    float3 mixed = uLuminosity > 0.5 ? luminosity(uMixColor.rgb, inColor) : uMixColor.rgb;
    inColor = mix(inColor, mixed, uMixColor.a);
    float3 blendColor = uColorDodge > 0.5
        ? colorDodge(uBlendColor.rgb, inColor)
        : overlay(uBlendColor.rgb, inColor);
    inColor = mix(inColor, blendColor, uBlendColor.a);
    return half4(half3(clamp(inColor, 0.0, 1.0) * a), half(a));
}
"""

/**
 * The COUI 17 blurred panel of a dialog or bottom sheet: pass [backgroundModifier] and
 * [backgroundColor] to the component's `backgroundModifier` / `backgroundColor`.
 */
@Immutable
class PanelBlur(val backgroundModifier: Modifier, val backgroundColor: Color)

/**
 * Returns the panel blur for the page behind, or null (keep the opaque surface).
 *
 * @param style e.g. `MaterialBlurDefaults::dialog` or `MaterialBlurDefaults::bottomSheet`.
 */
@Composable
fun panelBlur(style: (isDark: Boolean) -> MaterialBlurStyle): PanelBlur? {
    val backdrop = LocalPageBackdrop.current
    if (!LocalCouiBlurEnabled.current || backdrop == null || !isRuntimeShaderSupported()) return null
    return PanelBlur(
        backgroundModifier = Modifier.couiMaterialBlurDownscaled(
            backdrop = backdrop,
            style = style(COUITheme.colorScheme.isDark),
        ),
        backgroundColor = Color.Transparent,
    )
}

private fun MaterialBackdropSpec.toViewBlurStyle(): ViewBlurStyle = ViewBlurStyle(
    blurRadiusPx = blurRadiusPx,
    layer1 = layer1,
    mode1 = mode1,
    layer2 = layer2,
    mode2 = mode2,
)

private fun MaterialBlurSpec.toMaterialBlurStyle(): MaterialBlurStyle = MaterialBlurStyle(
    blurRadiusPx = blurRadiusPx,
    mixColor = mixColor,
    blendColor = blendColor,
    blendMode = when (blendMode) {
        MaterialBlurBlendMode.Overlay -> MaterialBlendMode.Overlay
        MaterialBlurBlendMode.ColorDodge -> MaterialBlendMode.ColorDodge
        MaterialBlurBlendMode.GlowOverlay -> MaterialBlendMode.GlowOverlay
        MaterialBlurBlendMode.GlowColorDodge -> MaterialBlendMode.GlowColorDodge
    },
)
