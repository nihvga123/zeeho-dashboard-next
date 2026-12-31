package io.github.lswlc33.zeehocoui.vehicle.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.ui.CouiInfoTooltip
import io.github.lswlc33.zeehocoui.ui.CouiOverlayDialog
import io.github.lswlc33.zeehocoui.ui.CouiPage
import io.github.lswlc33.zeehocoui.ui.MediaHomeSurfaceCard
import io.github.lswlc33.zeehocoui.ui.playSearchFocusFlash
import io.github.lswlc33.zeehocoui.ui.searchFocusFlashOverlay
import io.github.lswlc33.zeehocoui.ui.searchFocusHighlightColor
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.icon.extended.Settings
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** The same resolved catalog, grouping and controls are rendered by Android and Apple hosts. */
@Composable
fun VehicleSettingsPage(
    model: VehicleSettingsPageModel,
    text: (Int, List<Any>) -> String,
    onOffer: (VehicleSetting, String) -> Unit,
    onEdit: (VehicleSetting) -> Unit,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    loading: Boolean = false,
    writingKeys: Set<String> = emptySet(),
    stateKey: Any? = Unit,
    readOnly: Boolean = false,
    bottomBar: @Composable () -> Unit = {},
    platformRow: @Composable (ResolvedVehicleEntry) -> Boolean = { false },
    groupIcon: (VehicleGroup) -> ImageVector = ::vehicleSettingsGroupIcon,
    groupHeader: (@Composable (VehicleGroup, String, Int?, Boolean, () -> Unit) -> Unit)? = null,
    before: LazyListScope.() -> Unit = {},
    leadingItemCount: Int = 0,
    searchContentVisible: Boolean = true,
    searchResultsVisible: Boolean = false,
    searchFocus: String? = null,
    searchFocusNonce: Int = 0,
    onSearchFocusHandled: () -> Unit = {},
    pageHost: (@Composable (LazyListScope.() -> Unit, @Composable () -> Unit, androidx.compose.foundation.lazy.LazyListState) -> Unit)? = null,
    /** 个人定制：「骑行偏好」整组换成控制器入口，点进去是控制器专属页（监控 + 参数表）。 */
    onOpenController: () -> Unit = {},
    /** 控制器入口上的一句话：连没连、读没读到参数。 */
    controllerSummary: String = "",
    /** 电池保护板（极空）的只读读数，展示在「电池与充电」分组里。 */
    pack: io.github.lswlc33.zeehocoui.platform.DeviceExternalPack = io.github.lswlc33.zeehocoui.platform.DeviceExternalPack(),
    /** 计量模块（电池e管家）的只读读数，与保护板分开一槽、分开一组。 */
    meter: io.github.lswlc33.zeehocoui.platform.DeviceExternalPack = io.github.lswlc33.zeehocoui.platform.DeviceExternalPack(),
    /** 充电器（贝瓦云充）的只读读数：实时电压/电流/功率。 */
    charger: io.github.lswlc33.zeehocoui.platform.DeviceExternalPack = io.github.lswlc33.zeehocoui.platform.DeviceExternalPack(),
    /** 「电池与充电」里的保护板入口：切到该槽位并打开外设页配对/连接。 */
    onOpenPack: () -> Unit = {},
    /** 「电池与充电」里的计量模块入口：切到该槽位并打开外设页配对/连接。 */
    onOpenMeter: () -> Unit = {},
    /** 「电池与充电」里的充电器入口：切到充电器槽位并打开外设页。 */
    onOpenCharger: () -> Unit = {},
) {
    // Save a primitive value on both platforms; changing the captured vehicle resets expansion.
    var expandedCsv by rememberSaveable(stateKey) { mutableStateOf("") }
    var browsing by remember(stateKey) { mutableStateOf<ResolvedVehicleEntry?>(null) }
    var browseOpen by remember(stateKey) { mutableStateOf(false) }
    var unavailable by remember(stateKey) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var highlightedId by remember(stateKey) { mutableStateOf<String?>(null) }
    val flashAlpha = remember(stateKey) { Animatable(0f) }
    val rowTopById = remember(stateKey) { mutableMapOf<String, Float>() }
    val windowHeightPx = LocalWindowInfo.current.containerSize.height.toFloat().coerceAtLeast(1f)
    val highlightColor = searchFocusHighlightColor()
    val latestModel by rememberUpdatedState(model)
    val latestLeadingCount by rememberUpdatedState(leadingItemCount)
    val latestContentReady by rememberUpdatedState(searchContentVisible && !searchResultsVisible)
    val latestOnHandled by rememberUpdatedState(onSearchFocusHandled)
    fun browse(row: ResolvedVehicleEntry) { browsing = row; browseOpen = true }
    @Composable fun rowContent(row: ResolvedVehicleEntry) {
        if (!platformRow(row)) VehicleSettingsRow(row, text, writingKeys,
            onOffer = { spec, value -> if (readOnly || !row.canEdit) unavailable = true else onOffer(spec, value) },
            onEdit = { spec -> if (readOnly || !row.canOpen) browse(row) else onEdit(spec) }, onOpen = onOpen,
            browseOnly = readOnly || !row.canOpen, onBrowse = { browse(row) })
    }
    val sharedOverlays: @Composable () -> Unit = {
        val row = browsing
        val spec = row?.setting?.spec
        if (row?.definition?.kind == VehicleEntryKind.LocalSetting || spec?.bodyKind == "tire_band" || spec?.bodyKind == "batteryInfo") {
            VehicleSettingsReadOnlyEntrySheet(show = browseOpen, row = row, text = text,
                onDismiss = { browseOpen = false }, onUnavailable = { unavailable = true }, onOpen = onOpen)
        } else VehicleSettingEditor(show = browseOpen, spec = spec, current = row?.setting?.raw.orEmpty(), busy = false,
            onDismiss = { browseOpen = false }, onSelect = { _, _ -> unavailable = true },
            onDismissFinished = { if (!browseOpen) browsing = null }, text = text, readOnly = true)
        CouiOverlayDialog(show = unavailable, title = text(VehicleSettingsText.csd_read_only, emptyList()),
            summary = text(VehicleSettingsText.cv_not_available, emptyList()), onDismissRequest = { unavailable = false }) {
            DialogButtonBar(negative = DialogButtonBarAction(text(VehicleSettingsText.cv_cancel, emptyList()),
                onClick = { unavailable = false }),
                positive = DialogButtonBarAction(text(VehicleSettingsText.cv_confirm, emptyList()),
                recommended = true, onClick = { unavailable = false }))
        }
    }
    LaunchedEffect(searchFocus, searchFocusNonce) {
        val target = searchFocus ?: return@LaunchedEffect
        // Wait until the search overlay finishes dismissing and the page LazyColumn is mounted.
        snapshotFlow { latestContentReady }.first { it }
        repeat(2) { withFrameNanos { } }
        val currentModel = latestModel
        val groups = currentModel.groups.entries.toList()
        val groupIndex = groups.indexOfFirst { (_, rows) -> rows.any { it.definition.id == target } }
        val independentIndex = currentModel.independent.indexOfFirst { it.definition.id == target }
        if (groupIndex < 0 && independentIndex < 0) {
            latestOnHandled()
            return@LaunchedEffect
        }
        val group = groups.getOrNull(groupIndex)?.key
        val expandedNow = expandedCsv.split(',').filter(String::isNotBlank)
        val needsExpand = group != null && group.name !in expandedNow
        if (needsExpand && group != null) {
            expandedCsv = (expandedNow + group.name).distinct().joinToString(",")
        }
        repeat(2) { withFrameNanos { } }
        val itemIndex = latestLeadingCount + if (groupIndex >= 0) groupIndex else groups.size + independentIndex
        val viewportHeight = listState.layoutInfo.viewportSize.height.takeIf { it > 0 } ?: windowHeightPx.roundToInt()
        listState.animateScrollToItem(itemIndex, -(viewportHeight * 0.20f).roundToInt())
        if (needsExpand) {
            // COUI ExpandableGroupContent expand animation is 400ms.
            delay(420)
        }
        repeat(2) { withFrameNanos { } }
        // Fine-tune scroll so the specific target row lands in the upper-middle third of the screen.
        rowTopById[target]?.let { rowTop ->
            val desiredTop = windowHeightPx * 0.30f
            val delta = rowTop - desiredTop
            if (abs(delta) > 24f) {
                listState.animateScrollBy(delta)
                withFrameNanos { }
            }
        }
        highlightedId = target
        playSearchFocusFlash(flashAlpha)
        highlightedId = null
        latestOnHandled()
    }
    // 个人定制：「骑行偏好」不再摆原车机的开关，只留一个控制器入口；
    // 监控与参数表都在控制器专属页里，避免和电池/充电的设置混在同一张卡。
    val tuningCard: LazyListScope.() -> Unit = {
        item("group-" + VehicleGroup.Ride.name) {
            val title = text(VehicleGroup.Ride.title, emptyList())
            MediaHomeSurfaceCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                cornerRadius = 18.dp, insideMargin = PaddingValues(0.dp)) {
                CardListGroup {
                    item("controller-entry") { BasicComponent(
                        title = "控制器（甲胄 DMX）",
                        summary = controllerSummary.ifBlank { "点进去看实时数据、改控制器参数" },
                        onClick = onOpenController,
                    ) }
                }
            }
        }
    }
    val list: LazyListScope.() -> Unit = {
        before()
        var rideRendered = false
        var batteryRendered = false
        model.groups.forEach { (group, rows) ->
            if (group == VehicleGroup.Ride) { tuningCard(); rideRendered = true; return@forEach }
            // 分组已经渲染过就不要再补一张同名卡片，否则 LazyColumn 的 key 会重复。
            if (group == VehicleGroup.Battery) batteryRendered = true
            item("group-" + group.name) {
                val open = group.name in expandedCsv.split(',')
                val toggle = {
                    val names = expandedCsv.split(',').filter(String::isNotBlank).toMutableSet()
                    if (!names.add(group.name)) names.remove(group.name)
                    expandedCsv = names.joinToString(",")
                }
                MediaHomeSurfaceCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                    cornerRadius = 18.dp, insideMargin = PaddingValues(0.dp)) {
                    Column {
                        val title = text(group.title, emptyList())
                        val count = rows.size.takeUnless { loading }
                        if (groupHeader != null) groupHeader(group, title, count, open, toggle)
                        else VehicleSettingsGroupHeader(title, count, open, groupIcon(group), toggle)
                        ExpandableGroupContent(expanded = open) {
                            CardListGroup {
                                if (group == VehicleGroup.Battery) {
                                    item("pack-entry") { BasicComponent(
                                        title = "电池保护板",
                                        summary = when {
                                            pack.available && pack.connected -> "已连接，点进去看读数"
                                            pack.available -> "已配对，当前未连接；点进去连接"
                                            else -> "还没配对；点进去搜索并连接"
                                        },
                                        onClick = onOpenPack,
                                    ) }
                                    item("meter-entry") { BasicComponent(
                                        title = "电池计量模块（电池e管家）",
                                        summary = when {
                                            meter.available && meter.connected -> "已连接，点进去看读数"
                                            meter.available -> "已配对，当前未连接；点进去连接"
                                            else -> "还没配对；点进去搜索并连接"
                                        },
                                        onClick = onOpenMeter,
                                    ) }
                                    item("charger-entry") { BasicComponent(
                                        title = "充电器（贝瓦云充）",
                                        summary = when {
                                            charger.available && charger.connected -> "已连接，点进去看实时电压、电流"
                                            charger.available -> "已配对，当前未连接；点进去连接"
                                            else -> "还没配对；点进去搜索并连接"
                                        },
                                        onClick = onOpenCharger,
                                    ) }
                                }
                                rows.forEach { row -> item(key = row.definition.id) {
                                    Box(Modifier.fillMaxWidth()
                                        .onGloballyPositioned { coords -> rowTopById[row.definition.id] = coords.positionInRoot().y }
                                        .searchFocusFlashOverlay(if (highlightedId == row.definition.id) flashAlpha.value else 0f, highlightColor, 12.dp)) {
                                        rowContent(row)
                                    }
                                } }
                            }
                        }
                    }
                }
            }
        }
        // 原骑行偏好的行全部被裁掉时分组会整体消失，这里保证控制器参数表仍然出现。
        if (!rideRendered) tuningCard()
        // 「电池与充电」只剩低电量提醒一条时分组可能整个不出现，保护板读数仍要有地方放。
        if (!batteryRendered) {
            item("group-" + VehicleGroup.Battery.name) {
                val open = VehicleGroup.Battery.name in expandedCsv.split(',')
                val toggle = {
                    val names = expandedCsv.split(',').filter(String::isNotBlank).toMutableSet()
                    if (!names.add(VehicleGroup.Battery.name)) names.remove(VehicleGroup.Battery.name)
                    expandedCsv = names.joinToString(",")
                }
                val title = text(VehicleGroup.Battery.title, emptyList())
                val count = (pack.rows.size + meter.rows.size + charger.rows.size).takeIf { it > 0 }
                MediaHomeSurfaceCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                    cornerRadius = 18.dp, insideMargin = PaddingValues(0.dp)) {
                    Column {
                        if (groupHeader != null) groupHeader(VehicleGroup.Battery, title, count, open, toggle)
                        else VehicleSettingsGroupHeader(title, count, open, groupIcon(VehicleGroup.Battery), toggle)
                        ExpandableGroupContent(expanded = open) { CardListGroup {
                            item("pack-entry") { BasicComponent(
                                title = "电池保护板",
                                summary = when {
                                    pack.available && pack.connected -> "已连接，点进去看读数"
                                    pack.available -> "已配对，当前未连接；点进去连接"
                                    else -> "还没配对；点进去搜索并连接"
                                },
                                onClick = onOpenPack,
                            ) }
                            item("meter-entry") { BasicComponent(
                                title = "电池计量模块（电池e管家）",
                                summary = when {
                                    meter.available && meter.connected -> "已连接，点进去看读数"
                                    meter.available -> "已配对，当前未连接；点进去连接"
                                    else -> "还没配对；点进去搜索并连接"
                                },
                                onClick = onOpenMeter,
                            ) }
                            item("charger-entry") { BasicComponent(
                                title = "充电器（贝瓦云充）",
                                summary = when {
                                    charger.available && charger.connected -> "已连接，点进去看实时电压、电流"
                                    charger.available -> "已配对，当前未连接；点进去连接"
                                    else -> "还没配对；点进去搜索并连接"
                                },
                                onClick = onOpenCharger,
                            ) }
                            if (false) {
                                if (pack.rows.isEmpty()) item("pack-hint") {
                                    BasicComponent(title = "保护板数据", summary = pack.message.ifBlank { "还没有读取到保护板数据" }, enabled = false)
                                } else {
                                    pack.rows.forEach { packRow -> item("pack-" + packRow.title) {
                                        BasicComponent(title = packRow.title, summary = packRow.value, enabled = pack.connected)
                                    } }
                                    if (!pack.connected) item("pack-hint") {
                                        BasicComponent(title = "保护板未连接", summary = pack.message, enabled = false)
                                    }
                                }
                            }
                            if (meter.available) {
                                if (meter.rows.isEmpty()) item("meter-hint") {
                                    BasicComponent(title = "计量模块数据", summary = meter.message.ifBlank { "还没有读取到计量模块数据" }, enabled = false)
                                } else {
                                    meter.rows.forEach { meterRow -> item("meter-" + meterRow.title) {
                                        BasicComponent(title = meterRow.title, summary = meterRow.value, enabled = meter.connected)
                                    } }
                                    if (!meter.connected) item("meter-hint") {
                                        BasicComponent(title = "计量模块未连接", summary = meter.message, enabled = false)
                                    }
                                }
                            }
                        } }
                    }
                }
            }
        }
        model.independent.forEach { row -> item(row.definition.id) {
            MediaHomeSurfaceCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                CardListGroup { item { Box(Modifier.fillMaxWidth()
                    .onGloballyPositioned { coords -> rowTopById[row.definition.id] = coords.positionInRoot().y }
                    .searchFocusFlashOverlay(if (highlightedId == row.definition.id) flashAlpha.value else 0f, highlightColor, 12.dp)) {
                    rowContent(row)
                } } }
            }
        } }
    }
    val host: @Composable (LazyListScope.() -> Unit, @Composable () -> Unit, androidx.compose.foundation.lazy.LazyListState) -> Unit = pageHost ?: { rows, overlays, state ->
        CouiPage(title = text(VehicleSettingsText.cv_title, emptyList()), modifier = modifier,
            onBack = onBack, bottomBar = bottomBar, overlays = overlays, listState = state, content = rows)
    }
    host(list, sharedOverlays, listState)
}
internal fun optionalVehicleSettingsSummary(summary: String?): String? =
    summary?.takeIf(String::isNotBlank)

@Composable
fun VehicleSettingsRow(
    row: ResolvedVehicleEntry,
    text: (Int, List<Any>) -> String,
    writingKeys: Set<String>,
    onOffer: (VehicleSetting, String) -> Unit,
    onEdit: (VehicleSetting) -> Unit,
    onOpen: (String) -> Unit,
    browseOnly: Boolean = false,
    onBrowse: () -> Unit = {},
) {
    fun string(id: Int, vararg args: Any) = text(id, args.toList())
    val setting = row.setting
    val title = string(row.definition.title)
    if (setting == null) {
        if (row.definition.kind == VehicleEntryKind.LocalSetting) {
            ArrowPreference(title = title, onClick = onBrowse)
            return
        }
        val hint = optionalVehicleSettingsSummary(vehicleEntryHint(row.definition.id)?.let { string(it) })
        val open = { if (row.canOpen) row.definition.destination?.let(onOpen) ?: onBrowse() }
        if (row.definition.id in vehicleEntryBetaIds) {
            VehicleBetaEntry(title, null, row.enabled, text, open, infoHint = hint)
        } else if (hint != null) {
            BasicComponent(
                content = {
                    Column(modifier = Modifier.fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(title, style = COUITheme.textStyles.bodyL, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Spacer(Modifier.width(6.dp))
                            CouiInfoTooltip(title, hint)
                        }
                    }
                },
                endIcon = { Icon(io.github.suqi8.coui.kmp.icon.COUIIcons.ChevronForward, null, Modifier.size(18.dp)) },
                enabled = true,
                onClick = open,
            )
        } else ArrowPreference(title = title, enabled = true, onClick = open)
        return
    }
    val spec = setting.spec
    val raw = setting.raw
    val summary = settingDescriptor(spec, raw, setting.issue, setting.explanation, text)
    when {
        row.definition.destination != null -> ArrowPreference(title = title, summary = summary,
            enabled = row.canOpen, onClick = { if (row.canOpen) row.definition.destination?.let(onOpen) })
        row.definition.kind == VehicleEntryKind.LocalSetting || spec.bodyKind == "tire_band" || spec.bodyKind == "batteryInfo" ->
            ArrowPreference(title = title, summary = summary, enabled = row.canOpen, onClick = { if (row.canOpen) onBrowse() })
        spec.noState || spec.bodyKind.startsWith("speed:") || spec.control == VehicleControl.Palette || spec.bodyKind == "button_test" ->
            ArrowPreference(title = title, summary = summary, enabled = true, onClick = { onEdit(spec) })
        spec.noWrite || spec.control == VehicleControl.Value -> BasicComponent(title = title, summary = summary, enabled = setting.supported)
        spec.control == VehicleControl.Switch -> SwitchLoadingPreference(checked = raw == "1",
            title = title, summary = summary, enabled = row.canEdit || browseOnly, isLoading = spec.rowKey in writingKeys,
            onCheckedChange = { onOffer(spec, if (it) "1" else "0") })
        spec.control == VehicleControl.Choice -> {
            val known = spec.options.indexOfFirst { it.first == raw }
            val offset = if (known < 0) 1 else 0
            val options = (if (offset == 1) listOf(string(VehicleSettingsText.cvp_choose_value)) else emptyList()) +
                spec.options.map { optionLabel(spec, it.first, text) }
            OverlayDropdownPreference(items = options, selectedIndex = if (known < 0) 0 else known,
                title = title, summary = summary, enabled = row.canOpen || browseOnly,
                onSelectedIndexChange = { spec.options.getOrNull(it - offset)?.let { option -> onOffer(spec, option.first) } })
        }
        spec.control == VehicleControl.Slider -> {
            val power = spec.bodyKind == "chargePower"
            val current = if (power) spec.options.indexOfFirst { it.first == raw }.takeIf { it >= 0 }?.toFloat() else raw.toFloatOrNull()
            var editing by remember(spec.rowKey) { mutableStateOf(false) }
            var draft by remember(spec.rowKey) { mutableStateOf(current ?: spec.range.start) }
            LaunchedEffect(current, spec.options, editing) { if (!editing) draft = current ?: spec.range.start }
            if (current == null || current !in spec.range) BasicComponent(title = title, summary = summary, enabled = false)
            else SliderPreference(value = draft, onValueChange = { editing = true; draft = it }, title = title, summary = summary,
                valueText = if (power) spec.options.getOrNull(draft.roundToInt())?.first?.let { settingValueLabel(spec,it,text) }.orEmpty() else "${draft.roundToInt()}%",
                enabled = row.canOpen || browseOnly, valueRange = spec.range, steps = spec.steps, onValueChangeFinished = {
                    val value = if (power) CouiVehicleSettingPolicy.chargePowerWriteValue(draft.roundToInt(),spec.options.mapNotNull { it.first.toIntOrNull() })
                        else { val step = if (spec.key == "soundEffectSetting.soundSize") 10 else 5; ((draft/step).roundToInt()*step).toString() }
                    if (value != null && value != raw) onOffer(spec,value)
                    editing = false
                    draft = current
                })
        }
    }
}

/** 参数值统一两位以内：整数不带小数点，其余最多两位。 */
private fun tuningValueText(value: Double, unit: String): String {
    val number = if (value % 1.0 == 0.0) value.toLong().toString() else ((value * 100).roundToInt() / 100.0).toString()
    return if (unit.isBlank()) number else "$number $unit"
}

/** 甲胄控制器的一行参数：位型给开关，数值型给滑杆，读不到值只显示占位。 */
@Composable
private fun VehicleTuningRow(
    param: io.github.lswlc33.zeehocoui.platform.DeviceExternalTuningParam,
    enabled: Boolean,
    onWrite: (Int, Double) -> Unit,
) {
    val title = param.name.ifBlank { "#" + param.id }
    val value = param.value
    when {
        value == null -> BasicComponent(title = title, summary = if (enabled) "读取中" else "—", enabled = false)
        param.isSwitch -> SwitchLoadingPreference(checked = value != 0.0, title = title,
            summary = if (value != 0.0) "开" else "关", enabled = enabled, isLoading = false,
            onCheckedChange = { onWrite(param.id, if (it) 1.0 else 0.0) })
        param.max > param.min -> {
            var draft by remember(param.id, value) { mutableStateOf(value.toFloat()) }
            SliderPreference(value = draft, onValueChange = { draft = it }, title = title,
                summary = tuningValueText(draft.toDouble(), param.unit),
                valueText = tuningValueText(draft.toDouble(), param.unit),
                enabled = enabled, valueRange = param.min.toFloat()..param.max.toFloat(), steps = 0,
                onValueChangeFinished = {
                    if (draft.toDouble() != value) onWrite(param.id, draft.toDouble())
                    draft = value.toFloat()
                })
        }
        else -> BasicComponent(title = title, summary = tuningValueText(value, param.unit), enabled = false)
    }
}
