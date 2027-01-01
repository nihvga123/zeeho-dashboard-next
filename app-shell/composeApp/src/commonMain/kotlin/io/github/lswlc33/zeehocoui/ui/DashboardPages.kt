package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import io.github.suqi8.coui.kmp.effect.COUIMaterialEffect.materialPanel
import io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled
import io.github.suqi8.coui.kmp.squircle.squircleSurface
import io.github.suqi8.coui.kmp.theme.COUIRoundCorner
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.navigation.CouiRoute as AppRoute
import io.github.lswlc33.zeehocoui.navigation.parseCouiRoute
import io.github.lswlc33.zeehocoui.platform.LocalCurrentMediaHostPort
import io.github.lswlc33.zeehocoui.profile.SharedProfileHost
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.theme.CouiThemePreferences
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsPage
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.blur.isRuntimeShaderSupported
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.icon.extended.Recording
import io.github.suqi8.coui.kmp.icon.extended.ScreenMirroring
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Tasks
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** The Android root pager and sibling floating navigation, shared by both hosts. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DashboardPage(
    repository: AppRepository,
    initialTask: UiTask,
    pendingControl: AppControlTicket?,
    surfaceError: String,
    onDismissPending: () -> Unit,
    onOpen: (AppRoute) -> Unit,
    onOpenHiddenParking: (AppFeatureIdentity) -> Unit,
    widgetsAvailable: Boolean,
    iosDiagnosticsEnabled: Boolean = false,
    androidFeaturesAvailable: Boolean = false,
    tasksAvailable: Boolean = androidFeaturesAvailable,
    preferences: CouiThemePreferences,
    onThemeChange: (CouiThemePreferences) -> Unit,
) {
    // Page-level collection: the full state stays inside the visible page, not the shell root.
    val state by repository.state.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(1) }
    val pagerState = rememberPagerState(initialPage = tab) { 5 }
    val scope = rememberCoroutineScope()
    val task = rememberUiTask(replies = state.responses)
    val currentOpen by rememberUpdatedState(onOpen)
    val settingsPort = remember(repository, scope) {
        repository.vehicleSettingsPort(scope) { currentOpen(parseCouiRoute(it)) }
    }
    val settingsState by settingsPort.state.collectAsState()
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    val platformSettings = io.github.lswlc33.zeehocoui.platform.LocalVehicleSettingsPlatformPort.current
    val prefetchReady = windowFocused && state.accountsLoaded && state.account != null && state.vehicle != null &&
        !state.busy && !state.vehicleListRefreshing && !initialTask.busy && !task.busy && pendingControl == null &&
        tab == 1 && !pagerState.isScrollInProgress && settingsState.model.isNotBlank()
    val currentPrefetchReady by rememberUpdatedState(prefetchReady)
    // Focus gates work, but is not part of the request identity. A focus bounce therefore
    // cannot create a second read for the same vehicle/settings frame.
    LaunchedEffect(settingsPort, platformSettings, settingsState.identity, settingsState.model, tab) {
        snapshotFlow { currentPrefetchReady }.distinctUntilChanged().collectLatest { ready ->
            if (!ready) return@collectLatest
            kotlinx.coroutines.delay(450)
            if (!currentPrefetchReady) return@collectLatest
            try {
                settingsPort.read(settingsState.identity)
                if (currentPrefetchReady && !settingsPort.cachedPlatformReadback(settingsState.identity).localPreferencesSupported) {
                    val identity = settingsState.identity
                    val model = settingsState.model
                    val native = platformSettings?.open(identity, model) { currentPrefetchReady && settingsPort.state.value.identity == identity }
                    try {
                        native?.refresh()
                        native?.state?.value?.let(settingsPort::cachePlatformReadback)
                    } finally { native?.close() }
                }
            }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { /* Page entry can retry; prefetch never changes the current screen. */ }
        }
    }

    fun open(path: String) = onOpen(parseCouiRoute(path))
    LaunchedEffect(pendingControl?.id) { if (pendingControl != null) tab = 1 }
    LaunchedEffect(tab) {
        if (pagerState.currentPage != tab) {
            pagerState.scrollToPage(tab)
        }
    }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .collect { settled -> if (settled != tab) tab = settled }
    }
    // 手指滑动/惯性期间计入动效负载：毛玻璃降一档采样、后台定时刷新暂缓；
    // 真正停下后再保持 150ms 才恢复，避免收尾瞬间反复切换。
    LaunchedEffect(pagerState) {
        var held = false
        try {
            snapshotFlow { pagerState.isScrollInProgress }.collect { scrolling ->
                if (scrolling) {
                    if (!held) { held = true; CouiMotionLoad.acquire() }
                } else if (held) {
                    kotlinx.coroutines.delay(150)
                    if (!pagerState.isScrollInProgress) { held = false; CouiMotionLoad.release() }
                }
            }
        } finally { if (held) CouiMotionLoad.release() }
    }
    val currentMediaPort = LocalCurrentMediaHostPort.current
    val currentMediaSnapshot by currentMediaPort.snapshot.collectAsState()
    LaunchedEffect(currentMediaPort) {
        while (true) {
            // 滑动/面板动画期间先不查询媒体会话，动效结束立即补一次；避免跨进程查询与状态回写撞在动效帧上。
            while (CouiMotionLoad.busy) kotlinx.coroutines.delay(80)
            currentMediaPort.refresh()
            kotlinx.coroutines.delay(900)
        }
    }
    CurrentMediaArtworkBackgroundHost(
        enabled = preferences.currentMediaArtworkBackgroundEnabled,
        artwork = currentMediaSnapshot?.artwork,
        playing = currentMediaSnapshot?.playing == true,
    ) {
        val twinGaugeSupported = remember(state.vehicle?.raw) {
            meterInductiveGeneration(null, state.vehicle?.raw) != 3
        }
        var firmwareChange by remember { mutableIntStateOf(0) }
        CouiNavigationMaterialHost(modifier = firmwareTransition(firmwareChange), navigationBar = {
            // 5 页 Tab：0=媒体 1=爱车 2=车辆设置 3=我的 4=投屏
            // 一条悬浮长条装 5 个图标，只留图标无文字，选中态用水滴滑块高亮。
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(bottom = 22.dp),
            ) {
                FloatingDock(pagerState, twinGaugeSupported, onTab = { tab = it })
            }
        }) {
            CompositionLocalProvider(LocalCouiBottomBarClearance provides 86.dp) {
                Box(Modifier.fillMaxSize()) {
                    HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 0, userScrollEnabled = false, key = { it }) { page ->
                        val bar = rememberSharedCommonTopBarState()
                        // 5 页映射：0=媒体(占位) 1=爱车 2=车辆设置 3=我的 4=投屏(占位)
                        // 右上角按页：爱车(1)->信封 设置(2)->衣服 我的(3)->齿轮；媒体(0)与投屏(4)无动作
                        val headerPage = when (page) { 1 -> 0; 2 -> 1; 3 -> 2; else -> -1 }
                        val header: @Composable RowScope.() -> Unit = {
                            // 右上角按页拆分：爱车页信封 / 设置页衣服 / 我的页齿轮；头像广告入口已移除。
                            SharedCommonTopBarActions(bar, activePage = headerPage)
                        }
                        val overlays: @Composable () -> Unit = {
                            SharedCommonTopBarSheets(repository, state, bar, preferences, onThemeChange, ::open,
                                nativeEntries = { openAfterDismiss -> SharedNativeSettingsEntries(widgetsAvailable, openAfterDismiss) })
                        }
                        when {
                            page == 1 -> HomePage(repository, state, initialTask, pendingControl, surfaceError, onDismissPending,
                                modifier = Modifier.fillMaxSize(), onOpen = onOpen, iosDiagnosticsEnabled = iosDiagnosticsEnabled,
                                onOpenHiddenParking = onOpenHiddenParking,
                                pageActive = tab == 1 && pagerState.currentPage == 1 && pagerState.settledPage == 1 && !pagerState.isScrollInProgress,
                                onFirmwareChanged = { firmwareChange++ }, actions = header, overlays = overlays)
                            page == 2 -> VehicleSettingsPage(settingsPort, modifier = Modifier.fillMaxSize(), actions = header,
                                wsFirmware = usesWsFirmware(state, repository),
                                pageActive = tab == 2 && pagerState.currentPage == 2 && pagerState.settledPage == 2 && !pagerState.isScrollInProgress,
                                onOpen = ::open, overlays = overlays)
                            page == 3 -> SharedProfileHost(state = state, onOpen = ::open, modifier = Modifier.fillMaxSize(),
                                refreshing = task.busy || state.busy,
                                onRefresh = { task.run { repository.refreshForUi() } }, actions = header, overlays = overlays,
                                onAppSettings = { bar.settings = true },
                                androidFeaturesAvailable = androidFeaturesAvailable,
                                tasksAvailable = tasksAvailable,
                                iosDiagnosticsEnabled = iosDiagnosticsEnabled,
                                onOpenDiagnostics = { onOpen(AppRoute.IosDiagnostics) })
                            page == 0 -> AndroidRidePage("ride_day/" + androidRideToday(state), state,
                                onBack = null, onOpen = ::open,
                                modifier = Modifier.fillMaxSize(), repository = repository)
                            else -> AndroidDeviceGaugePage(state, onBack = null, onOpen = ::open,
                                modifier = Modifier.fillMaxSize())
                        }
                    }
                    if (!LocalMediaRootWallpaper.current && (!LocalCouiBlurEnabled.current || !isRuntimeShaderSupported())) {
                        FloatingNavigationBarScrim(Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
        }
    }
}

/**
 * 悬浮 Dock：一条圆角长条装 5 个图标，只留图标无文字。
 * 选中项背后一个胶囊：切页时整块胶囊直接平移 300ms 到新图标位置，不做收点/展开。
 * 滑块位置按 5 等分槽位动态插值，不写死坐标。
 */
@Composable
private fun FloatingDock(pagerState: PagerState, twinGaugeSupported: Boolean, onTab: (Int) -> Unit) {
    val primary = COUITheme.colorScheme.primary
    val bg = COUITheme.colorScheme.backgroundWithCard
    var dockWidth by remember { mutableStateOf(0f) }

    // 色块位置：只在页面 settle 后跳到新位置，不跟手。
    val pillPosition = pagerState.settledPage.toFloat()

    Box(
        Modifier
            .fillMaxWidth()
            .height(72.dp)
            .onSizeChanged { dockWidth = it.width.toFloat() }
            .clip(RoundedCornerShape(28.dp))
            .background(bg)
            .border(1.dp, Color.Black.copy(alpha = 0.06f), RoundedCornerShape(28.dp)),
    ) {
        val icons = listOf(COUIIcons.Recording, CouiMaterialSymbols.VehicleScooter,
            CouiMaterialSymbols.Settings, COUIIcons.Contacts,
            if (twinGaugeSupported) COUIIcons.ScreenMirroring else COUIIcons.Tasks)

        // 5 个 weight(1f) 的图标真等分 Dock 宽度，槽位中心 = (index + 0.5) * slotW。
        val slotW = if (dockWidth > 0f) dockWidth / 5f else 0f
        val pillCenterX = (pillPosition + 0.5f) * slotW

        Box(
            Modifier
                .matchParentSize()
                .drawBehind {
                    if (slotW <= 0f) return@drawBehind
                    val pillW = slotW * 0.78f
                    val pillH = size.height * 0.55f
                    val left = pillCenterX - pillW / 2f
                    val top = (size.height - pillH) / 2f
                    drawRoundRect(
                        color = primary.copy(alpha = 0.16f),
                        topLeft = androidx.compose.ui.geometry.Offset(left, top),
                        size = androidx.compose.ui.geometry.Size(pillW, pillH),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(pillH / 2f),
                    )
                },
        )

        Row(
            Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icons.forEachIndexed { index, icon ->
                val selected = pagerState.currentPage == index
                val interactionSource = remember { MutableInteractionSource() }
                val haptic = LocalHapticFeedback.current
                Box(
                    modifier = Modifier.weight(1f).fillMaxHeight()
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.Tab,
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onTab(index)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, null, tint = if (selected) primary else COUITheme.colorScheme.labelSecondary,
                        modifier = Modifier.size(32.dp))
                }
            }
        }
    }
}


