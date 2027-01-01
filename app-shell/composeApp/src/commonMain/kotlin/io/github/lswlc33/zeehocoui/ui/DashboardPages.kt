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
            catch (_: Exception) { }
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
                        val headerPage = when (page) { 1 -> 0; 2 -> 1; 3 -> 2; else -> -1 }
                        val header: @Composable RowScope.() -> Unit = {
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

@Composable
private fun FloatingDock(pagerState: PagerState, twinGaugeSupported: Boolean, onTab: (Int) -> Unit) {
    val primary = COUITheme.colorScheme.primary
    val bg = COUITheme.colorScheme.backgroundWithCard
    var dockWidth by remember { mutableStateOf(0f) }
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