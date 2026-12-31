@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import io.github.lswlc33.zeehocoui.navigation.CouiRoute as AppRoute
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.nav.core.NavBackStack
import io.github.suqi8.coui.kmp.nav.core.NavEntry
import io.github.suqi8.coui.kmp.nav.core.NavEntryBuilder
import io.github.suqi8.coui.kmp.nav.core.NAV_TRANSITION_METADATA_KEY
import io.github.suqi8.coui.kmp.nav.core.navBackStackOf
import io.github.suqi8.coui.kmp.nav.transition.NavTransitions
import io.github.suqi8.coui.kmp.nav.transition.navDirectionalTransition
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * COUI 2.1.0's Android navigation reified helpers contain JVM 21 bytecode. Keep the app's
 * JVM 17 contract by invoking the same pinned, non-inline registration primitive. This is
 * deliberately scoped alongside the existing 2.1.0 overlay adapter; review both on upgrade.
 */
internal fun NavEntryBuilder.appEntry(route: AppRoute, content: @Composable () -> Unit) {
    appRouteEntry(route) { content() }
}

/** Parameterized destinations render their actual restored trip or audio key. */
internal fun NavEntryBuilder.appRouteEntry(route: AppRoute, content: @Composable (AppRoute) -> Unit) {
    register(route::class) { key ->
        val actual = key as AppRoute
        NavEntry(key = key, contentKey = key, metadata = appRouteTransitionMetadata(actual)) {
            if (actual.isExternalModuleRoute()) ExternalModuleEntrance { content(actual) } else content(actual)
        }
    }
}

private const val EXTERNAL_MODULE_PREFIX = "external_devices/"
private const val EXTERNAL_MODULE_ENTRANCE_MILLIS = 160

private fun AppRoute.isExternalModuleRoute(): Boolean = path.startsWith(EXTERNAL_MODULE_PREFIX)

private val EXTERNAL_MODULE_TRANSITION = navDirectionalTransition(
    push = NavTransitions.None,
    pop = NavTransitions.COUIDefault,
    predictivePop = NavTransitions.COUIDefault,
)

/**
 * 车辆设置主页进入四个外设模块时，默认的 350ms 双页滑动会让主页与模块页同时整页绘制；
 * 真机逐帧看 RenderThread 每帧 15~20ms，模块页本身并不重。模块路由进入时先直接切换，
 * 只对新模块页做轻量进入动效；返回和系统侧滑返回则恢复 COUI 默认转场，保证手势跟手。
 * 其它路由继续使用 COUI 默认转场。
 */
private fun appRouteTransitionMetadata(route: AppRoute): Map<String, Any> =
    if (route.isExternalModuleRoute()) {
        mapOf(NAV_TRANSITION_METADATA_KEY to EXTERNAL_MODULE_TRANSITION)
    } else {
        emptyMap()
    }

/**
 * 单页进入动效：导航切换已立即完成，这里只对一个静止页面图层做 160ms 的轻微右移淡入，
 * 不再同时绘制旧主页。底下的主题色底固定不动，页面淡入时不会透出旧页或黑底。
 */
@Composable
private fun ExternalModuleEntrance(content: @Composable () -> Unit) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(durationMillis = EXTERNAL_MODULE_ENTRANCE_MILLIS, easing = FastOutSlowInEasing))
    }
    Box(Modifier.fillMaxSize().background(COUITheme.colorScheme.backgroundWithCard)) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val value = progress.value
                alpha = 0.82f + 0.18f * value
                translationX = 16.dp.toPx() * (1f - value)
            }
        ) { content() }
    }
}

@Composable
internal fun rememberAppBackStack(): NavBackStack {
    val saver = remember {
        val serializer = ListSerializer(AppRoute.serializer())
        Saver<NavBackStack, String>(
            save = { stack -> Json.encodeToString(serializer, stack.map { it as AppRoute }) },
            restore = { encoded ->
                val routes = Json.decodeFromString(serializer, encoded)
                navBackStackOf(*(routes.ifEmpty { listOf(AppRoute.Home) }).toTypedArray())
            },
        )
    }
    return rememberSaveable(saver = saver) { navBackStackOf(AppRoute.Home) }
}
