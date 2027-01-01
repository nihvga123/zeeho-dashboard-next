package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.theme.CouiThemeMode
import io.github.lswlc33.zeehocoui.theme.CouiThemePreferences
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Email
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.icon.extended.Theme
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.MarkWithDividerPreference
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Same three actions, order, and COUI vectors as Android CouiCommonTopBarActions. */
@Composable
internal fun SharedCommonTopBarActions(onOpen: (String) -> Unit) {
    SharedCommonTopBarActionButtons(
        onMessages = { onOpen("messages") },
        onTheme = { onOpen("appearance") },
        onSettings = { onOpen("app_settings") },
        unread = null,
    )
}

internal class SharedCommonTopBarState {
    var messages by mutableStateOf(false)
    var theme by mutableStateOf(false)
    var settings by mutableStateOf(false)
    var liveUnread by mutableStateOf<Int?>(null)
}

@Composable
internal fun rememberSharedCommonTopBarState(): SharedCommonTopBarState = remember { SharedCommonTopBarState() }

@Composable
private fun SharedCommonTopBarActionButtons(
    onMessages: () -> Unit,
    onTheme: () -> Unit,
    onSettings: () -> Unit,
    unread: Int?,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    // The bar passes its actions as one row, so the buttons have to space themselves; without a gap
    // the circular touch surfaces touch edge to edge.
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            IconButton(onClick = onMessages, material = true) {
                Icon(COUIIcons.Email, stringResource(if (unread == null) Res.string.secondary_cmi_messages_pending else Res.string.secondary_home_topbar_messages))
            }
            if (unread != null && unread > 0) Box(
                modifier = Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-4).dp)
                    .defaultMinSize(minWidth = 15.dp, minHeight = 15.dp)
                    .clip(CircleShape).background(COUITheme.colorScheme.primary).padding(horizontal = 3.dp),
                contentAlignment = Alignment.Center,
            ) {
                RollingMetric(if (unread > 99) "99+" else unread.toString(), style = COUITheme.textStyles.bodyXS,
                    color = COUITheme.colorScheme.onPrimary)
            }
        }
        IconButton(onClick = onTheme, material = true) { Icon(COUIIcons.Theme, stringResource(Res.string.secondary_home_topbar_theme)) }
        IconButton(onClick = onSettings, material = true) { Icon(COUIIcons.Settings, stringResource(Res.string.secondary_home_topbar_settings)) }
        trailing()
    }
}

/**
 * 按页拆分的右上角动作区：
 * 爱车页(0) 只显示信封、设置页(1) 只显示衣服、我的页(2) 只显示齿轮。
 * 图标本身是常驻宿主（避免每次切换重新组合 IconButton），只让其图层透明度与位移在两页间交叉淡入淡出。
 */
@Composable
internal fun SharedCommonTopBarActions(
    bar: SharedCommonTopBarState,
    activePage: Int,
    unread: Int? = null,
) {
    // 各页顶栏样式不同（Large / Small / SettingsHome），库里给 actions 槽的内边距天生不一样，
    // 导致同一个图标在三页的右边距分别是 0dp / 20dp / 12dp。这里按页补偿，统一到今日骑行页
    // 刷新图标的位置（图标框右边缘距屏幕右 12dp，上边缘 41dp）。
    val dx = when (activePage) {
        0 -> 16.dp // 爱车页 Small 顶栏：实测图标本体偏左 28dp，向右补偿
        1 -> 8.dp // 设置页 SettingsHome 顶栏：实测偏左 8dp，向右补偿
        else -> 0.dp // 我的页：本来就与基准一致
    }
    Row(
        Modifier.offset(x = dx),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val fadeMs = 180
        // 信封：只在爱车页出现
        androidx.compose.animation.Crossfade(targetState = activePage == 0, animationSpec = androidx.compose.animation.core.tween(fadeMs)) { show ->
            if (show) {
                Box {
                    IconButton(onClick = { bar.theme = false; bar.settings = false; bar.messages = true }) {
                        Icon(COUIIcons.Email, stringResource(Res.string.secondary_cmi_messages_pending))
                    }
                    if (unread != null && unread > 0) Box(
                        modifier = Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-4).dp)
                            .defaultMinSize(minWidth = 15.dp, minHeight = 15.dp)
                            .clip(CircleShape).background(COUITheme.colorScheme.primary).padding(horizontal = 3.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        RollingMetric(if (unread > 99) "99+" else unread.toString(), style = COUITheme.textStyles.bodyXS,
                            color = COUITheme.colorScheme.onPrimary)
                    }
                }
            }
        }
        // 衣服：只在设置页出现
        androidx.compose.animation.Crossfade(targetState = activePage == 1, animationSpec = androidx.compose.animation.core.tween(fadeMs)) { show ->
            if (show) {
                IconButton(onClick = { bar.messages = false; bar.settings = false; bar.theme = true }) {
                    Icon(COUIIcons.Theme, stringResource(Res.string.secondary_home_topbar_theme))
                }
            }
        }
        // 齿轮：只在我的页出现
        androidx.compose.animation.Crossfade(targetState = activePage == 2, animationSpec = androidx.compose.animation.core.tween(fadeMs)) { show ->
            if (show) {
                IconButton(onClick = { bar.messages = false; bar.theme = false; bar.settings = true }) {
                    Icon(COUIIcons.Settings, stringResource(Res.string.secondary_home_topbar_settings))
                }
            }
        }
    }
}

/** Put this in CouiPage.overlays, alongside the page backdrop, as on Android. */
@Composable
internal fun SharedCommonTopBarSheets(
    repository: AppRepository,
    state: AppState,
    bar: SharedCommonTopBarState,
    preferences: CouiThemePreferences,
    onThemeChange: (CouiThemePreferences) -> Unit,
    onOpen: (String) -> Unit,
    onUnsupported: ((String) -> Unit)? = null,
    onCopyToken: ((String) -> Unit)? = null,
    nativeEntries: @Composable (onOpen: (String) -> Unit) -> Unit = {},
) {
    var pendingThemeRoute by remember { mutableStateOf<String?>(null) }
    AndroidSystemMessagesSheet(state, show = bar.messages, onDismiss = { bar.messages = false })
    CouiBottomSheet(
        show = bar.theme,
        title = stringResource(Res.string.secondary_home_topbar_theme),
        onDismiss = { bar.theme = false },
        onDismissFinished = {
            val route = pendingThemeRoute
            pendingThemeRoute = null
            if (route != null) onOpen(route)
        },
    ) {
        PreferenceCategory(title = stringResource(Res.string.secondary_home_theme_mode))
        SegmentButton(
            items = listOf(
                stringResource(Res.string.secondary_home_theme_system),
                stringResource(Res.string.secondary_home_theme_light),
                stringResource(Res.string.secondary_home_theme_dark),
            ),
            selectedIndex = CouiThemeMode.entries.indexOf(preferences.mode),
            onSelectedIndexChange = { index -> CouiThemeMode.entries.getOrNull(index)?.let { onThemeChange(preferences.copy(mode = it)) } },
            modifier = Modifier.fillMaxWidth().padding(12.dp),
        )
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            CardListGroup { item {
                SwitchPreference(
                    title = stringResource(Res.string.secondary_home_theme_monet),
                    summary = stringResource(Res.string.secondary_home_theme_monet_hint),
                    checked = preferences.monetEnabled,
                    onCheckedChange = { onThemeChange(preferences.copy(monetEnabled = it)) },
                )
            } }
        }
        PreferenceCategory(title = stringResource(Res.string.secondary_home_theme_personal))
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            CardListGroup { item {
                ArrowPreference(
                    title = stringResource(Res.string.secondary_home_theme_vehicle_art),
                    summary = stringResource(Res.string.secondary_home_theme_vehicle_art_hint),
                    onClick = { pendingThemeRoute = "vehicle_model"; bar.theme = false },
                )
            } }
        }
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 8.dp)) {
            CardListGroup { item {
                ArrowPreference(
                    title = stringResource(Res.string.secondary_app_custom_wallpaper_title),
                    summary = stringResource(Res.string.secondary_app_custom_wallpaper_summary),
                    onClick = { pendingThemeRoute = "home_wallpaper"; bar.theme = false },
                )
            } }
        }
        PreferenceCategory(title = stringResource(Res.string.secondary_home_theme_color))
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            CardListGroup { item {
                CouiOverlayLifetime { AndroidSecondaryAccentDropdown(preferences.accent) { onThemeChange(preferences.copy(accent = it)) } }
            } }
        }
    }
    SharedCommonTopBarAppSettingsSheet(
        show = bar.settings,
        repository = repository,
        state = state,
        onDismiss = { bar.settings = false },
        onOpen = onOpen,
        onUnsupported = onUnsupported,
        onCopyToken = onCopyToken,
        nativeEntries = nativeEntries,
    )
}

@Composable
internal fun SharedCommonTopBarAppSettingsSheet(
    show: Boolean,
    repository: AppRepository,
    state: AppState,
    onDismiss: () -> Unit,
    onOpen: (String) -> Unit,
    onUnsupported: ((String) -> Unit)? = null,
    onCopyToken: ((String) -> Unit)? = null,
    nativeEntries: @Composable (onOpen: (String) -> Unit) -> Unit = {},
    onDismissFinished: (() -> Unit)? = null,
) {
    val task = rememberUiTask(replies = state.responses)
    val scope = rememberCoroutineScope()
    val feedback = LocalCouiAppFeedback.current
    val clipboard = LocalClipboardManager.current
    val unavailable = stringResource(Res.string.secondary_unavailable)
    var detailAccountId by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<String?>(null) }
    var pendingRoute by remember { mutableStateOf<String?>(null) }
    val shown = state.accounts.firstOrNull { it.id == detailAccountId }
    fun unsupported(action: String) {
        if (onUnsupported != null) onUnsupported(action)
        else if (feedback != null) scope.launch { feedback.showSnackbar(unavailable) }
    }
    LaunchedEffect(state.accountEpoch) { detailAccountId = null; pendingDelete = null }
    LaunchedEffect(show) {
        if (!show) { detailAccountId = null; pendingDelete = null }
    }
    CouiBottomSheet(
        show = show,
        title = stringResource(Res.string.secondary_home_topbar_settings),
        onDismiss = onDismiss,
        onDismissFinished = {
            val route = pendingRoute
            pendingRoute = null
            onDismissFinished?.invoke()
            if (route != null) onOpen(route)
        },
    ) {
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            CardListGroup {
                if (state.accounts.isEmpty()) item { BasicComponent(summary = stringResource(Res.string.secondary_home_settings_no_account)) }
                state.accounts.forEach { account ->
                    item(key = account.id) {
                        val count = state.vehicles.count { it.ownerAccountId == account.id }
                        MarkWithDividerPreference(
                            checked = account.id == state.currentAccountId,
                            onCheckedChange = { if (account.id != state.currentAccountId) task.run { repository.selectAccount(account.id) } },
                            title = accountLabel(state, account.id),
                            summary = if (account.id in state.failedAccountIds) stringResource(Res.string.secondary_cvl_expired_count, count)
                                else count.takeIf { it > 0 }?.let { stringResource(Res.string.secondary_home_settings_vehicle_count, it) },
                            onClick = { detailAccountId = account.id },
                        )
                    }
                }
            }
        }
        Button(
            onClick = { pendingRoute = "accounts"; onDismiss() },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 10.dp),
            minHeight = 48.dp,
            enabled = state.accountsLoaded,
            colors = ButtonDefaults.buttonColors(color = COUITheme.colorScheme.primary, contentColor = COUITheme.colorScheme.onPrimary),
        ) {
            Text("＋ " + stringResource(Res.string.secondary_home_settings_add_account), style = COUITheme.textStyles.bodyL)
        }
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 10.dp)) {
            CardListGroup {
                item { VehicleDisplayModePreference(state) }
                item { ParkingMapProviderPreference { unsupported("map_provider") } }
            }
        }
        nativeEntries { route -> pendingRoute = route; onDismiss() }
    }
    CouiBottomSheet(
        show = shown != null,
        title = stringResource(Res.string.secondary_home_settings_account_detail),
        onDismiss = { detailAccountId = null },
    ) {
        if (shown != null) {
            val isCurrent = shown.id == state.currentAccountId
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                CardListGroup {
                    item { BasicComponent(title = stringResource(Res.string.secondary_home_settings_account_name), summary = accountLabel(state, shown.id)) }
                    item { BasicComponent(
                        title = stringResource(Res.string.secondary_coui_login_credential),
                        summary = stringResource(Res.string.secondary_token_masked),
                        endActions = {
                            Button(onClick = { if (repository.state.value.accounts.any { it.id == shown.id && it.token == shown.token }) { if (onCopyToken != null) onCopyToken(shown.token) else clipboard.setText(AnnotatedString(shown.token)) } },
                                colors = ButtonDefaults.buttonColors(color = androidx.compose.ui.graphics.Color.Transparent,
                                    contentColor = COUITheme.colorScheme.primary), materialBackdrop = false,
                                minWidth = 0.dp, minHeight = 32.dp) {
                                Text(stringResource(Res.string.secondary_coui_copy_token), style = COUITheme.textStyles.bodyS)
                            }
                        },
                    ) }
                    item { BasicComponent(
                        title = stringResource(Res.string.secondary_home_settings_login_state),
                        summary = stringResource(if (shown.id in state.failedAccountIds) Res.string.secondary_cvl_token_expired else Res.string.secondary_home_settings_logged_in),
                    ) }
                    item { BasicComponent(
                        title = stringResource(Res.string.secondary_home_settings_vehicles),
                        summary = stringResource(Res.string.secondary_home_settings_vehicle_count, state.vehicles.count { it.ownerAccountId == shown.id }),
                    ) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { detailAccountId = null; pendingDelete = shown.id }, modifier = Modifier.weight(1f), minHeight = 44.dp,
                    colors = ButtonDefaults.buttonColorsPrimary()) {
                    Text(stringResource(Res.string.secondary_coui_delete), style = COUITheme.textStyles.bodyM)
                }
                Button(onClick = { detailAccountId = null; if (!isCurrent) task.run { repository.selectAccount(shown.id) } },
                    enabled = !isCurrent && !task.busy, colors = ButtonDefaults.buttonColorsPrimary(), modifier = Modifier.weight(1f), minHeight = 44.dp) {
                    Text(stringResource(if (isCurrent) Res.string.secondary_coui_selected else Res.string.secondary_coui_select), style = COUITheme.textStyles.bodyM)
                }
            }
        }
    }
    CouiOverlayDialog(
        show = pendingDelete != null,
        title = stringResource(Res.string.secondary_coui_remove_account),
        summary = stringResource(Res.string.secondary_coui_account_retention_remove_hint),
        onDismissRequest = { pendingDelete = null },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(Res.string.ios_cancel)) { pendingDelete = null },
            positive = DialogButtonBarAction(stringResource(Res.string.secondary_coui_delete), recommended = true) {
                val id = pendingDelete
                pendingDelete = null
                if (id != null) task.run { repository.removeAccount(id) }
            },
        )
    }
}

/** Shared by the top-bar panel and its accessible settings route. */
@Composable
internal fun VehicleDisplayModePreference(state: AppState, modifier: Modifier = Modifier) {
    val host = io.github.lswlc33.zeehocoui.platform.LocalSystemHostPort.current
    val aggregate = host.aggregateVehicles()
    val task = rememberUiTask(replies = state.responses)
    androidx.compose.foundation.layout.Column(modifier) {
        CouiOverlayLifetime { OverlayDropdownPreference(
            items = listOf(stringResource(Res.string.secondary_home_settings_mode_separate), stringResource(Res.string.secondary_home_settings_mode_aggregate)),
            selectedIndex = if (aggregate) 1 else 0,
            title = stringResource(Res.string.secondary_home_settings_vehicle_display), enabled = !task.busy && state.accountsLoaded,
            onSelectedIndexChange = { index ->
                if ((index == 1) != aggregate) {
                    val identity = io.github.lswlc33.zeehocoui.platform.SystemHostIdentity.capture(state)
                    task.run { check(host.saveAggregateVehicles(identity, index == 1)) }
                }
            },
        ) }
    }
}

