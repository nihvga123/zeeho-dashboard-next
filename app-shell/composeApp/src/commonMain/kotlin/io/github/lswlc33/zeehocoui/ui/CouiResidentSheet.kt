package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toIntSize
import io.github.suqi8.coui.kmp.basic.CardListPosition
import io.github.suqi8.coui.kmp.basic.LocalCardListPosition
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.effect.LocalPanelMaterialBlur
import io.github.suqi8.coui.kmp.effect.LocalPopupMaterialBlur
import io.github.suqi8.coui.kmp.layout.BottomSheetDefaults
import io.github.suqi8.coui.kmp.squircle.squircleSurface
import io.github.suqi8.coui.kmp.theme.COUIRoundCorner
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.LocalDismissState
import io.github.suqi8.coui.kmp.utils.COUIPopupUtils.Companion.PopupLayout
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * 常驻式底部面板：内容从页面进入后只组合一次，之后一直留在根层，弹出/收起只做位移与淡入淡出。
 *
 * 为什么不用库的 `OverlayBottomSheet`：库在 `!show` 时直接 return，内容被销毁；
 * 每次弹出都要重新组合 + 测量 + 首绘，实测首帧主线程 8~27ms、渲染线程 20~95ms，
 * 必然掉帧。这里把内容放在常驻容器里，弹出首帧没有组合与测量成本。
 *
 * 外观与交互保持与库一致：拖动条、标题与左右按钮、圆角、材质描边、毛玻璃背景、
 * 下拉关闭、点击外部关闭、返回键关闭、滚动到顶后继续下拉关闭。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
@Composable
fun CouiResidentBottomSheet(
    show: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    onDismissFinished: (() -> Unit)? = null,
    heightFraction: Float? = null,
    startAction: (@Composable () -> Unit)? = null,
    endAction: (@Composable () -> Unit)? = null,
    backgroundModifier: Modifier = Modifier,
    backgroundColor: Color = BottomSheetDefaults.backgroundColor(),
    materialStroke: Boolean = false,
    content: @Composable () -> Unit,
) {
    // 页面进入后延迟一点再开始常驻组合，避免把组合成本压到进页面或滑动的帧上；
    // 一旦组合就不再销毁，之后每次弹出都是零构建。
    var resident by remember { mutableStateOf(show) }
    // 用户点了就立刻开始组合，不能让他先等预热计时器走完。
    LaunchedEffect(show) {
        if (show) resident = true
    }
    LaunchedEffect(Unit) {
        if (!resident) {
            delay(150L + Random.nextLong(250L))
            resident = true
        }
    }
    if (!resident) return
    val alwaysVisible = remember { mutableStateOf(true) }
    // 必须用带 touchable 的 PopupLayout：收起时释放全窗口触摸拦截，
    // 否则常驻的弹层会把整页的点击与滑动全部吃掉。
    PopupLayout(
        visible = alwaysVisible,
        touchable = show,
        enableWindowDim = false,
        enableBackHandler = false,
        renderInRootScaffold = true,
    ) {
        ResidentSheetPanel(
            show = show,
            onDismiss = onDismiss,
            onDismissFinished = onDismissFinished,
            modifier = modifier,
            title = title,
            heightFraction = heightFraction,
            startAction = startAction,
            endAction = endAction,
            backgroundModifier = backgroundModifier,
            backgroundColor = backgroundColor,
            materialStroke = materialStroke,
            content = content,
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ResidentSheetPanel(
    show: Boolean,
    onDismiss: () -> Unit,
    onDismissFinished: (() -> Unit)?,
    modifier: Modifier,
    title: String?,
    heightFraction: Float?,
    startAction: (@Composable () -> Unit)?,
    endAction: (@Composable () -> Unit)?,
    backgroundModifier: Modifier,
    backgroundColor: Color,
    materialStroke: Boolean,
    content: @Composable () -> Unit,
) {
    val progress = remember { Animatable(0f) }
    val drag = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var heightPx by remember { mutableStateOf(0f) }
    // 遮罩是否参与组合；只在打开/完全收起时切换，动画进度本身不进组合阶段。
    var maskActive by remember { mutableStateOf(show) }
    val windowSize = LocalWindowInfo.current.containerSize
    val windowHeightPx = windowSize.height.toFloat()
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val currentOnDismissFinished by rememberUpdatedState(onDismissFinished)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val mask = COUITheme.colorScheme.mask

    fun settle(velocity: Float) {
        scope.launch {
            val travel = if (heightPx > 0f) heightPx else windowHeightPx
            if (drag.value > travel * 0.22f || velocity > 900f) {
                // 先把手势位移折算进进度，再从当前位置滑出，避免回弹一下再消失。
                progress.snapTo((1f - drag.value / travel).coerceIn(0f, 1f))
                drag.snapTo(0f)
                currentOnDismiss()
            } else {
                drag.animateTo(0f, spring(stiffness = 900f))
            }
        }
    }

    LaunchedEffect(show) {
        if (show) {
            maskActive = true
            drag.snapTo(0f)
            // 弹出/收起动画期间计入动效负载：背后页面毛玻璃降档、后台定时刷新暂缓，
            // 让这一帧只服务面板本身；动画结束立即恢复。
            CouiMotionLoad.acquire()
            try { progress.animateTo(1f, tween(300, easing = FastOutSlowInEasing)) }
            finally { CouiMotionLoad.release() }
        } else if (progress.value > 0f) {
            // 没有手势位移时不要空跑 160ms 的 drag 动画，否则返回后面板会先僵住约 160ms 才开始收起。
            if (drag.value > 0f) drag.animateTo(0f, tween(160, easing = FastOutSlowInEasing))
            CouiMotionLoad.acquire()
            try { progress.animateTo(0f, tween(240, easing = FastOutSlowInEasing)) }
            finally { CouiMotionLoad.release() }
            maskActive = false
            currentOnDismissFinished?.invoke()
        }
    }

    val navigationEventState = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
    NavigationBackHandler(
        state = navigationEventState,
        isBackEnabled = show,
        onBackCompleted = { currentOnDismiss() },
    )

    val nestedScroll = remember(windowHeightPx) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                // 内容已经到顶还继续下拉时，把手势转成面板位移。
                if (source == NestedScrollSource.UserInput && available.y > 0f) {
                    scope.launch {
                        drag.snapTo(drag.value + available.y)
                    }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (drag.value > 0f) settle(available.y)
                return Velocity.Zero
            }
        }
    }

    // 完全收起时不摆放、不绘制（组合与测量保留，下次弹出依旧零构建），避免常驻内容拖慢其它动画。
    // 注意：动画进度 progress 只在图层/绘制阶段读取，组合阶段不读，
    // 否则弹出/收起期间每帧都会重组面板内容，产生几十 MB 垃圾触发 GC，表现为返回卡顿约 180ms。
    Box(
        Modifier.fillMaxSize().layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) {
                if (show || maskActive) placeable.place(0, 0)
            }
        },
    ) {
        if (maskActive) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { currentOnDismiss() } }
                    .drawBehind {
                        val p = progress.value
                        if (p > 0f) drawRect(mask.copy(alpha = mask.alpha * p))
                    },
            )
        }
        Box(
            modifier = modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 540.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    val travel = if (heightPx > 0f) heightPx else windowHeightPx
                    translationY = travel * (1f - progress.value) + drag.value
                    alpha = if (progress.value > 0f) 1f else 0f
                }
                .nestedScroll(nestedScroll)
                .onSizeChanged { heightPx = it.height.toFloat() },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    // 面板内容一律画真实内容：动画全程可见、绝不贴旧图/空白。
                    .squircleSurface(
                        color = backgroundColor,
                        topStart = 28.dp,
                        topEnd = 28.dp,
                        bottomEnd = 0.dp,
                        bottomStart = 0.dp,
                        weight = COUIRoundCorner.Large.Weight,
                    )
                    .then(backgroundModifier)
                    .then(
                        if (heightFraction != null) {
                            Modifier.fillMaxHeight(heightFraction.coerceIn(0.1f, 1f))
                        } else {
                            Modifier
                                .wrapContentHeight()
                                .heightIn(
                                    max = with(LocalDensity.current) {
                                        (windowSize.height.toDp() - topInset - 24.dp).coerceAtLeast(160.dp)
                                    },
                                )
                        },
                    ),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .draggable(
                            state = rememberDraggableState { delta ->
                                scope.launch { drag.snapTo((drag.value + delta).coerceAtLeast(0f)) }
                            },
                            orientation = Orientation.Vertical,
                            onDragStopped = { velocity -> settle(velocity) },
                        ),
                ) {
                    Box(Modifier.fillMaxWidth().height(16.dp)) {
                        Box(
                            Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 8.dp)
                                .width(36.dp)
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(BottomSheetDefaults.dragHandleColor()),
                        )
                    }
                    if (title != null || startAction != null || endAction != null) {
                        ResidentTitleRow(title, startAction, endAction, currentOnDismiss)
                    }
                }
                val slot: @Composable () -> Unit = {
                    CompositionLocalProvider(
                        LocalDismissState provides currentOnDismiss,
                        LocalMaterialBackdrop provides null,
                        LocalPopupMaterialBlur provides null,
                        LocalPanelMaterialBlur provides null,
                        LocalCardListPosition provides CardListPosition.None,
                    ) { content() }
                }
                if (heightFraction != null) {
                    Box(Modifier.fillMaxWidth().weight(1f)) { slot() }
                } else {
                    slot()
                }
                Box(Modifier.fillMaxWidth().height(navBottom))
            }
        }
    }
}

/** 与 COUI 面板标题栏一致：最小 52dp，按钮垂直居中，标题单行居中并避让两侧按钮。 */
@Composable
private fun ResidentTitleRow(
    title: String?,
    startAction: (@Composable () -> Unit)?,
    endAction: (@Composable () -> Unit)?,
    onDismiss: () -> Unit,
) {
    val actions: @Composable (@Composable () -> Unit) -> Unit = { action ->
        CompositionLocalProvider(
            LocalDismissState provides onDismiss,
            LocalMaterialBackdrop provides null,
            LocalPopupMaterialBlur provides null,
            LocalPanelMaterialBlur provides null,
            LocalCardListPosition provides CardListPosition.None,
        ) { action() }
    }
    androidx.compose.ui.layout.Layout(
        content = {
            Box { startAction?.let { actions(it) } }
            Box { endAction?.let { actions(it) } }
            Box {
                if (title != null) {
                    Text(
                        text = title,
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = COUITheme.colorScheme.labelPrimary,
                        textAlign = TextAlign.Center,
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 1,
                        style = COUITheme.textStyles.headlineS,
                    )
                }
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(start = 8.dp, end = 11.dp),
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val startPlaceable = measurables[0].measure(loose)
        val endPlaceable = measurables[1].measure(loose)
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else startPlaceable.width + endPlaceable.width
        val side = maxOf(startPlaceable.width, endPlaceable.width)
        val titlePlaceable = measurables[2].measure(loose.copy(maxWidth = (width - 2 * side).coerceAtLeast(0)))
        val height = maxOf(constraints.minHeight, startPlaceable.height, endPlaceable.height, titlePlaceable.height)
        layout(width, height) {
            startPlaceable.placeRelative(0, (height - startPlaceable.height) / 2)
            endPlaceable.placeRelative(width - endPlaceable.width, (height - endPlaceable.height) / 2)
            titlePlaceable.placeRelative((width - titlePlaceable.width) / 2, (height - titlePlaceable.height) / 2)
        }
    }
}
