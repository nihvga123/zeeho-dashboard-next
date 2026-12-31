package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.platform.*
import kotlin.math.round
import kotlin.math.roundToInt
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal typealias AndroidDeviceExternalFamily = DeviceExternalFamily
internal typealias AndroidDeviceExternalRow = DeviceExternalDevice
internal typealias AndroidDeviceExternalSnapshot = DeviceExternalSnapshot
internal fun androidDeviceExternalSecretValid(secret: String): Boolean =
    secret.trim().replace(" ", "").replace(":", "").replace("-", "").let { it.matches(Regex("[0-9]{6}")) || it.matches(Regex("[0-9a-fA-F]{12}")) }

@Composable
private fun AndroidDeviceExternalActionButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        minWidth = 0.dp,
        minHeight = 32.dp,
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        colors = ButtonDefaults.buttonColors(
            color = COUITheme.colorScheme.secondaryButton,
            contentColor = COUITheme.colorScheme.labelPrimary,
        ),
    ) { Text(text, style = COUITheme.textStyles.bodyS, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

private fun externalFamilyLabel(family: AndroidDeviceExternalFamily): StringResource = when (family) {
    AndroidDeviceExternalFamily.UNKNOWN -> Res.string.device_parity_cext_family_unknown
    AndroidDeviceExternalFamily.ANT -> Res.string.device_parity_cext_family_ant
    AndroidDeviceExternalFamily.YANYANG -> Res.string.device_parity_cext_family_yanyang
    AndroidDeviceExternalFamily.JBD -> Res.string.device_parity_cext_family_jbd
    AndroidDeviceExternalFamily.GUOXUAN -> Res.string.device_parity_cext_family_guoxuan
    AndroidDeviceExternalFamily.JIKONG -> Res.string.device_parity_cext_family_jikong
    AndroidDeviceExternalFamily.YADI -> Res.string.device_parity_cext_family_yadi
    AndroidDeviceExternalFamily.MINGTANG -> Res.string.device_parity_cext_family_mingtang
    AndroidDeviceExternalFamily.LANBAO -> Res.string.device_parity_cext_family_lanbao
    AndroidDeviceExternalFamily.LUXING -> Res.string.device_parity_cext_family_luxing
    AndroidDeviceExternalFamily.CHIAJOU -> Res.string.device_parity_cext_family_chiajou
    AndroidDeviceExternalFamily.LIDE -> Res.string.device_parity_cext_family_lide
    AndroidDeviceExternalFamily.BEIWA -> Res.string.device_parity_cext_family_beiwa
    AndroidDeviceExternalFamily.XINGHENG -> Res.string.device_parity_cext_family_xingheng
    AndroidDeviceExternalFamily.ZHIBA -> Res.string.device_parity_cext_family_zhiba
    AndroidDeviceExternalFamily.SHANCHONG -> Res.string.device_parity_cext_family_shanchong
    AndroidDeviceExternalFamily.XIAOHA -> Res.string.device_parity_cext_family_xiaoha
}

private fun externalConnectionLabel(state: String): StringResource = when (state) {
    "CONNECTING" -> Res.string.device_acceptance_cext_connecting
    "DISCOVERING" -> Res.string.device_acceptance_cext_discovering
    "SUBSCRIBING" -> Res.string.device_acceptance_cext_subscribing
    "WAITING_DATA" -> Res.string.device_acceptance_cext_waiting_data
    "CONNECTED" -> Res.string.device_acceptance_cext_connected
    "RECONNECTING" -> Res.string.device_acceptance_cext_reconnecting
    else -> Res.string.device_acceptance_cext_disconnected
}

/** 对甲胄控制器把“物理链路已连”和“实时量已就绪”分开显示。 */
@Composable
private fun externalConnectionSummary(snapshot: AndroidDeviceExternalSnapshot): String =
    if (snapshot.slot == "controller" && snapshot.connection == "CONNECTED" && snapshot.lastDataAtMs == 0L) {
        "已连接 · 正在初始化实时量"
    } else {
        stringResource(externalConnectionLabel(snapshot.connection))
    }

private fun externalErrorLabel(error: String): StringResource = when (error) {
    "PERMISSION" -> Res.string.device_acceptance_cext_error_permission
    "BLUETOOTH_OFF" -> Res.string.device_acceptance_cext_error_bluetooth
    "LOCATION_OFF" -> Res.string.device_acceptance_cext_error_location
    "SCAN_FAILED", "SCAN_COOLDOWN" -> Res.string.device_acceptance_cext_error_scan
    "UNSUPPORTED_GATT" -> Res.string.device_acceptance_cext_error_gatt
    "NOTIFY_FAILED" -> Res.string.device_acceptance_cext_error_notify
    "WRITE_FAILED" -> Res.string.device_acceptance_cext_error_write
    "DATA_TIMEOUT" -> Res.string.device_acceptance_cext_error_timeout
    "UNSUPPORTED_FAMILY" -> Res.string.device_acceptance_cext_error_family
    "INVALID_SECRET" -> Res.string.device_acceptance_cext_error_secret
    "STORAGE_FAILED" -> Res.string.device_acceptance_cext_error_storage
    else -> Res.string.device_acceptance_cext_error_connect
}

/** 外设页的两种用途：连接页只做配对/断连，模块页只看数和改参数。 */
internal enum class AndroidDeviceExternalMode(val key: String, val title: String) {
    CONNECT("connect", "蓝牙外设"),
    CONTROLLER("controller", "控制器（甲胄 DMX）"),
    PACK("pack", "电池保护板"),
    METER("meter", "电池计量模块（电池 e 管家）"),
    CHARGER("charger", "充电器（贝瓦云充）"),
    ;
    companion object {
        fun of(value: String?): AndroidDeviceExternalMode = entries.firstOrNull { it.key == value } ?: CONNECT
    }
}

/** 入口：mode 决定打开连接页还是某一类设备的模块页；模块页里的设置是页面内的整屏切换。 */
@Composable
internal fun AndroidDeviceExternalContent(onBack: () -> Unit, modifier: Modifier, snapshot: AndroidDeviceExternalSnapshot,
    searchFocus: String? = null, mode: String? = "connect", onOpen: (String) -> Unit = {}) {
    // 外设页和参数弹层是重毛玻璃/金属材质的使用大户。用户真机上页面进入和弹窗都明显掉帧，
    // 这里只对这套外设界面关闭运行时模糊、金属材质和 squircle 描边；其它页面保持原效果。
    CompositionLocalProvider(
        LocalCouiBlurEnabled provides false,
        io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled provides false,
        io.github.suqi8.coui.kmp.squircle.LocalSquircleEnabled provides false,
    ) {
        when (val target = AndroidDeviceExternalMode.of(mode)) {
            AndroidDeviceExternalMode.CONNECT -> AndroidDeviceExternalConnectPage(onBack, modifier, snapshot, searchFocus)
            else -> AndroidDeviceExternalModulePage(onBack, modifier, snapshot, target, onOpen)
        }
    }
}

/** A. 连接页：槽位选择 + 当前槽位已记忆设备状态 + 扫描/配对/忘记。 */
@Composable
private fun AndroidDeviceExternalConnectPage(onBack: () -> Unit, modifier: Modifier, snapshot: AndroidDeviceExternalSnapshot, searchFocus: String?) {
    val listState = rememberLazyListState()
    val targetIndex = if (searchFocus == "external-scan") 2 else 1
    val flashAlpha = rememberSubpageSearchFlashAlpha(searchFocus != null, listState, targetIndex)
    val highlightColor = searchFocusHighlightColor()
    val feedback = rememberDevicePageFeedback()
    val host = deviceHostSnapshot()
    var candidate by remember { mutableStateOf<AndroidDeviceExternalRow?>(null) }
    var forget by remember { mutableStateOf<String?>(null) }
    var family by remember { mutableStateOf(AndroidDeviceExternalFamily.UNKNOWN) }
    var secret by remember { mutableStateOf("") }
    fun dismiss() { candidate = null; secret = "" }
    LaunchedEffect(snapshot.vehicleAvailable) { if (!snapshot.vehicleAvailable) { dismiss(); forget = null } }
    CouiPage(title = AndroidDeviceExternalMode.CONNECT.title, onBack = onBack, modifier = modifier, listState = listState,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar, overlays = {
            CouiOverlayDialog(show = candidate != null && snapshot.vehicleAvailable, title = stringResource(Res.string.device_parity_cext_connect_title),
                summary = candidate?.name?.ifBlank { stringResource(Res.string.device_parity_cext_unnamed_device) },
                onDismissRequest = ::dismiss, customContent = {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                        CardListGroup {
                            item { BasicComponent(summary = stringResource(Res.string.device_parity_cext_connect_hint)) }
                            item { CouiOverlayLifetime { OverlayDropdownPreference(title = stringResource(Res.string.device_parity_cext_family),
                                items = AndroidDeviceExternalFamily.entries.map { stringResource(externalFamilyLabel(it)) },
                                selectedIndex = family.ordinal, onSelectedIndexChange = { index ->
                                    family = AndroidDeviceExternalFamily.entries[index]
                                    secret = if (family == AndroidDeviceExternalFamily.LANBAO) "666666" else ""
                                }) } }
                            if (family == AndroidDeviceExternalFamily.UNKNOWN) item { BasicComponent(summary = stringResource(Res.string.device_parity_cext_select_family)) }
                            else if (!family.supportsConnection) item { BasicComponent(summary = stringResource(Res.string.device_parity_cext_identify_only)) }
                            if (family == AndroidDeviceExternalFamily.LANBAO) {
                                item { InputPreference(value = secret, onValueChange = { secret = it.take(12) },
                                    title = stringResource(Res.string.device_parity_cext_secret_title), hint = stringResource(Res.string.device_parity_cext_secret_hint),
                                    maxCount = 12, showPasswordToggle = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                    visualTransformation = PasswordVisualTransformation(),
                                    errorMessage = if (androidDeviceExternalSecretValid(secret)) "" else stringResource(Res.string.device_parity_cext_secret_invalid)) }
                                item { BasicComponent(summary = stringResource(Res.string.device_parity_cext_secret_note)) }
                            }
                        }
                    }
                }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_cancel)) { dismiss() },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_connect_remember), recommended = true,
                        enabled = host.foreground && snapshot.vehicleAvailable && snapshot.permissionGranted && snapshot.bluetoothSupported && snapshot.bluetoothEnabled &&
                            candidate?.let { chosen -> snapshot.devices.any { it.id == chosen.id } } == true && family.supportsConnection &&
                            (family != AndroidDeviceExternalFamily.LANBAO || androidDeviceExternalSecretValid(secret))) {
                        val chosen = candidate?.takeIf { current ->
                            host.foreground && snapshot.vehicleAvailable && snapshot.permissionGranted && snapshot.bluetoothSupported &&
                                snapshot.bluetoothEnabled && snapshot.devices.any { it.id == current.id } && family.supportsConnection &&
                                (family != AndroidDeviceExternalFamily.LANBAO || androidDeviceExternalSecretValid(secret))
                        }
                        if (chosen != null) {
                            val parameters = mapOf("id" to chosen.id, "family" to family.name, "secret" to secret)
                            dismiss()
                            feedback.host(DeviceHostAction.ExternalConnect, parameters)
                        }
                    })
            }
            CouiOverlayDialog(show = forget != null && forget == snapshot.remembered?.id && snapshot.vehicleAvailable,
                title = stringResource(Res.string.device_parity_cext_forget_title), summary = stringResource(Res.string.device_parity_cext_forget_body), onDismissRequest = { forget = null }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_keep)) { forget = null },
                    positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_forget),
                        enabled = host.foreground && snapshot.vehicleAvailable && forget == snapshot.remembered?.id, recommended = true) {
                        val id = forget; forget = null
                        if (host.foreground && snapshot.vehicleAvailable && id != null && snapshot.remembered?.id == id) {
                            feedback.host(DeviceHostAction.ExternalForget, mapOf("id" to id))
                        }
                    })
            }
        }) {
        if (!snapshot.vehicleAvailable) {
            item("vehicle_required") { EmptyState(title = stringResource(Res.string.device_acceptance_cext_vehicle_required)) }
            return@CouiPage
        }
        item("slots") {
            ExternalModuleSection("外设槽位")
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup { item {
                Column(Modifier.fillMaxWidth().padding(6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("选哪个槽位，就给哪类设备配对", style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            "controller" to "控制器",
                            "pack" to "保护板",
                            "meter" to "计量模块",
                            "charger" to "充电器",
                        ).forEach { (key, label) ->
                            AndroidDeviceExternalActionButton(
                                text = label,
                                enabled = host.foreground && snapshot.slot != key,
                                onClick = { if (host.foreground) feedback.host(DeviceHostAction.ExternalSelectSlot, mapOf("slot" to key)) },
                            )
                        }
                    }
                }
            } } }
        }
        item("device") {
            ExternalModuleSection("设备")
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)
                .searchFocusFlashOverlay(if (searchFocus == "external-remembered") flashAlpha else 0f, highlightColor, 18.dp)) { CardListGroup { item {
                val row = snapshot.remembered ?: snapshot.telemetryDevice
                BasicComponent(title = row?.name?.ifBlank { stringResource(Res.string.device_parity_cext_unnamed_device) }
                    ?: stringResource(Res.string.device_parity_cext_remembered_empty),
                    summary = (row?.let { stringResource(externalFamilyLabel(it.family)) + " · " + it.id + "\n" } ?: "") +
                        externalConnectionSummary(snapshot) +
                        (snapshot.lastDataLabel.takeIf { it.isNotBlank() }?.let { "\n最后数据 $it" } ?: ""),
                    endActions = {
                        snapshot.remembered?.let { remembered -> Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            val disconnected = snapshot.connection in setOf("DISCONNECTED", "RECONNECTING")
                            AndroidDeviceExternalActionButton(
                                text = stringResource(if (disconnected) Res.string.device_parity_cext_retry_short else Res.string.device_parity_cext_disconnect_short),
                                enabled = host.foreground && snapshot.remembered?.id == remembered.id,
                                onClick = {
                                    if (host.foreground && snapshot.remembered?.id == remembered.id) {
                                        feedback.host(if (disconnected) DeviceHostAction.ExternalRetry else DeviceHostAction.ExternalDisconnect, emptyMap())
                                    }
                                },
                            )
                            AndroidDeviceExternalActionButton(
                                text = stringResource(Res.string.device_parity_cext_forget_short),
                                enabled = host.foreground && snapshot.remembered?.id == remembered.id,
                                onClick = { if (host.foreground && snapshot.remembered?.id == remembered.id) forget = remembered.id },
                            )
                        } }
                    })
            } } }
        }
        item("scan") {
            ExternalModuleSection("连接设备")
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)
                .searchFocusFlashOverlay(if (searchFocus == "external-scan") flashAlpha else 0f, highlightColor, 18.dp)) { CardListGroup {
                item {
                    val label = when {
                        !snapshot.permissionGranted -> if (snapshot.locationRequired) Res.string.device_acceptance_cext_allow_location_permission else Res.string.device_acceptance_cext_allow_permission
                        !snapshot.bluetoothEnabled -> Res.string.device_acceptance_cext_enable_bluetooth
                        snapshot.locationRequired && !snapshot.locationEnabled -> Res.string.device_acceptance_cext_enable_location
                        snapshot.scanning -> Res.string.device_wiring_stop_scan
                        else -> Res.string.device_parity_cext_start_scan
                    }
                    BasicComponent(title = stringResource(if (!snapshot.bluetoothSupported) Res.string.device_acceptance_cext_unsupported_bluetooth else if (snapshot.scanning) Res.string.device_wiring_scanning else Res.string.device_parity_cext_scan_stopped),
                        summary = stringResource(when {
                            !snapshot.permissionGranted -> Res.string.device_acceptance_cext_permission_hint
                            snapshot.locationRequired && !snapshot.locationEnabled -> Res.string.device_acceptance_cext_location_hint
                            else -> Res.string.device_parity_cext_scan_hint
                        }), endActions = { AndroidDeviceExternalActionButton(
                            text = stringResource(label), enabled = snapshot.bluetoothSupported && host.foreground,
                            onClick = {
                                if (host.foreground && snapshot.bluetoothSupported) {
                                    feedback.host(if (snapshot.scanning) DeviceHostAction.ExternalStopScan else DeviceHostAction.ExternalScan, emptyMap())
                                }
                            },
                        ) })
                }
                if (snapshot.error.isNotBlank()) item { BasicComponent(title = stringResource(Res.string.device_acceptance_cext_error_title), summary = stringResource(externalErrorLabel(snapshot.error))) }
                if (!snapshot.permissionGranted && snapshot.bluetoothSupported) item { BasicComponent(
                    title = stringResource(Res.string.device_acceptance_cext_permission_settings), enabled = host.foreground,
                    onClick = { if (host.foreground) feedback.host(DeviceHostAction.ExternalPermissionSettings, emptyMap()) }) }
            } }
        }
        if (snapshot.devices.isEmpty()) item("empty") {
            Column(Modifier.fillMaxWidth()) {
                EmptyState(title = stringResource(Res.string.device_parity_cext_no_devices))
                Text(stringResource(Res.string.device_parity_cext_no_devices_hint), Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            }
        } else item("results") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup {
                snapshot.devices.forEach { row -> item {
                    val labels = buildList {
                        add(stringResource(externalFamilyLabel(row.family)))
                        if (!row.family.supportsConnection && row.family != AndroidDeviceExternalFamily.UNKNOWN) add(stringResource(Res.string.device_parity_cext_identify_only))
                        if (snapshot.remembered?.id == row.id) add(stringResource(Res.string.device_acceptance_cext_remembered_tag))
                    }
                    BasicComponent(title = row.name.ifBlank { stringResource(Res.string.device_parity_cext_unnamed_device) }, summary = labels.joinToString(" · ") + "\n" + row.id,
                        endActions = { row.rssi?.let {
                            RollingMetric(stringResource(Res.string.device_parity_cext_rssi, it),
                                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                                rollOnesDigit = false, overflow = TextOverflow.Clip)
                        } },
                        onClick = { candidate = row; family = row.family; secret = if (row.family == AndroidDeviceExternalFamily.LANBAO) "666666" else "" })
                } }
            } }
        }
    }
}

/** B. 模块页：一类设备一页，只看数和一个「设置」入口；断开/重连/忘记收进状态条的展开区。 */
@Composable
private fun AndroidDeviceExternalModulePage(onBack: () -> Unit, modifier: Modifier, snapshot: AndroidDeviceExternalSnapshot,
    module: AndroidDeviceExternalMode, onOpen: (String) -> Unit) {
    val listState = rememberLazyListState()
    /** 控制器设置里的分组列表；参数组/诊断页返回时复用，不能跟着子页面销毁。 */
    val settingsListState = remember(module) { LazyListState() }
    val feedback = rememberDevicePageFeedback()
    val host = deviceHostSnapshot()
    var expanded by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf<String?>(null) }
    // 设置是这一页里的整屏切换，刻意不进导航栈；用显式页面栈，返回箭头每次只退一层：
    // [0] 模块主页 → [0,1] 设置页 → [0,1,组序号+2] 参数组。
    // 自研导航注册表认不了新的路由类，按路由进设置页会直接崩在 CompositionLocal 上。
    var stack by remember(module) { mutableStateOf(listOf(0)) }
    val page = stack.last()
    // 系统返回键也逐层退：参数组 → 设置页 → 模块主页，而不是一次退回上一级页面。
    val registerBack = LocalRideBackHandler.current
    val latestStack by rememberUpdatedState(stack)
    DisposableEffect(registerBack, page) {
        val deep = latestStack.size > 1
        if (deep) registerBack { if (latestStack.size > 1) stack = latestStack.dropLast(1) }
        onDispose { if (deep) registerBack(null) }
    }
    // 进模块页先把外设槽位切到本页对应的槽位，读数与写入才落在同一台设备上。
    LaunchedEffect(module, snapshot.vehicleAvailable, snapshot.slot) {
        if (snapshot.vehicleAvailable && snapshot.slot != module.key) {
            feedback.host(DeviceHostAction.ExternalSelectSlot, mapOf("slot" to module.key))
        }
    }
    val row = snapshot.remembered ?: snapshot.telemetryDevice
    val ageSeconds = rememberExternalAgeSeconds(snapshot.lastDataAtMs)
    if (page > 0) {
        AndroidDeviceExternalSettingsPage(module = module, groupIndex = if (page >= 2) page - 2 else null,
            // 每次只退一层：参数组 → 设置页 → 模块主页。
            onBack = { if (stack.size > 1) stack = stack.dropLast(1) }, modifier = modifier, snapshot = snapshot,
            onOpenGroup = { index -> stack = stack + (index + 2) }, listState = settingsListState)
        return
    }
    CouiPage(title = module.title, onBack = onBack, modifier = modifier, listState = listState,
        wide = isWideWindow(), snackbarHostState = feedback.snackbar, overlays = {
            CouiOverlayDialog(show = forget != null && forget == snapshot.remembered?.id && snapshot.vehicleAvailable,
                title = stringResource(Res.string.device_parity_cext_forget_title), summary = stringResource(Res.string.device_parity_cext_forget_body),
                onDismissRequest = { forget = null }) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AndroidExternalPressButton(text = stringResource(Res.string.device_parity_cext_keep),
                        enabled = true, primary = false, modifier = Modifier.weight(1f)) { forget = null }
                    AndroidExternalPressButton(text = stringResource(Res.string.device_parity_cext_forget),
                        enabled = host.foreground && snapshot.vehicleAvailable && forget == snapshot.remembered?.id,
                        primary = true, modifier = Modifier.weight(1f)) {
                        val id = forget
                        forget = null
                        if (host.foreground && snapshot.vehicleAvailable && id != null && snapshot.remembered?.id == id) {
                            feedback.host(DeviceHostAction.ExternalForget, mapOf("id" to id))
                        }
                    }
                }
            }
        }) {
        if (!snapshot.vehicleAvailable) {
            item("vehicle_required") { EmptyState(title = stringResource(Res.string.device_acceptance_cext_vehicle_required)) }
            return@CouiPage
        }
        item("status") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup {
                if (row == null) {
                    item {
                        AndroidExternalPressable(enabled = host.foreground) {
                            BasicComponent(title = "未连接 · 去连接", summary = "点这里到「蓝牙外设」配一台设备",
                                enabled = host.foreground, onClick = { if (host.foreground) onOpen("external_devices") })
                        }
                    }
                } else {
                    item {
                        AndroidExternalPressable {
                            BasicComponent(
                                title = row.name.ifBlank { stringResource(Res.string.device_parity_cext_unnamed_device) },
                                summary = externalConnectionSummary(snapshot) + " · " + androidExternalFreshnessLabel(ageSeconds),
                                endActions = {
                                    Icon(COUIIcons.ChevronForward, null, Modifier.size(16.dp).rotate(if (expanded) 90f else 0f),
                                        tint = COUITheme.colorScheme.labelTertiary)
                                },
                                onClick = { expanded = !expanded },
                            )
                        }
                    }
                    if (expanded) {
                        val disconnected = snapshot.connection in setOf("DISCONNECTED", "RECONNECTING")
                        item("status_retry") {
                            AndroidExternalPressable(enabled = host.foreground) {
                                BasicComponent(
                                    title = stringResource(if (disconnected) Res.string.device_parity_cext_retry_short else Res.string.device_parity_cext_disconnect_short),
                                    summary = if (disconnected) "重新发起一次连接" else "断开后不再接收这台设备的数据",
                                    enabled = host.foreground,
                                    onClick = {
                                        if (host.foreground) {
                                            feedback.host(if (disconnected) DeviceHostAction.ExternalRetry else DeviceHostAction.ExternalDisconnect, emptyMap())
                                        }
                                    },
                                )
                            }
                        }
                        item("status_forget") {
                            AndroidExternalPressable(enabled = host.foreground) {
                                BasicComponent(
                                    title = stringResource(Res.string.device_parity_cext_forget_short), summary = "取消记忆，下次要重新配对",
                                    enabled = host.foreground,
                                    onClick = { if (host.foreground) forget = row.id })
                            }
                        }
                    }
                }
            } } }
        when (module) {
            AndroidDeviceExternalMode.CONTROLLER -> item("monitor") {
                ExternalMonitorCard(listOf(
                    "母线电压" to androidDeviceNumber(snapshot.busVoltage, 2, "V"),
                    "母线电流" to androidDeviceNumber(snapshot.busCurrent, 2, "A"),
                    "相线峰值电流" to androidDeviceNumber(snapshot.phaseCurrent, 2, "A"),
                    "弱磁电流" to androidDeviceNumber(snapshot.fieldCurrent, 2, "A"),
                    "油门电压" to androidDeviceNumber(snapshot.throttleVoltage, 2, "V"),
                    "电机转速" to androidDeviceNumber(snapshot.motorRpm, 0, "rpm"),
                ), ageSeconds)
            }
            AndroidDeviceExternalMode.METER -> item("monitor") { ExternalMonitorCard(batteryRows(snapshot, withBalancing = false, showDelta = false), ageSeconds) }
            AndroidDeviceExternalMode.CHARGER -> item("monitor") {
                ExternalMonitorCard(listOf(
                    "实时电压" to androidDeviceNumber(snapshot.voltage, 2, "V"),
                    "实时电流" to androidDeviceNumber(snapshot.current, 2, "A"),
                    "实时功率" to androidDeviceNumber(snapshot.power ?: snapshot.voltage?.let { v -> snapshot.current?.let { i -> v * i } }, 1, "W"),
                ), ageSeconds)
            }
            AndroidDeviceExternalMode.PACK -> item("monitor") { ExternalMonitorCard(batteryRows(snapshot, withBalancing = true), ageSeconds) }
            AndroidDeviceExternalMode.CONNECT -> Unit
        }
        // 模块页唯一的设置入口就是这张卡（右上角齿轮已去掉）；保护板纯只读，不给。
        if (module != AndroidDeviceExternalMode.PACK) item("settings_entry") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup { item {
                AndroidExternalPressable(enabled = host.foreground) {
                    BasicComponent(
                        title = "设置",
                        endActions = {
                            Icon(COUIIcons.ChevronForward, null, Modifier.size(16.dp),
                                tint = COUITheme.colorScheme.labelTertiary)
                        },
                        onClick = { if (host.foreground) stack = stack + 1 },
                    )
                }
            } } }
        }
    }
}

/** 按下动效的时长：设置卡片与状态条按钮共用，120~160ms 之内。 */
internal const val AndroidExternalPressMillis: Int = 140

/**
 * 统一的按压反馈容器：自己用 pointerInput 观察按下/松开（只监听、不消费事件，内部点击照常触发），
 * 按下缩到 0.96~0.97 并轻微变暗，松开 140ms 回弹。
 * 上一版把 interactionSource 交给各组件内部转发，结果按下状态收不到，所有按键看起来都没有反馈；
 * 这里把动效挂在自己的真实按压状态上，外壳不依赖子组件实现。
 */
@Composable
internal fun AndroidExternalPressable(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    scale: Float = 0.97f,
    dim: Float = 0.94f,
    content: @Composable () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val currentScale by animateFloatAsState(if (pressed) scale else 1f,
        animationSpec = tween(AndroidExternalPressMillis), label = "external-press-scale")
    val currentDim by animateFloatAsState(if (pressed) dim else 1f,
        animationSpec = tween(AndroidExternalPressMillis), label = "external-press-dim")
    Box(
        modifier.fillMaxWidth()
            .graphicsLayer {
                scaleX = currentScale
                scaleY = currentScale
                alpha = currentDim
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.none { it.pressed }) break
                        }
                    } finally {
                        pressed = false
                    }
                }
            }
    ) { content() }
}

/** 可按压的按钮：保存条、弹层「完成」与确认弹窗共用。 */
@Composable
internal fun AndroidExternalPressButton(
    text: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    onClick: () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val currentScale by animateFloatAsState(if (pressed) 0.96f else 1f,
        animationSpec = tween(AndroidExternalPressMillis), label = "external-button-scale")
    val currentDim by animateFloatAsState(if (pressed) 0.92f else 1f,
        animationSpec = tween(AndroidExternalPressMillis), label = "external-button-dim")
    Box(
        modifier
            .graphicsLayer {
                scaleX = currentScale
                scaleY = currentScale
                alpha = currentDim
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.none { it.pressed }) break
                        }
                    } finally {
                        pressed = false
                    }
                }
            }
    ) {
        Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth(),
            minWidth = 0.dp, minHeight = 48.dp,
            colors = if (primary) ButtonDefaults.buttonColorsPrimary()
            else ButtonDefaults.buttonColors(color = COUITheme.colorScheme.secondaryButton,
                contentColor = COUITheme.colorScheme.labelPrimary)) {
            Text(text)
        }
    }
}

@Composable
internal fun ExternalModuleSection(title: String) {
    PreferenceCategory(title = title)
}

/** 监控区多久没更新算过期；超过这个秒数整块变灰并提示。 */
internal const val EXTERNAL_DATA_EXPIRE_SECONDS: Long = 10

/** 距最近一次数据的秒数；从没收到过数据返回 -1。每秒刷新，用于「N 秒前更新」。 */
@Composable
internal fun rememberExternalAgeSeconds(lastDataAtMs: Long): Long {
    var nowMs by remember { mutableLongStateOf(kotlin.time.Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(lastDataAtMs) {
        while (true) {
            nowMs = kotlin.time.Clock.System.now().toEpochMilliseconds()
            delay(1_000)
        }
    }
    return if (lastDataAtMs <= 0) -1 else ((nowMs - lastDataAtMs) / 1000).coerceAtLeast(0)
}

internal fun androidExternalFreshnessLabel(ageSeconds: Long): String = when {
    ageSeconds < 0 -> "等待数据"
    ageSeconds < 1 -> "刚刚更新"
    ageSeconds < 60 -> "$ageSeconds 秒前更新"
    else -> "${ageSeconds / 60} 分钟前更新"
}

/** 监控区：一张卡，一行一个读数，只读；底部给出更新时间，过期后整块变灰。 */
@Composable
internal fun ExternalMonitorCard(rows: List<Pair<String, String>>, ageSeconds: Long) {
    val expired = ageSeconds < 0 || ageSeconds > EXTERNAL_DATA_EXPIRE_SECONDS
    ExternalModuleSection("监控")
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rows.forEach { (label, value) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), style = COUITheme.textStyles.bodyM,
                        color = if (expired) COUITheme.colorScheme.labelTertiary else COUITheme.colorScheme.labelSecondary)
                    Text(value, style = COUITheme.textStyles.bodyM,
                        color = if (expired) COUITheme.colorScheme.labelTertiary else COUITheme.colorScheme.labelPrimary)
                }
            }
            Text((if (expired) "数据已过期 · " else "") + androidExternalFreshnessLabel(ageSeconds),
                style = COUITheme.textStyles.bodyXS,
                color = if (expired) COUITheme.colorScheme.labelTertiary else COUITheme.colorScheme.labelSecondary)
        }
    }
}

/** 读数文本：整数不带小数点，小数按两位截断，末尾拼单位。 */
internal fun androidTuningText(value: Double, unit: String): String {
    if (!value.isFinite()) return "—"
    val body = if (value % 1.0 == 0.0) value.toLong().toString() else (round(value * 100) / 100).toString()
    return if (unit.isBlank()) body else "$body $unit"
}

/** 下拉参数当前选中项的标签。 */
internal fun androidTuningOptionLabel(param: DeviceExternalTuningParam, value: Double): String {
    val index = param.optionValues.indexOfFirst { it == value }
    return param.options.getOrNull(index)?.takeIf { it.isNotBlank() } ?: value.toInt().toString()
}

/** 保护板 / 计量模块共用的读数行；计量模块没有均衡状态，也没有可信的压差。 */
internal fun batteryRows(
    snapshot: AndroidDeviceExternalSnapshot,
    withBalancing: Boolean,
    /** 里德计量模块的单体电压帧解析不可靠，传 false 直接不显示这一行。 */
    showDelta: Boolean = true,
): List<Pair<String, String>> {
    val unknown = "—"
    val state = when (snapshot.chargeState) {
        "CHARGING" -> "充电中"
        "DISCHARGING" -> "放电中"
        "IDLE" -> "静置"
        else -> unknown
    }
    return buildList {
        add("电量" to (snapshot.soc?.let { "$it %" } ?: unknown))
        add("总电压" to androidDeviceNumber(snapshot.voltage, 2, "V"))
        add("电流" to androidDeviceNumber(snapshot.current, 2, "A"))
        add("功率" to androidDeviceNumber(snapshot.power ?: snapshot.voltage?.let { v -> snapshot.current?.let { i -> v * i } }, 1, "W"))
        if (showDelta) add("压差" to androidDeviceNumber(snapshot.deltaVoltage?.times(1000), 0, "mV"))
        add("温度" to androidDeviceNumber(snapshot.temperature, 1, "℃"))
        add("状态" to state)
        if (withBalancing) add("均衡" to when (snapshot.balancing) {
            true -> "均衡中"
            false -> "未均衡"
            null -> unknown
        })
    }
}


internal fun androidDeviceNumber(value: Double?, digits: Int = 1, unit: String = ""): String {
    if (value == null || !value.isFinite()) return "—"
    val scale = when (digits) { 0 -> 1.0; 2 -> 100.0; 3 -> 1000.0; else -> 10.0 }
    val rounded = round(value * scale) / scale
    return (if (digits == 0) rounded.toLong().toString() else rounded.toString()) + if (unit.isEmpty()) "" else " " + unit
}

internal val DeviceExternalSnapshot.hasHomeTelemetry: Boolean
    get() = connected && vehicleAvailable && permissionGranted && bluetoothSupported && bluetoothEnabled &&
        connection in setOf("WAITING_DATA", "CONNECTED") && telemetryDevice != null && telemetryDevice.id == remembered?.id

@Composable
internal fun AndroidDeviceExternalTelemetry(snapshot: DeviceExternalSnapshot, onClick: (() -> Unit)? = null) {
    val device = snapshot.telemetryDevice ?: return
    val values = buildList {
        add(Res.string.device_acceptance_cext_soc to (snapshot.soc?.toString() ?: stringResource(Res.string.device_wiring_unknown)))
        add(Res.string.device_acceptance_cext_voltage to androidDeviceNumber(snapshot.voltage, 2))
        add(Res.string.device_acceptance_cext_current to androidDeviceNumber(snapshot.current, 2))
        add(Res.string.device_acceptance_cext_power to androidDeviceNumber(snapshot.power, 0))
        // 首页卡固定看保护板，压差是保护板的关键指标，始终保留这一项。
        add(Res.string.device_acceptance_cext_delta to androidDeviceNumber(snapshot.deltaVoltage?.times(1000), 0))
        add(Res.string.device_acceptance_cext_temperature to androidDeviceNumber(snapshot.temperature, 1))
        add(Res.string.device_acceptance_cext_charge_state to stringResource(when (snapshot.chargeState) {
            "CHARGING" -> Res.string.device_acceptance_cext_charging
            "DISCHARGING" -> Res.string.device_acceptance_cext_discharging
            "IDLE" -> Res.string.device_acceptance_cext_idle
            else -> Res.string.device_wiring_unknown
        }))
        add(Res.string.device_acceptance_cext_balancing to stringResource(when (snapshot.balancing) {
            true -> Res.string.device_acceptance_cext_balance_on
            false -> Res.string.device_acceptance_cext_balance_off
            null -> Res.string.device_wiring_unknown
        }))
    }
    val surface = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)
    MediaHomeSurfaceCard(surface.then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(device.name.ifBlank { stringResource(Res.string.device_parity_cext_unnamed_device) }, Modifier.weight(1f), style = COUITheme.textStyles.bodyM, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(stringResource(externalConnectionLabel(snapshot.connection)), Modifier.weight(1f),
                    style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, textAlign = TextAlign.End, maxLines = 2)
            }
            Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                values.chunked(3).forEach { row -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (label, value) -> Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(stringResource(label), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, maxLines = 2)
                        val color = if (snapshot.stale) COUITheme.colorScheme.labelTertiary else COUITheme.colorScheme.labelPrimary
                        if (label == Res.string.device_acceptance_cext_charge_state ||
                            label == Res.string.device_acceptance_cext_balancing) {
                            Text(value, style = COUITheme.textStyles.headlineXS, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        } else {
                            RollingMetric(value, style = COUITheme.textStyles.headlineXS, color = color,
                                rollOnesDigit = label == Res.string.device_acceptance_cext_temperature)
                        }
                    } }
                } }
            }
        }
    }
}
