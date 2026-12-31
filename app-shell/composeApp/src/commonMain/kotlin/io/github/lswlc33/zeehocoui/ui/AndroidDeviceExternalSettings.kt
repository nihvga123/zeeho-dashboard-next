package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.Copy
import io.github.suqi8.coui.kmp.icon.extended.Help
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.popup.OverlayDropdownPopup
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/**
 * 外设模块的「设置」整屏页（控制器参数分组 / 计量模块 SOC 校准 / 充电器六项）。
 * 由模块页内的本地状态切入，不新增路由；控制器参数组再往下也是同一份本地状态。
 */
@Composable
internal fun AndroidDeviceExternalSettingsPage(
    module: AndroidDeviceExternalMode,
    groupIndex: Int?,
    onBack: () -> Unit,
    modifier: Modifier,
    snapshot: AndroidDeviceExternalSnapshot,
    onOpenGroup: (Int) -> Unit,
    listState: LazyListState,
) {
    val feedback = rememberDevicePageFeedback()
    // 进设置页先保证槽位与本页一致，读数与写入才落在同一台设备上（与模块页同一套规则）。
    LaunchedEffect(module, snapshot.vehicleAvailable, snapshot.slot) {
        if (snapshot.vehicleAvailable && snapshot.slot != module.key) {
            feedback.host(DeviceHostAction.ExternalSelectSlot, mapOf("slot" to module.key))
        }
    }
    // 未连接时静默重连一次，不弹窗：设置页拿不到数据时用户唯一能做的就是重连。
    LaunchedEffect(module) {
        // RECONNECTING 表示自动重连已经在进行；此时再点一次重试只会打断它。
        val connected = snapshot.connection in setOf("CONNECTED", "WAITING_DATA", "SUBSCRIBING", "DISCOVERING", "CONNECTING", "RECONNECTING")
        if (snapshot.remembered != null && !connected) feedback.host(DeviceHostAction.ExternalRetry, emptyMap())
    }
    when (module) {
        AndroidDeviceExternalMode.CONTROLLER ->
            if (groupIndex == null) AndroidExternalControllerSettingsPage(onBack, modifier, snapshot, onOpenGroup, feedback, listState)
            else AndroidExternalControllerGroupPage(groupIndex, onBack, modifier, feedback)
        AndroidDeviceExternalMode.METER -> AndroidExternalMeterSettingsPage(onBack, modifier, snapshot, feedback)
        else -> AndroidExternalChargerSettingsPage(onBack, modifier, snapshot, feedback)
    }
}

/** 参数表里属于「改了可能让车不能正常跑」的组，保存前要多确认一次。 */
private val AndroidExternalHighRiskGroups = setOf("电机参数", "电压参数", "电流参数")

/** 控制器参数的一次写入记录：组名 + 每项（参数、写入前的旧值），只留最近一次供撤销。 */
private data class AndroidExternalTuningWriteLog(
    val group: String,
    val entries: List<Pair<DeviceExternalTuningParam, Double>>,
)

/** 控制器参数的暂存区：组内改动先落这里，点「保存修改」才真正写设备。 */
private object AndroidExternalTuningDraft {
    val staged = mutableStateMapOf<Int, Double>()
    /** 最近一次保存失败的项：行内标「未生效/未确认」，草稿保留，等待用户自己决定是否重试。 */
    val failures = mutableStateMapOf<Int, String>()
    /** 已进入保存流程的项。保存中掉线时，重连后必须保留这些草稿和“未确认”标记。 */
    val protectedIds = mutableSetOf<Int>()
    /** 行内数值框当前正处于非法/超范围输入；有这类输入时不允许拿旧的暂存值去保存。 */
    val invalidInputs = mutableSetOf<Int>()
    var lastWrite by mutableStateOf<AndroidExternalTuningWriteLog?>(null)
    /** 草稿是在哪一次「连接 epoch」里改的；连上后 epoch 增加，旧 epoch 的离线草稿自动作废。 */
    var draftEpoch by mutableIntStateOf(-1)

    /** 暂存一项；改回原值时把暂存删掉，避免「保存 0 项」还亮着。 */
    fun stage(param: DeviceExternalTuningParam, value: Double) {
        // 重新改这一项时，上一次的失败提示先撤掉；下次保存再按新结果标。
        failures.remove(param.id)
        protectedIds.remove(param.id)
        draftEpoch = DeviceExternalTuning.state.value.connectEpoch
        if (param.value != null && param.value == value) staged.remove(param.id) else staged[param.id] = value
    }

    /** 清空所有未保存草稿和失败标记；返回之前是否有草稿。 */
    fun clear(): Boolean {
        val had = staged.isNotEmpty()
        staged.clear()
        failures.clear()
        protectedIds.clear()
        return had
    }

    /** 重连时只清真正离线阶段的草稿；保存中断的项保留，等待用户自己确认重试。 */
    fun clearOfflineDrafts(): Boolean {
        val stagedKeys = staged.keys.filter { it !in protectedIds }
        val failureKeys = failures.keys.filter { it !in protectedIds }
        val had = stagedKeys.isNotEmpty()
        stagedKeys.forEach { staged.remove(it) }
        failureKeys.forEach { failures.remove(it) }
        return had
    }
}

/** 逐项写设备的执行器：写入中禁用控件并报进度；每项都要等控制器 165 回包确认，超时算失败。 */
private class AndroidExternalTuningWriter(
    private val scope: CoroutineScope,
    private val feedback: DevicePageFeedback,
) {
    var saving by mutableStateOf(false)
        private set
    var done by mutableIntStateOf(0)
        private set
    var total by mutableIntStateOf(0)
        private set

    /**
     * 逐项写入，每一项单独等 165 回执。单项失败不会中断后面的项：
     * 成功的项清掉草稿，失败的项保留草稿并在行内标原因；最后回调成功的项供上层记录撤销。
     */
    fun write(
        entries: List<Pair<DeviceExternalTuningParam, Double>>,
        onFinished: (List<Pair<DeviceExternalTuningParam, Double>>) -> Unit,
    ) {
        if (saving || entries.isEmpty()) return
        // 关键：这里看控制器是否真的连着，不看页面在不在前台。
        // 未连接时只提示，不写设备、也不清掉已经暂存的草稿。
        if (!DeviceExternalTuning.state.value.connected) {
            scope.launch { feedback.snackbar.showSnackbar("请先连接控制器") }
            return
        }
        // 刚连上时页面会先显示上一次的表；此时当前会话还没把 162/163/参数表读完，
        // 直接写会被桥接层拒绝，误报成“设备未接受这条写入”。明确提示稍候，不用假失败。
        if (!DeviceExternalTuning.state.value.ready) {
            scope.launch { feedback.snackbar.showSnackbar("正在读取控制器参数，请稍候") }
            return
        }
        saving = true
        done = 0
        total = entries.size
        val staged = AndroidExternalTuningDraft.staged
        val failures = AndroidExternalTuningDraft.failures
        entries.forEach {
            failures.remove(it.first.id)
            // 从保存开始就保护这些草稿：即使掉线和重连发生在等回包期间，也不能被“离线草稿”清理掉。
            AndroidExternalTuningDraft.protectedIds.add(it.first.id)
        }
        // 这次保存只属于当前连接。即使自动重连在 3.5 秒回执超时前完成，也绝不自动续写剩余项。
        val saveEpoch = DeviceExternalTuning.state.value.connectEpoch
        scope.launch {
            val successes = ArrayList<Pair<DeviceExternalTuningParam, Double>>()
            val failed = ArrayList<Pair<DeviceExternalTuningParam, String>>()
            val unconfirmed = ArrayList<Pair<DeviceExternalTuningParam, String>>()
            var index = 0
            while (index < entries.size) {
                val (param, value) = entries[index]
                if (!DeviceExternalTuning.state.value.connected || DeviceExternalTuning.state.value.connectEpoch != saveEpoch) {
                    // 中途断连（含已自动重连）：后面的项全部保留草稿，标未确认；本次保存到此终止。
                    for (j in index until entries.size) {
                        val p = entries[j].first
                        failures[p.id] = "未确认：连接中断，未重发"
                        unconfirmed.add(p to "连接中断，未重发")
                    }
                    break
                }
                val invalid = when {
                    !param.writable -> "设备不允许修改"
                    !param.isSwitch && param.options.isEmpty() && (value < param.min || value > param.max) ->
                        "超出范围 " + androidTuningText(param.min, param.unit) + " ~ " + androidTuningText(param.max, param.unit)
                    else -> null
                }
                if (invalid != null) {
                    failures[param.id] = "未生效：$invalid"
                    failed.add(param to invalid)
                    done = ++index
                    continue
                }
                // 先记下回包序号：只有序号往前走，才说明控制器真的回了这条 165。
                val before = DeviceExternalTuning.state.value.writeSeq
                if (!DeviceExternalTuning.write(param.id, value)) {
                    val why = if (DeviceExternalTuning.state.value.connected) "未发出" else "连接中断，未重发"
                    failures[param.id] = "未确认：$why"
                    unconfirmed.add(param to why)
                    done = ++index
                    continue
                }
                // writeOk 三态：true=成功，false=设备明确拒绝，null=这次没有等到明确回执。
                var reported = false
                val ok = withTimeoutOrNull(3_500) {
                    val result = DeviceExternalTuning.state.first { it.writeSeq > before }.writeOk
                    reported = true
                    result
                }
                if (ok == true) {
                    successes.add(param to value)
                    staged.remove(param.id)
                    failures.remove(param.id)
                    AndroidExternalTuningDraft.protectedIds.remove(param.id)
                } else {
                    val why = when {
                        ok == false -> "设备拒绝"
                        reported -> "未收到设备确认，未重发"
                        else -> "回执超时，未重发"
                    }
                    failures[param.id] = if (ok == false) "未生效：$why" else "未确认：$why"
                    if (ok == false) failed.add(param to why) else unconfirmed.add(param to why)
                }
                done = ++index
                // 外设写队列每槽最多积压 8 帧，逐帧留间隔，免得中间的项被丢掉。
                delay(180)
            }
            saving = false
            if (failed.isEmpty() && unconfirmed.isEmpty() && successes.size == entries.size) {
                feedback.snackbar.showSnackbar("已生效")
            } else {
                fun groupText(items: List<Pair<DeviceExternalTuningParam, String>>, label: String): String {
                    if (items.isEmpty()) return ""
                    return if (items.size == 1) {
                        "1 项$label：${items[0].first.name}（${items[0].second}）"
                    } else {
                        "${items.size} 项$label：" + items.take(3).joinToString("、") { it.first.name } +
                            if (items.size > 3) " 等" else ""
                    }
                }
                val parts = ArrayList<String>()
                if (successes.isNotEmpty()) parts.add("已生效 ${successes.size} 项")
                groupText(failed, "未生效").takeIf { it.isNotEmpty() }?.let { parts.add(it) }
                groupText(unconfirmed, "未确认").takeIf { it.isNotEmpty() }?.let { parts.add(it) }
                feedback.snackbar.showSnackbar(parts.joinToString("，"))
            }
            onFinished(successes)
        }
    }
}

/** 控制器参数页唯一的一行状态文案：未连接 / 读取中 / 已同步，一屏只出现一次。 */
private fun androidExternalTuningStatus(tuning: DeviceExternalTuningFeed): String = when {
    !tuning.available -> tuning.message.ifBlank { "未配对控制器" }
    !tuning.connected -> "未连接 · 可先调，连接后草稿清空"
    tuning.readTotal <= 0 -> if (tuning.ready) "已连接 · 参数表未匹配" else tuning.message.ifBlank { "已连接 · 正在读取参数" }
    // 重连时界面保留上一轮 135 项值；握手/参数规格阶段显示“正在刷新”，不把读数清空重走倒计时。
    !tuning.ready && tuning.readCount > 0 -> "已连接 · 正在刷新"
    tuning.readCount >= tuning.readTotal -> "已连接 · 已同步"
    else -> "已连接 · 正在读取 ${tuning.readCount}/${tuning.readTotal}"
}

/** 参数的寄存器编号：界面键是「id 左移 5 位 + 位号」，还原后就是 0x0095 这种位号。 */
internal fun androidExternalTuningRegister(param: DeviceExternalTuningParam): String {
    val register = (param.id ushr 5) and 0xFFFF
    return "0x" + register.toString(16).uppercase().padStart(4, '0')
}

/** 二级页搜索：中文名、组名与编号（支持 0x0095 / 0095 / 95 三种写法）都能模糊命中。 */
internal fun androidExternalTuningHits(params: List<DeviceExternalTuningParam>, query: String): List<DeviceExternalTuningParam> {
    val keyword = query.trim()
    if (keyword.isEmpty()) return emptyList()
    val hex = keyword.removePrefix("0x").removePrefix("0X")
    return params.filter { param ->
        param.name.contains(keyword, ignoreCase = true) || param.group.contains(keyword, ignoreCase = true) ||
            (hex.isNotEmpty() && androidExternalTuningRegister(param).contains(hex, ignoreCase = true))
    }
}

/** 复制用的整表文本：组 / 名称 / 编号 / 当前值，一行一项。 */
internal fun androidExternalTuningClipboard(params: List<DeviceExternalTuningParam>): String =
    params.joinToString("\n") { param ->
        val value = param.value?.let { androidTuningText(it, param.unit) } ?: "—"
        listOf(
            param.group.ifBlank { "其他" },
            param.name.ifBlank { androidExternalTuningRegister(param) },
            androidExternalTuningRegister(param),
            value,
        ).joinToString(" / ")
    }

/** 滑块值统一留两位小数，避免 0.30000000000000004 这种值被写进设备。 */
private fun androidExternalTuningRound(value: Double): Double = (value * 100).roundToInt() / 100.0

/** 外设写入结果码 → 一句人话；只有明确成功才说成功，其余都如实说明。 */
internal fun androidExternalWriteNotice(code: String): String = when (code) {
    "", "EXTERNAL_WRITE_OK" -> "写入成功"
    "EXTERNAL_WRITE_SENT" -> "已发送（设备没有回执可核对）"
    "EXTERNAL_WRITE_NO_RESPONSE" -> "设备无响应"
    "EXTERNAL_WRITE_REJECTED" -> "设备拒绝了这个设置"
    "DEVICE_NOT_CONNECTED" -> "设备未连接，没有发出"
    "DEVICE_BUSY" -> "设备忙，稍后再试"
    "HOST_REQUIRED" -> "页面已关闭，没有发出"
    else -> "写入失败（$code）"
}


// region 控制器

@Composable
private fun AndroidExternalControllerSettingsPage(
    onBack: () -> Unit,
    modifier: Modifier,
    snapshot: AndroidDeviceExternalSnapshot,
    onOpenGroup: (Int) -> Unit,
    feedback: DevicePageFeedback,
    listState: LazyListState,
) {
    val tuning by DeviceExternalTuning.state.collectAsState()
    val host = deviceHostSnapshot()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val writer = remember(scope, feedback) { AndroidExternalTuningWriter(scope, feedback) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val searchState = rememberTopAppBarSearchState(active = searching)
    var confirming by remember { mutableStateOf(false) }
    var showingHelp by remember { mutableStateOf<DeviceExternalTuningParam?>(null) }
    var showingLog by remember { mutableStateOf(false) }
    var showingDiagnosis by remember { mutableStateOf(false) }
    // 诊断页是独立整页：手机上直接看收发原文并复制，不需要连电脑。
    if (showingLog) {
        AndroidExternalBleLogPage(onBack = { showingLog = false })
        return
    }
    if (showingDiagnosis) {
        AndroidExternalTuningDiagnosisPage(diagnosis = tuning.diagnosis, onBack = { showingDiagnosis = false })
        return
    }
    // 分组顺序即参数表顺序，不按名字重排；表里没有的组只留一个「其他」；出厂/重启挪到最后。
    val groups = remember(tuning.params) { androidExternalOrderedGroups(tuning.params) }
    val staged = AndroidExternalTuningDraft.staged
    val failures = AndroidExternalTuningDraft.failures
    val pending = tuning.params.mapNotNull { param -> staged[param.id]?.takeIf { it != param.value }?.let { value -> param to value } }
    // 可编辑只看页面在前台、没在保存；是否连接只决定保存时能不能写设备。
    val editable = host.foreground && !writer.saving
    fun post(text: String) { scope.launch { feedback.snackbar.showSnackbar(text) } }
    // 连上的一刻清掉连接前的离线草稿；保存过程中因掉线留下的草稿受保护，重连后保留并标未确认。
    LaunchedEffect(tuning.connected, tuning.connectEpoch) {
        if (tuning.connected && AndroidExternalTuningDraft.draftEpoch < tuning.connectEpoch) {
            val had = AndroidExternalTuningDraft.clearOfflineDrafts()
            AndroidExternalTuningDraft.draftEpoch = tuning.connectEpoch
            if (had) feedback.snackbar.showSnackbar("已连接，离线草稿已清空")
        }
    }
    val status = androidExternalTuningStatus(tuning)

    CouiPage(
        title = "控制器设置",
        subtitle = status,
        onBack = onBack,
        modifier = modifier,
        listState = listState,
        wide = isWideWindow(),
        snackbarHostState = feedback.snackbar,
        topBarSearchState = searchState,
        topBarBottomContent = {
            TopAppBarSearchBar(query = query, onQueryChange = { query = it }, expanded = searching,
                onExpandedChange = { searching = it; if (!it) query = "" },
                cancelText = "取消", label = "搜参数名或编号，如 0x0095")
        },
        actions = {
            IconButton(onClick = {
                if (tuning.params.isEmpty()) {
                    post("还没有读到控制器参数")
                } else {
                    clipboard.setText(AnnotatedString(androidExternalTuningClipboard(tuning.params)))
                    post("已复制 ${tuning.params.size} 项参数")
                }
            }) { Icon(COUIIcons.Copy, "复制参数表") }
        },
        searchResults = {
            val hits = androidExternalTuningHits(tuning.params, query)
            item("hits_head") {
                Text(if (hits.isEmpty()) "没有匹配的参数" else "匹配 ${hits.size} 项，点右侧数值直接改",
                    Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 12.dp),
                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            }
            if (hits.isNotEmpty()) item("hits") {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup {
                    hits.forEach { param ->
                        item {
                            key(param.id) {
                                AndroidExternalTuningParamRow(param = param, editable = editable, saving = writer.saving,
                                    staged = staged[param.id], failure = failures[param.id], showGroup = true,
                                    onStage = { AndroidExternalTuningDraft.stage(param, it) },
                                    onShowHelp = { showingHelp = param })
                            }
                        }
                    }
                } }
            }
        },
        bottomBar = {
            if (pending.isNotEmpty()) AndroidExternalTuningSaveBar(
                saving = writer.saving, done = writer.done, total = writer.total,
                enabled = editable,
                label = if (pending.map { it.first.group }.distinct().size > 1) "保存修改（${pending.size} 项·多组）" else "保存修改（${pending.size} 项）",
                canUndo = true,
                onUndo = { AndroidExternalTuningDraft.clear() },
                // 未连接时只提示，不写设备；高风险组仍然多问一次。
                onClick = {
                    if (!tuning.connected) post("请先连接控制器")
                    else if (AndroidExternalTuningDraft.invalidInputs.isNotEmpty()) post("有输入超出范围，请先修正")
                    else if (pending.any { it.first.group in AndroidExternalHighRiskGroups }) confirming = true
                    else androidExternalWritePending(writer, "多组", pending)
                },
            )
        },
        overlays = {
            AndroidExternalTuningConfirmDialog(show = confirming, entries = pending, onDismiss = { confirming = false },
                onConfirm = {
                    confirming = false
                    androidExternalWritePending(writer, "多组", pending)
                })
            AndroidExternalTuningHelpDialog(param = showingHelp, onDismiss = { showingHelp = null })
        },
    ) {
        item("tuning_diagnosis") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) { CardListGroup { item {
                AndroidExternalPressable(enabled = host.foreground) {
                    BasicComponent(
                        title = "控制器参数树诊断",
                        summary = "探测结论 + 控制器蓝牙日志，可截图或复制",
                        enabled = host.foreground,
                        onClick = { showingDiagnosis = true },
                    )
                }
            } } }
        }
        if (groups.isEmpty()) item("empty") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup { item {
                BasicComponent(title = "还没有读到控制器参数",
                    summary = tuning.message.ifBlank { "控制器连上后会自动读取参数表" })
            } } }
        }
        // 组列表照甲胄小程序：一行一个组，N 个配置参数 + 箭头。未连接也能点进去先改，保存时才提示连接；
        // 出厂/重启这两个动作组整行灰掉，不给点。
        groups.forEachIndexed { index, (name, items) ->
            item("group_$index") {
                AndroidExternalPressable(enabled = host.foreground && !writer.saving) {
                    ArrowPreference(title = name, summary = "${items.size} 个配置参数",
                        enabled = host.foreground && !writer.saving && !androidExternalTuningIsActionGroup(name),
                        onClick = { onOpenGroup(index) })
                }
            }
        }
        val last = AndroidExternalTuningDraft.lastWrite
        if (last != null) item("undo") {
            ExternalModuleSection("最近一次写入")
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup { item {
                AndroidExternalPressable(enabled = host.foreground && !writer.saving) {
                    BasicComponent(title = "撤销上一次写入", summary = last.group + " · " + last.entries.size + " 项写回旧值",
                        enabled = host.foreground && !writer.saving,
                        onClick = { androidExternalUndoLastWrite(writer, last) })
                }
            } } }
        }
        item("retry") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup { item {
                AndroidExternalPressable(enabled = host.foreground) {
                    BasicComponent(title = "重新读取参数", summary = tuning.message.ifBlank { "从控制器重新读一遍参数表" },
                        enabled = host.foreground, onClick = { DeviceExternalTuning.reload() })
                }
            } } }
        }
        AndroidExternalDiagItem { showingLog = true }
        if (!snapshot.vehicleAvailable) item("vehicle_required") {
            EmptyState(title = stringResource(Res.string.device_acceptance_cext_vehicle_required),
                modifier = Modifier.fillMaxWidth().padding(top = 24.dp))
        }
    }
}


/** 一个参数组：组内每项一行，能改的点开编辑器，不能改的灰着。 */
@Composable
private fun AndroidExternalControllerGroupPage(
    groupIndex: Int,
    onBack: () -> Unit,
    modifier: Modifier,
    feedback: DevicePageFeedback,
) {
    val tuning by DeviceExternalTuning.state.collectAsState()
    // 离开这个参数组页面就丢掉未保存的暂存，免得下次进来还挂着「保存修改」。
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { AndroidExternalTuningDraft.clear() }
    }
    val host = deviceHostSnapshot()
    val scope = rememberCoroutineScope()
    val writer = remember(scope, feedback) { AndroidExternalTuningWriter(scope, feedback) }
    val groups = remember(tuning.params) { androidExternalOrderedGroups(tuning.params) }
    val target = groups.getOrNull(groupIndex)
    var confirming by remember { mutableStateOf(false) }
    var showingHelp by remember { mutableStateOf<DeviceExternalTuningParam?>(null) }
    val staged = AndroidExternalTuningDraft.staged
    val failures = AndroidExternalTuningDraft.failures
    val group = target?.first.orEmpty()
    val params = target?.second.orEmpty()
    // 只提示宿主优先刷新当前打开的分组；不改蓝牙连接，也不干预保存队列。
    LaunchedEffect(group, tuning.connectEpoch) {
        if (group.isNotBlank()) DeviceExternalTuning.focusGroup(group)
    }
    val pending = params.mapNotNull { param -> staged[param.id]?.takeIf { it != param.value }?.let { value -> param to value } }
    // 可编辑只看页面在前台、没在保存；未连接也能点开先改。
    val editable = host.foreground && !writer.saving
    val risk = group in AndroidExternalHighRiskGroups
    fun post(text: String) { scope.launch { feedback.snackbar.showSnackbar(text) } }
    // 连上的一刻清掉连接前的离线草稿；保存过程中因掉线留下的草稿受保护，重连后保留并标未确认。
    LaunchedEffect(tuning.connected, tuning.connectEpoch) {
        if (tuning.connected && AndroidExternalTuningDraft.draftEpoch < tuning.connectEpoch) {
            val had = AndroidExternalTuningDraft.clearOfflineDrafts()
            AndroidExternalTuningDraft.draftEpoch = tuning.connectEpoch
            if (had) feedback.snackbar.showSnackbar("已连接，离线草稿已清空")
        }
    }
    val status = androidExternalTuningStatus(tuning)

    CouiPage(title = group.ifBlank { "参数组" }, subtitle = if (params.isEmpty()) status else "${params.size} 项 · $status",
        onBack = onBack, modifier = modifier, wide = isWideWindow(), snackbarHostState = feedback.snackbar,
        bottomBar = {
            // 像原版一样常驻保存按钮：未连接时点它只提示「请先连接控制器」，不写设备也不清草稿。
            if (params.isNotEmpty()) AndroidExternalTuningSaveBar(
                saving = writer.saving, done = writer.done, total = writer.total,
                enabled = host.foreground && !writer.saving,
                label = when {
                    pending.isEmpty() -> "保存修改"
                    risk -> "保存修改（${pending.size} 项·高风险）"
                    else -> "保存修改（${pending.size} 项）"
                },
                canUndo = pending.isNotEmpty(),
                onUndo = {
                    params.forEach { AndroidExternalTuningDraft.staged.remove(it.id); AndroidExternalTuningDraft.failures.remove(it.id) }
                },
                onClick = {
                    when {
                        !tuning.connected -> post("请先连接控制器")
                        AndroidExternalTuningDraft.invalidInputs.isNotEmpty() -> post("有输入超出范围，请先修正")
                        pending.isEmpty() -> post("没有需要保存的改动")
                        risk -> confirming = true
                        else -> androidExternalWritePending(writer, group, pending)
                    }
                },
            )
        },
        overlays = {
            AndroidExternalTuningConfirmDialog(show = confirming, entries = pending, onDismiss = { confirming = false },
                onConfirm = {
                    confirming = false
                    androidExternalWritePending(writer, group, pending)
                })
            AndroidExternalTuningHelpDialog(param = showingHelp, onDismiss = { showingHelp = null })
        }) {
        if (params.isEmpty()) {
            item("empty") {
                EmptyState(title = "这组参数暂时读不到", modifier = Modifier.fillMaxWidth().padding(top = 24.dp))
            }
            return@CouiPage
        }
        item("params") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup {
                params.forEach { param ->
                    item {
                        key(param.id) {
                            AndroidExternalTuningParamRow(param = param, editable = editable, saving = writer.saving,
                                staged = staged[param.id], failure = failures[param.id], showGroup = false,
                                onStage = { AndroidExternalTuningDraft.stage(param, it) },
                                onShowHelp = { showingHelp = param })
                        }
                    }
                }
            } }
        }
        if (risk) item("hint") {
            Text(
                "这一组直接影响电机与电池，保存时会再确认一次",
                Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 4.dp),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
            )
        }
    }
}

/** 各外设设置页共用的一行「蓝牙诊断日志」入口：手机上直接看收发原文并复制。 */
private fun LazyListScope.AndroidExternalDiagItem(onOpen: () -> Unit) {
    item("diag") {
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup { item {
            AndroidExternalPressable(enabled = true) {
                BasicComponent(title = "蓝牙诊断日志", summary = "收发原文都在这里，可一键复制", onClick = onOpen)
            }
        } } }
    }
}

/** 蓝牙诊断日志：最近 800 条收发原样列出，右上角一键复制，不连电脑也能把现场发出来。 */
@Composable
private fun AndroidExternalBleLogPage(onBack: () -> Unit) {
    val entries by DeviceExternalLog.state.collectAsState()
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    CouiPage(
        title = "蓝牙诊断日志",
        subtitle = when {
            entries.isEmpty() -> "这里会记录每一帧收发，先回上一页连一次控制器"
            copied -> "已复制 ${entries.size} 条，粘贴发出去即可"
            else -> "共 ${entries.size} 条 · 右上角复制全部"
        },
        onBack = onBack,
        modifier = Modifier.fillMaxSize(),
        wide = isWideWindow(),
        actions = {
            IconButton(onClick = {
                clipboard.setText(AnnotatedString(entries.joinToString("\n") { "${it.time} [${it.step}] ${it.detail}" }))
                copied = true
            }) { Icon(COUIIcons.Copy, "复制日志") }
        },
    ) {
        item("list") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 24.dp)) { CardListGroup {
                entries.asReversed().forEach { entry ->
                    item {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text("${entry.time}  ${entry.step}", style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelSecondary)
                            if (entry.detail.isNotBlank()) Text(entry.detail, style = COUITheme.textStyles.bodyS,
                                color = COUITheme.colorScheme.labelPrimary)
                        }
                    }
                }
            } }
        }
    }
}

/** 控制器参数树诊断：只显示 162/163 的探测结论，不显示原始蓝牙帧；手机上直接截图/复制。 */
@Composable
private fun AndroidExternalTuningDiagnosisPage(diagnosis: String, onBack: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val entries by DeviceExternalLog.state.collectAsState()
    // 只带控制器自己的收发和解析行，不再被电池保护板的 JIKONG 原始帧淹没。
    val controllerLog = remember(entries) {
        entries.filter { it.step.contains("CHIAJOU") || it.step.contains("控制器") }
    }
    val logText = remember(controllerLog) {
        controllerLog.asReversed().joinToString("\n") { "${it.time} [${it.step}] ${it.detail}" }
    }
    val reportText = diagnosis.ifBlank {
        "还没有探测结果。\n请先到「蓝牙外设」连接控制器，等待探测完成后回到本页。"
    }
    val text = remember(diagnosis, logText) {
        buildString {
            append(reportText)
            append("\n\n===== 控制器蓝牙日志（${controllerLog.size} 条，新到旧）=====\n")
            append(logText.ifBlank { "（暂无控制器蓝牙日志）" })
        }
    }
    var copied by remember { mutableStateOf(false) }
    CouiPage(
        title = "控制器参数树诊断",
        subtitle = when {
            copied -> "已复制（探测结论 + 控制器日志）"
            diagnosis.isNotBlank() -> "探测结论 + 控制器蓝牙日志，可截图或复制"
            else -> "连接控制器后自动生成"
        },
        onBack = onBack,
        modifier = Modifier.fillMaxSize(),
        wide = isWideWindow(),
        actions = {
            IconButton(onClick = {
                clipboard.setText(AnnotatedString(text))
                copied = true
            }) { Icon(COUIIcons.Copy, "复制全部诊断") }
        },
    ) {
        item("diagnosis") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 24.dp)) { CardListGroup { item {
                Text(
                    text = text,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelPrimary,
                )
            } } }
        }
    }
}

/** 动作型参数（出厂、重启）不是数值：面板里一律灰掉，避免误触。 */
private val AndroidExternalActionGroups = setOf("恢复出厂设置", "重启控制器")
private val AndroidExternalActionNames = setOf("恢复出厂设置", "重启控制器", "重启")

private fun androidExternalTuningIsActionGroup(group: String): Boolean = group in AndroidExternalActionGroups

/** 组列表的顺序：动作组（出厂、重启）一律排到最后，其余保持参数表原来的顺序。 */
private fun androidExternalOrderedGroups(params: List<DeviceExternalTuningParam>): List<Pair<String, List<DeviceExternalTuningParam>>> =
    params.groupBy { it.group.ifBlank { "其他" } }.toList()
        .sortedBy { (name, _) -> if (androidExternalTuningIsActionGroup(name)) 1 else 0 }

private fun androidExternalTuningIsAction(param: DeviceExternalTuningParam): Boolean =
    param.group in AndroidExternalActionGroups || param.name.trim() in AndroidExternalActionNames

/**
 * 一项参数，照甲胄小程序的样子排：左边参数名（后面跟一个「?」，点开是原说明），
 * 右边按类型分别是开关 / 带单位的输入框 / 下拉框。数值项的右侧小框本身就是输入框，
 * 点一下直接聚焦弹数字键盘；下拉项在小框下方就地展开；开关点一下切换。
 */
@Composable
private fun AndroidExternalTuningParamRow(
    param: DeviceExternalTuningParam,
    editable: Boolean,
    saving: Boolean,
    staged: Double?,
    failure: String? = null,
    showGroup: Boolean,
    onStage: (Double) -> Unit,
    onShowHelp: () -> Unit,
) {
    val current = param.value
    val shown = staged ?: current
    val dirty = staged != null && staged != current
    val title = param.name.ifBlank { androidExternalTuningRegister(param) }
    // 只要控制器说这一项可写就能点开编辑；没读到旧值只影响显示，不再把整行置灰。
    // 动作型参数（出厂/重启）仍然一律不可点。
    val canEdit = editable && param.writable && !androidExternalTuningIsAction(param)
    var numberFocused by remember(param.id) { mutableStateOf(false) }
    var numberInvalid by remember(param.id) { mutableStateOf(false) }
    val range = "范围 " + androidTuningText(param.min, param.unit) + " ~ " + androidTuningText(param.max, param.unit)
    val summary = buildList {
        if (showGroup) add(param.group.ifBlank { "其他" })
        if (dirty) add("未保存")
        if (failure != null) add(failure)
        if (numberFocused) add(range)
    }.joinToString(" · ").ifBlank { null }

    Row(
        Modifier.fillMaxWidth()
            .then(
                // 只有开关整行可点；数值框和下拉框各自处理点击，避免点空白处误弹键盘。
                if (param.isSwitch) Modifier.clickable(enabled = canEdit) {
                    onStage(if ((shown ?: 0.0) != 0.0) 0.0 else 1.0)
                } else Modifier
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title, style = COUITheme.textStyles.bodyM, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (canEdit || shown != null) COUITheme.colorScheme.labelPrimary else COUITheme.colorScheme.labelTertiary,
                )
                if (param.help.isNotBlank()) AndroidExternalHelpBadge(onClick = onShowHelp)
            }
            if (summary != null) Text(
                text = summary, style = COUITheme.textStyles.bodyS,
                color = when {
                    failure != null || (numberFocused && numberInvalid) -> COUITheme.colorScheme.error
                    dirty -> COUITheme.colorScheme.primary
                    else -> COUITheme.colorScheme.labelSecondary
                },
            )
        }
        Spacer(Modifier.width(12.dp))
        if (param.isSwitch) {
            Switch(
                checked = (shown ?: 0.0) != 0.0,
                onCheckedChange = { if (canEdit) onStage(if (it) 1.0 else 0.0) },
                enabled = canEdit && !saving,
            )
        } else if (param.options.isNotEmpty()) {
            var expanded by remember(param.id) { mutableStateOf(false) }
            LaunchedEffect(canEdit) { if (!canEdit) expanded = false }
            Box {
                CouiOverlayLifetime {
                    AndroidExternalTuningBox(
                        text = shown?.let { androidTuningOptionLabel(param, it) } ?: "—",
                        dropdown = true, dirty = dirty, enabled = canEdit, onClick = { expanded = true },
                    )
                    OverlayDropdownPopup(
                        entry = DropdownEntry(items = param.options.mapIndexed { index, label ->
                            val optionValue = param.optionValues.getOrNull(index)
                            DropdownItem(
                                text = label,
                                selected = optionValue != null && optionValue == shown,
                                enabled = optionValue != null,
                                onClick = {
                                    if (optionValue != null) onStage(optionValue)
                                    expanded = false
                                },
                            )
                        }),
                        show = expanded && canEdit,
                        onDismiss = { expanded = false },
                        onDismissFinished = {},
                        maxHeight = 320.dp,
                        dropdownColors = DropdownDefaults.dropdownColors(),
                        renderInRootScaffold = true,
                        collapseOnSelection = true,
                    )
                }
            }
        } else {
            AndroidExternalTuningNumberBox(
                param = param, value = shown, dirty = dirty, enabled = canEdit,
                onStage = onStage,
                onFocusChange = { numberFocused = it },
                onValidityChange = { valid ->
                    numberInvalid = !valid
                    if (valid) AndroidExternalTuningDraft.invalidInputs.remove(param.id)
                    else AndroidExternalTuningDraft.invalidInputs.add(param.id)
                },
            )
        }
    }
}

/** 行内数值框：框本身就是输入框，点一下直接聚焦并弹数字键盘；失焦时回到最近一次有效值。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AndroidExternalTuningNumberBox(
    param: DeviceExternalTuningParam,
    value: Double?,
    dirty: Boolean,
    enabled: Boolean,
    onStage: (Double) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    onValidityChange: (Boolean) -> Unit,
) {
    val canonical = value?.let { androidTuningText(it, "") } ?: ""
    var field by remember(param.id) { mutableStateOf(TextFieldValue(canonical)) }
    var focused by remember(param.id) { mutableStateOf(false) }
    val focusRequester = remember(param.id) { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val bringIntoView = remember(param.id) { BringIntoViewRequester() }
    val parsed = field.text.toDoubleOrNull()
    val inRange = parsed != null && parsed >= param.min && parsed <= param.max

    // 离开页面、搜索替换或换设备时清掉这行登记的非法输入，避免以后一直挡住保存。
    DisposableEffect(param.id) {
        onDispose { AndroidExternalTuningDraft.invalidInputs.remove(param.id) }
    }
    // 不聚焦时始终显示当前值（连接回读、保存回读、撤销草稿都同步）；
    // 输入过程中不能被暂存值改写文本，否则光标和正在输入的字符会被打断。
    LaunchedEffect(canonical, focused) {
        if (!focused && field.text != canonical) {
            field = TextFieldValue(canonical)
            onValidityChange(true)
        }
    }
    LaunchedEffect(focused) {
        if (focused) {
            delay(220)
            bringIntoView.bringIntoView()
        }
    }

    Row(
        Modifier.widthIn(min = 96.dp, max = 168.dp)
            .bringIntoViewRequester(bringIntoView)
            .clip(RoundedCornerShape(10.dp))
            .background(COUITheme.colorScheme.container8)
            .clickable(enabled = enabled) { focusRequester.requestFocus() }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = field,
            onValueChange = { candidate ->
                val text = candidate.text
                if (text.length > 14) return@BasicTextField
                val minus = text.startsWith("-")
                val body = if (minus) text.drop(1) else text
                if (minus && param.min >= 0.0) return@BasicTextField
                if (body.any { !(it.isDigit() || it == '.') } || body.count { it == '.' } > 1) return@BasicTextField
                field = candidate
                val next = text.toDoubleOrNull()
                val valid = next != null && next >= param.min && next <= param.max
                if (next != null && valid) onStage(androidExternalTuningRound(next))
                onValidityChange(valid)
            },
            modifier = Modifier.weight(1f)
                .focusRequester(focusRequester)
                .onFocusChanged { state ->
                    if (state.isFocused != focused) {
                        focused = state.isFocused
                        onFocusChange(state.isFocused)
                        if (state.isFocused) {
                            field = field.copy(selection = TextRange(0, field.text.length))
                            onValidityChange(inRange)
                        } else {
                            field = TextFieldValue(canonical)
                            onValidityChange(true)
                        }
                    }
                },
            enabled = enabled,
            singleLine = true,
            textStyle = COUITheme.textStyles.bodyM.copy(
                color = when {
                    focused && !inRange -> COUITheme.colorScheme.error
                    dirty -> COUITheme.colorScheme.primary
                    !enabled -> COUITheme.colorScheme.labelTertiary
                    else -> COUITheme.colorScheme.labelPrimary
                },
                textAlign = TextAlign.End,
            ),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
            cursorBrush = SolidColor(COUITheme.colorScheme.primary),
            decorationBox = { innerTextField ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    if (field.text.isEmpty()) {
                        Text("—", style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelTertiary)
                    }
                    innerTextField()
                }
            },
        )
        if (param.unit.isNotBlank()) Text(
            text = " " + param.unit, style = COUITheme.textStyles.bodyM,
            color = COUITheme.colorScheme.labelSecondary, maxLines = 1,
        )
    }
}

/** 名称后面那个小「?」：只负责点开说明，不占整行的点击。 */
@Composable
private fun AndroidExternalHelpBadge(onClick: () -> Unit) {
    Box(
        Modifier.padding(start = 6.dp).size(16.dp).clip(CircleShape)
            .background(COUITheme.colorScheme.container8).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(COUIIcons.Help, "参数说明", Modifier.size(10.dp), tint = COUITheme.colorScheme.labelSecondary)
    }
}

/** 行右侧那个「输入框」的样子：值加单位右对齐，下拉再带一个箭头；点一下才真正编辑。 */
@Composable
private fun AndroidExternalTuningBox(
    text: String,
    dropdown: Boolean,
    dirty: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier.widthIn(min = 96.dp, max = 168.dp).clip(RoundedCornerShape(10.dp))
            .background(COUITheme.colorScheme.container8)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text, style = COUITheme.textStyles.bodyM, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = when {
                dirty -> COUITheme.colorScheme.primary
                !enabled -> COUITheme.colorScheme.labelTertiary
                else -> COUITheme.colorScheme.labelPrimary
            },
        )
        if (dropdown) Icon(COUIIcons.ChevronForward, null, Modifier.padding(start = 2.dp).size(12.dp).rotate(90f),
            tint = COUITheme.colorScheme.labelTertiary)
    }
}

/** 参数说明弹窗：内容就是甲胄小程序里这一段原文。 */
@Composable
private fun AndroidExternalTuningHelpDialog(param: DeviceExternalTuningParam?, onDismiss: () -> Unit) {
    CouiOverlayDialog(
        show = param != null && param.help.isNotBlank(),
        title = param?.name?.ifBlank { param?.let { androidExternalTuningRegister(it) }.orEmpty() }.orEmpty(),
        summary = param?.group.orEmpty().ifBlank { null },
        onDismissRequest = onDismiss,
        customContent = {
            Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp)) { CardListGroup { item {
                    Text(param?.help.orEmpty(), Modifier.fillMaxWidth().padding(16.dp),
                        style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                } } }
            }
        },
    ) {
        AndroidExternalPressButton(text = "知道了", enabled = true, primary = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) { onDismiss() }
    }
}

/** 高风险组的二次确认：把「旧值 → 新值」一条条列出来。 */
@Composable
private fun AndroidExternalTuningConfirmDialog(
    show: Boolean,
    entries: List<Pair<DeviceExternalTuningParam, Double>>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    CouiOverlayDialog(show = show && entries.isNotEmpty(), title = "确认写入高风险参数",
        summary = "这几项会影响电机与电池，写入后请先空载确认", onDismissRequest = onDismiss,
        customContent = {
            Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                CardListGroup {
                    entries.forEach { (param, value) ->
                        item {
                            BasicComponent(
                                title = param.name.ifBlank { androidExternalTuningRegister(param) },
                                summary = (param.value?.let { androidTuningText(it, param.unit) } ?: "未知") + " → " +
                                    androidTuningText(value, param.unit),
                            )
                        }
                    }
                }
            }
        }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AndroidExternalPressButton(text = "取消", enabled = true, primary = false,
                modifier = Modifier.weight(1f)) { onDismiss() }
            AndroidExternalPressButton(text = "确认写入", enabled = true, primary = true,
                modifier = Modifier.weight(1f)) { onConfirm() }
        }
    }
}

/** 底部固定条：写入中把进度和「写入中…」放在按钮上，控件在页面里同步置灰。 */
@Composable
private fun AndroidExternalTuningSaveBar(
    saving: Boolean,
    done: Int,
    total: Int,
    enabled: Boolean,
    label: String,
    canUndo: Boolean = false,
    onUndo: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().background(COUITheme.colorScheme.backgroundWithCard)
            .navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (canUndo && onUndo != null) {
            Text(
                text = "撤销",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
                    .clickable(enabled = enabled && !saving) { onUndo() },
                style = COUITheme.textStyles.bodyM,
                color = if (enabled && !saving) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelTertiary,
            )
        }
        AndroidExternalPressButton(
            text = if (saving) "写入中… ${done}/${total}" else label,
            enabled = enabled && !saving,
            modifier = Modifier.weight(1f),
            onClick = onClick,
        )
    }
}

/** 保存暂存：真正的写入 + 记录旧值供撤销。 */
private fun androidExternalWritePending(
    writer: AndroidExternalTuningWriter,
    group: String,
    entries: List<Pair<DeviceExternalTuningParam, Double>>,
) {
    if (entries.isEmpty()) return
    writer.write(entries) { successes ->
        if (successes.isNotEmpty()) {
            AndroidExternalTuningDraft.lastWrite = AndroidExternalTuningWriteLog(
                group, successes.map { (param, value) -> param to (param.value ?: value) })
        }
    }
}

/** 撤销上一次写入：把记录里的旧值逐项写回，全部成功再清掉这条记录。 */
private fun androidExternalUndoLastWrite(
    writer: AndroidExternalTuningWriter,
    log: AndroidExternalTuningWriteLog,
) {
    writer.write(log.entries.map { (param, old) -> param to old }) { successes ->
        if (successes.size == log.entries.size) AndroidExternalTuningDraft.lastWrite = null
    }
}

// endregion

// region 计量模块

@Composable
private fun AndroidExternalMeterSettingsPage(
    onBack: () -> Unit,
    modifier: Modifier,
    snapshot: AndroidDeviceExternalSnapshot,
    feedback: DevicePageFeedback,
) {
    val host = deviceHostSnapshot()
    val scope = rememberCoroutineScope()
    val meter by DeviceExternalMeterFeed.state.collectAsState()
    val ready = host.foreground && snapshot.telemetryDevice != null
    var sheet by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Int?>(null) }
    var baseline by remember { mutableStateOf<Int?>(null) }
    var syncBusy by remember { mutableStateOf(false) }
    var showingLog by remember { mutableStateOf(false) }
    if (showingLog) {
        AndroidExternalBleLogPage(onBack = { showingLog = false })
        return
    }
    val soc = snapshot.soc
    // 不做乐观更新：等快照里的 soc 变成新值，再撤掉「写入中」。
    LaunchedEffect(soc) {
        val target = pending ?: return@LaunchedEffect
        if (soc != null && soc != baseline) {
            pending = null
            feedback.snackbar.showSnackbar("电量已按 $soc % 显示")
        }
    }
    LaunchedEffect(pending) {
        if (pending == null) return@LaunchedEffect
        delay(20_000)
        if (pending != null) {
            pending = null
            feedback.snackbar.showSnackbar("设备还没回读新电量，稍后再看")
        }
    }
    CouiPage(title = "计量模块设置", onBack = onBack, modifier = modifier, wide = isWideWindow(),
        snackbarHostState = feedback.snackbar, overlays = {
            AndroidExternalSliderSheet(show = sheet, title = "SOC 校准", subtitle = "写入后设备按新电量显示",
                start = (soc ?: 50).toFloat(), range = 5f..100f, format = { "${it.roundToInt()} %" },
                note = { "当前 " + (soc?.let { "$it %" } ?: "未知") + " → ${it.roundToInt()} %" },
                confirmText = "写入", enabled = ready && pending == null, onDismiss = { sheet = false },
                onRelease = {},
                onConfirm = { value ->
                    val percent = value.roundToInt().coerceIn(5, 100)
                    sheet = false
                    baseline = soc
                    pending = percent
                    scope.launch {
                        // 先确认写帧真的发出去了，再等下一次 0x0000 回包里的 SOC 变化确认生效。
                        val code = feedback.request?.invoke(DeviceHostAction.ExternalMeterSoc, mapOf("percent" to percent.toString())).orEmpty()
                        val sent = code == "EXTERNAL_WRITE_SENT" || code == "EXTERNAL_WRITE_OK"
                        if (sent) {
                            feedback.snackbar.showSnackbar("已发送 $percent %，等设备回读确认")
                        } else {
                            pending = null
                            feedback.snackbar.showSnackbar(androidExternalWriteNotice(code))
                        }
                    }
                })
        }) {
        if (!snapshot.vehicleAvailable) {
            item("vehicle_required") { EmptyState(title = stringResource(Res.string.device_acceptance_cext_vehicle_required)) }
            return@CouiPage
        }
        item("soc") {
            ExternalModuleSection("校准")
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup { item {
                AndroidExternalPressable(enabled = ready && pending == null) {
                    ArrowPreference(title = "SOC 校准",
                        summary = "当前 " + (soc?.let { "$it %" } ?: "未知") +
                            (pending?.let { "\n写入中… 目标 $it %（等设备回读）" } ?: "\n写入后按新电量显示"),
                        enabled = ready && pending == null,
                        onClick = { if (ready && pending == null) sheet = true })
                }
            } } }
        }
        // 里德是库仑计，跑久了会按自己的积分漂离真实电量；开着这个开关时，
        // 只要手机同时连着保护板和计量模块，就把计量模块电量拉回保护板的读数。
        item("auto_sync") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup { item {
                SwitchLoadingPreference(
                    checked = meter.autoSyncSoc,
                    title = "自动跟随保护板电量",
                    summary = "同时连上保护板和计量模块时，把计量模块电量校准成保护板的电量。"
                        + "差值 2% 以上才写，两次至少隔 60 秒，避免频繁写入打乱它的积分。",
                    enabled = host.foreground && !syncBusy,
                    isLoading = syncBusy,
                    onCheckedChange = { enabled ->
                        scope.launch {
                            syncBusy = true
                            val code = feedback.request?.invoke(DeviceHostAction.ExternalMeterSocSync,
                                mapOf("enabled" to enabled.toString())).orEmpty()
                            syncBusy = false
                            feedback.snackbar.showSnackbar(
                                if (code.isBlank()) (if (enabled) "已开启自动跟随" else "已关闭自动跟随")
                                else "设置没保存成功，稍后再试")
                        }
                    },
                )
            } } }
        }
        if (!ready) item("hint") {
            Text("设备未连接，先回上一页重连", Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        }
        AndroidExternalDiagItem { showingLog = true }
    }
}

// endregion

// region 充电器

/** 充电器写入结果 → 两个字：成功「已生效」，失败「未生效」并带上原因。 */
internal fun androidExternalChargerWriteNotice(code: String): String = when (code) {
    "EXTERNAL_WRITE_REJECTED" -> "未生效（设备拒绝）"
    "EXTERNAL_WRITE_NO_RESPONSE" -> "未生效（设备超时）"
    "DEVICE_INVALID_DATA" -> "未生效（参数不合法，没有发出）"
    else -> "未生效"
}

@Composable
private fun AndroidExternalChargerSettingsPage(
    onBack: () -> Unit,
    modifier: Modifier,
    snapshot: AndroidDeviceExternalSnapshot,
    feedback: DevicePageFeedback,
) {
    val host = deviceHostSnapshot()
    val scope = rememberCoroutineScope()
    val ready = host.foreground && snapshot.telemetryDevice != null
    val status by DeviceExternalChargerStatusFeed.state.collectAsState()
    var busy by remember { mutableStateOf<String?>(null) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var showingLog by remember { mutableStateOf(false) }
    if (showingLog) {
        AndroidExternalBleLogPage(onBack = { showingLog = false })
        return
    }
    // 显示值全部取设备 `AT+XXX?` 回包里的真实值（每 250 ms 一条），读不到就是 null，界面显示未知。
    val outputOn = status.outputOn
    val lightOn = status.lightOn
    val mode = status.mode
    val timer = status.timerHours
    val warning = status.warningTemperature
    // 额定电流是 `AT+SIR=<百分比>` 换算的分母；没读到就用 10 A 兜底。
    val rated = status.ratedCurrent?.takeIf { it > 0.0 }
    val ratedForConversion = rated ?: 10.0
    val setAmps = status.currentPercent?.let { it / 100.0 * ratedForConversion }

    /**
     * 下发一条 AT 指令并等设备回执：只有回 `+OK`（EXTERNAL_WRITE_OK）才算写入成功；
     * 提示只说结果两个字，成功「已生效」，失败「未生效（原因）」。
     * 这里不改任何显示值：输出/模式/定时/灯光/电流/温度预警都等回读刷新。
     */
    fun send(key: String, command: String) {
        if (busy != null) return
        if (!ready) {
            scope.launch { feedback.snackbar.showSnackbar("设备未连接，没有发出") }
            return
        }
        busy = key
        scope.launch {
            val code = feedback.request?.invoke(DeviceHostAction.ExternalChargerCommand, mapOf("command" to command)).orEmpty()
            busy = null
            feedback.snackbar.showSnackbar(if (code == "EXTERNAL_WRITE_OK") "已生效" else androidExternalChargerWriteNotice(code))
        }
    }
    fun rowText(key: String, value: String): String = if (busy == key) "写入中…" else value
    val modeText = when (mode) {
        0 -> "正常充电"
        1 -> "小区充电桩"
        else -> "未知"
    }
    val timerText = when (timer) {
        null -> "未知"
        0 -> "不定时"
        else -> "$timer 小时"
    }
    val warningText = warning?.let { androidDeviceNumber(it, 0, "℃") } ?: "未知"
    val currentText = setAmps?.let { "设定 " + androidDeviceNumber(it, 2, "A") } ?: "设定未知"

    CouiPage(title = "充电器设置", onBack = onBack, modifier = modifier, wide = isWideWindow(),
        snackbarHostState = feedback.snackbar, overlays = {
            // 修改电流：界面 4~10 A、步进 1 A，下发时按额定电流换算成百分比（AT+SIR=<百分比>）。
            AndroidExternalSliderSheet(show = sheet == "current", title = "修改电流",
                subtitle = "",
                start = (setAmps ?: 4.0).toFloat().coerceIn(4f, 10f), range = 4f..10f, steps = 5,
                format = { "${it.roundToInt()} A" }, note = { null }, confirmText = "下发",
                enabled = ready && busy == null, onDismiss = { sheet = null }, onRelease = {},
                onConfirm = { value ->
                    val amps = value.roundToInt().coerceIn(4, 10)
                    sheet = null
                    send("SIR", "AT+SIR=" + (amps / ratedForConversion * 100).roundToInt().coerceIn(0, 100))
                })
            // 定时：0~12 小时，步进 1 小时，0 显示「不定时」。
            AndroidExternalSliderSheet(show = sheet == "timer", title = "定时", subtitle = "",
                start = (timer ?: 0).toFloat(), range = 0f..12f, steps = 11,
                format = { if (it.roundToInt() == 0) "不定时" else "${it.roundToInt()} 小时" },
                note = { null }, confirmText = "下发",
                enabled = ready && busy == null, onDismiss = { sheet = null }, onRelease = {},
                onConfirm = { value ->
                    val hours = value.roundToInt().coerceIn(0, 12)
                    sheet = null
                    send("TMR", "AT+TMR=$hours")
                })
            // 温度预警：26~75 ℃，步进 1 ℃。
            AndroidExternalSliderSheet(show = sheet == "warning", title = "温度预警", subtitle = "",
                start = (warning ?: 45).toFloat(), range = 26f..75f, steps = 48, format = { "${it.roundToInt()} ℃" },
                note = { null }, confirmText = "下发",
                enabled = ready && busy == null, onDismiss = { sheet = null }, onRelease = {},
                onConfirm = { value ->
                    val degree = value.roundToInt().coerceIn(26, 75)
                    sheet = null
                    send("EXTW", "AT+EXTW=$degree")
                })
        }) {
        if (!snapshot.vehicleAvailable) {
            item("vehicle_required") { EmptyState(title = stringResource(Res.string.device_acceptance_cext_vehicle_required)) }
            return@CouiPage
        }
        item("settings") {
            ExternalModuleSection("设置")
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup {
                item {
                    AndroidExternalPressable {
                        SwitchLoadingPreference(checked = outputOn == true, title = "输出开关",
                            enabled = ready && busy == null, isLoading = busy == "SW",
                            onCheckedChange = { on -> send("SW", if (on) "AT+SW=1" else "AT+SW=0") })
                    }
                }
                item {
                    AndroidExternalPressable {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("充电模式", Modifier.weight(1f), style = COUITheme.textStyles.bodyM)
                                Text(rowText("CM", modeText), style = COUITheme.textStyles.bodyS,
                                    color = COUITheme.colorScheme.labelSecondary)
                            }
                            // 只有两项：正常充电 = `AT+CM=0`，小区充电桩 = `AT+CM=1`（与设备回读一致）。
                            SegmentButton(items = listOf("正常充电", "小区充电桩"),
                                selectedIndex = if (mode == 1) 1 else 0,
                                onSelectedIndexChange = { index ->
                                    send("CM", if (index == 0) "AT+CM=0" else "AT+CM=1")
                                }, modifier = Modifier.fillMaxWidth(), enabled = ready && busy == null)
                        }
                    }
                }
                item {
                    AndroidExternalPressable {
                        ArrowPreference(title = "定时", summary = rowText("TMR", timerText),
                            enabled = ready && busy == null, onClick = { if (ready && busy == null) sheet = "timer" })
                    }
                }
                item {
                    AndroidExternalPressable {
                        ArrowPreference(title = "修改电流", summary = rowText("SIR", currentText),
                            enabled = ready && busy == null,
                            onClick = { if (ready && busy == null) sheet = "current" })
                    }
                }
                item {
                    AndroidExternalPressable {
                        ArrowPreference(title = "温度预警", summary = rowText("EXTW", warningText),
                            enabled = ready && busy == null, onClick = { if (ready && busy == null) sheet = "warning" })
                    }
                }
                item {
                    AndroidExternalPressable {
                        SwitchLoadingPreference(checked = lightOn == true, title = "灯光",
                            enabled = ready && busy == null, isLoading = busy == "LED",
                            onCheckedChange = { on -> send("LED", if (on) "AT+LED=1" else "AT+LED=0") })
                    }
                }
            } }
        }
        if (!ready) item("offline") {
            Text("充电器未连接，先回上一页重连", Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelTertiary)
        }
        AndroidExternalDiagItem { showingLog = true }
    }
}

// endregion

/** 通用底部滑层：大号数值 + 刻度滑块 + 确认；拖动实时显示，松手暂存。 */
@Composable
private fun AndroidExternalSliderSheet(
    show: Boolean,
    title: String,
    subtitle: String,
    start: Float,
    range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    note: (Float) -> String?,
    confirmText: String,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onRelease: (Float) -> Unit,
    onConfirm: (Float) -> Unit,
    /** 除两端外的刻度数：整数区间用 (上限-下限-1)，保证每次都落在整数上。 */
    steps: Int = 0,
) {
    var draft by remember(show, start, range) { mutableFloatStateOf(start.coerceIn(range.start, range.endInclusive)) }
    CouiBottomSheet(show = show, title = title, subtitle = subtitle, onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth()) {
            Text(format(draft), Modifier.fillMaxWidth().padding(top = 4.dp),
                style = COUITheme.textStyles.headlineS, textAlign = TextAlign.Center)
            val noteText = note(draft)
            if (!noteText.isNullOrBlank()) Text(noteText, Modifier.fillMaxWidth().padding(top = 2.dp),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, textAlign = TextAlign.Center)
            Card(Modifier.fillMaxWidth().padding(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    SliderPreference(value = draft, onValueChange = { draft = it }, title = "取值",
                        summary = format(draft), valueText = format(draft),
                        enabled = enabled, valueRange = range, steps = steps,
                        onValueChangeFinished = { onRelease(draft) })
                }
            }
            Button(onClick = { onConfirm(draft) }, enabled = enabled,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                colors = ButtonDefaults.buttonColorsPrimary()) { Text(confirmText) }
        }
    }
}
