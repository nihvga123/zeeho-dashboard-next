package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.os.Build
import android.os.SystemClock
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/**
 * 外设链路的进程级持有者。页面/Activity 退场不再关闭它，否则熄屏、回桌面
 * 或 Activity 重建都会把控制器的 GATT 一并拆掉。身份失效由链路自身的 current() 收尾。
 */
internal object ExternalDeviceLinkStore {
    private var held: ExternalDeviceLink? = null

    fun obtain(app: Context, repository: AppRepository, identity: AppFeatureIdentity, foreground: Boolean): ExternalDeviceLink? {
        val previous = held
        if (previous != null && previous.identity == identity && previous.current()) {
            previous.foreground(foreground)
            return previous
        }
        previous?.close()
        val link = ExternalDeviceLink(app, repository, identity, foreground) { retired ->
            if (held === retired) held = null
        }
        if (!link.current()) {
            link.close()
            return null
        }
        held = link
        return link
    }

    fun current(): ExternalDeviceLink? = held

    fun foreground(value: Boolean) {
        held?.foreground(value)
    }
}

/** One main-thread transport per account/owner/vehicle generation, independent of navigation. */
internal class ExternalDeviceLink(
    private val app: Context,
    private val repository: AppRepository,
    val identity: AppFeatureIdentity,
    private var foreground: Boolean,
    private val onClosed: (ExternalDeviceLink) -> Unit,
) {
    private val account = repository.state.value.account
    private val owner = repository.state.value.accounts.firstOrNull { it.id == identity.ownerAccountId }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(DeviceExternalSnapshot())
    val state = mutable.asStateFlow()
    /** 首页那张卡固定看保护板槽位：不受用户最近打开哪个模块影响。 */
    private val homeMutable = MutableStateFlow(DeviceExternalSnapshot())
    val homeState = homeMutable.asStateFlow()
    private var hub: ExternalDeviceHub? = null
    /** 外设页当前查看的槽位；各槽位本身同时在线，切换只影响页面显示与扫描。 */
    private var activePurpose = ExternalPurpose.PACK
    private val slotStates = mutableMapOf<ExternalPurpose, ExternalDevicesState>()
    private var cachedParams: List<ChiajouParam> = emptyList()
    /** 上一次从控制器读到的值；断开后未连接页面仍能显示上次值，重启进程后回退到官方表默认值。 */
    private var cachedValues: Map<Int, Double> = emptyMap()
    /** 这两组是动作指令，不是可先改后存的数值，骨架阶段也不能编辑。 */
    private val chiajouActionGroups = setOf("恢复出厂设置", "重启控制器")
    private var tuningConnectEpoch = 0
    private var tuningWasConnected = false
    private var cachedReading = ExternalReading()
    private var cachedMeter = ExternalReading()
    /** 「计量模块自动跟随保护板电量」开关与上次写入时刻。 */
    private val meterSocSyncPrefs = app.getSharedPreferences(METER_SOC_SYNC_PREFERENCES, Context.MODE_PRIVATE)
    private var meterSocSyncEnabled = meterSocSyncPrefs.getBoolean(METER_SOC_SYNC_KEY, false)
    private var meterSocSyncLastAt = 0L
    /** 控制器参数树探测结论落 SharedPreferences：App 重启/回到家里后仍能在诊断页看到上次结果。 */
    private val tuningDiagnosisPrefs = app.getSharedPreferences("chiajou_diagnosis", Context.MODE_PRIVATE)
    private var savedTuningDiagnosis: String = tuningDiagnosisPrefs.getString("report", "") ?: ""
    private var lastSavedDcf: ByteArray? = null
    private var closed = false

    init {
        ChiajouTranslate.ensureLoaded(app)
        scope.launch { repository.state.collect { if (!current()) close() } }
        // 调参会话可能在 120ms 节拍内连续输出进度/值；界面合并到约 4Hz 发布，
        // 避免每次回包都重算 135 项 feed 并重组整页。写入结果最多延迟 250ms。
        scope.launch {
            var lastPublishedAt = 0L
            var lastRecoverySeq = ChiajouTuningBus.state.value.recoverySeq
            var pending: ChiajouTuningState? = null
            var flushJob: Job? = null
            fun publishLatest(st: ChiajouTuningState) {
                if (st.dcfBytes.isNotEmpty() && st.dcfBytes !== lastSavedDcf) {
                    lastSavedDcf = st.dcfBytes
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            app.getExternalFilesDir(null)?.let { File(it, "chiajou-dcf-raw.bin").writeBytes(st.dcfBytes) }
                        }
                    }
                }
                slotStates[ExternalPurpose.CONTROLLER]?.let {
                    // 甲胄的实时量走 ChiajouTuningBus，不经过 ExternalReading；这里同步刷新控制器快照。
                    if (activePurpose == ExternalPurpose.CONTROLLER) {
                        mutable.value = project(it, ExternalPurpose.CONTROLLER)
                    }
                    publishTuning(it)
                }
                lastPublishedAt = SystemClock.elapsedRealtime()
                pending = null
            }
            ChiajouTuningBus.state.collect { st ->
                if (st.recoverySeq != lastRecoverySeq) {
                    lastRecoverySeq = st.recoverySeq
                    // 握手没回应时不要停在“已连接但空白”：让链接层立刻重连一次。
                    scope.launch {
                        runCatching { hub?.controller(ExternalPurpose.CONTROLLER)?.retry() }
                    }
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastPublishedAt >= 250L) {
                    publishLatest(st)
                } else {
                    pending = st
                    if (flushJob?.isActive != true) {
                        flushJob = scope.launch {
                            delay(250L - (SystemClock.elapsedRealtime() - lastPublishedAt).coerceAtMost(250L))
                            pending?.let(::publishLatest)
                        }
                    }
                }
            }
        }
        // 贝瓦充电器的设置项状态由协议层解析后直接回传：读到就发布，读不到保持未知。
        scope.launch { BeiwaChargerBus.state.collect { publishChargerStatus() } }
        DeviceExternalTuning.bind(
            writer = ::writeTuning,
            reloader = { ChiajouTuningBus.requestTree() },
            focuser = { ChiajouTuningBus.requestGroup(it) },
        )
    }

    /** 只有在会话仍然有效、设备确实连着、参数本身可写时才排队；其余情况明确拒绝。 */
    private fun writeTuning(key: Int, value: Double): Boolean {
        val held = hub?.controller(ExternalPurpose.CONTROLLER) ?: return false
        // 界面熄屏/回桌面不再等于断链；已经开始保存的队列允许在后台继续按回执逐项走完。
        if (!current()) return false
        val state = held.state.value
        if (state.telemetryDevice == null) return false
        val param = ChiajouTuningBus.state.value.params.firstOrNull { it.key == key && it.writable } ?: return false
        ChiajouTuningBus.requestWrite(param, value)
        return true
    }

    fun current(): Boolean {
        val now = repository.state.value
        val vehicle = now.vehicle ?: return false
        val active = now.account ?: return false
        val selected = now.accounts.firstOrNull { it.id == identity.ownerAccountId } ?: return false
        return !closed && repository.featureIdentityCurrent(identity) && !vehicle.retained && !vehicle.stale &&
            identity.accountId !in now.failedAccountIds && identity.ownerAccountId !in now.failedAccountIds &&
            active.token.isNotBlank() && active.userid.isNotBlank() && active.token == account?.token && active.userid == account?.userid &&
            selected.token.isNotBlank() && selected.userid.isNotBlank() && selected.token == owner?.token && selected.userid == owner?.userid
    }

    fun fromHome() {
        if (!current() || !foreground) return
        // No Bluetooth listener or polling loop for a garage without a remembered accessory.
        if (hub == null && !anyRemembered()) return
        enableRememberedReconnect()
    }

    private fun anyRemembered(): Boolean = ExternalPurpose.values().any { purpose ->
        runCatching { ExternalDeviceStore(app, externalVehicleSlot(identity.vin), purpose).read() }.getOrNull() != null
    }

    fun enableRememberedReconnect() {
        val held = ensureHub() ?: return
        held.enableRememberedReconnect()
    }

    /** 切换到指定槽位：页面显示该槽位的设备列表与读数，其余槽位继续各自重连。 */
    fun selectSlot(purpose: ExternalPurpose, discover: Boolean = true) {
        if (!current()) return
        activePurpose = purpose
        val held = ensureHub()
        if (discover) held?.setPageVisible(purpose) else held?.setPageVisible(null)
        slotStates[purpose]?.let { mutable.value = project(it) }
    }

    /** 「自动跟随保护板电量」开关：写进偏好；打开时清掉冷却，让当前这一次连接立刻校准。 */
    fun setMeterSocSync(enabled: Boolean) {
        if (!meterSocSyncPrefs.edit().putBoolean(METER_SOC_SYNC_KEY, enabled).commit()) throw AppFailure("STORAGE_WRITE")
        meterSocSyncEnabled = enabled
        meterSocSyncLastAt = 0L
        publishFeeds()
    }

    fun transport(): ExternalDeviceController {
        if (!current()) throw AppFailure("STALE_RESULT")
        val held = ensureHub() ?: throw AppFailure("STALE_RESULT")
        return held.controller(activePurpose)
    }

    private fun ensureHub(): ExternalDeviceHub? {
        if (!current()) return null
        hub?.let { return it }
        val created = ExternalDeviceHub(app, identity.vin) { current() }
        hub = created
        created.setForeground(foreground)
        created.setPageVisible(activePurpose)
        ExternalPurpose.values().forEach { purpose ->
            scope.launch {
                created.controller(purpose).state.collect { value ->
                    if (!current()) return@collect
                    slotStates[purpose] = value
                    if (purpose == activePurpose) mutable.value = project(value)
                    // 首页固定显示保护板：只有 PACK 槽位的变化才更新首页卡片。
                    if (purpose == ExternalPurpose.PACK) homeMutable.value = project(value, ExternalPurpose.PACK)
                    publishFeeds()
                }
            }
        }
        return created
    }

    fun endDiscovery() { hub?.setPageVisible(null) }

    fun foreground(value: Boolean) {
        foreground = value
        hub?.setForeground(value)
        // 控制器保活时槽位状态不会随前后台切换而变，这里主动重算一次当前页/首页的快照，
        // 否则回到 App 后要等下一轮监控才会重新显示。其它模块连接状态变化时仍由各自回调刷新。
        slotStates[activePurpose]?.let { mutable.value = project(it) }
        slotStates[ExternalPurpose.PACK]?.let { homeMutable.value = project(it, ExternalPurpose.PACK) }
    }

    fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        hub?.close()
        hub = null
        slotStates.clear()
        ChiajouTuningBus.clearDisplayedData()
        cachedParams = emptyList()
        cachedReading = ExternalReading()
        cachedMeter = ExternalReading()
        mutable.value = DeviceExternalSnapshot()
        homeMutable.value = DeviceExternalSnapshot()
        DeviceExternalTuning.publish(DeviceExternalTuningFeed())
        DeviceExternalPackFeed.publish(DeviceExternalPack())
        DeviceExternalChargerFeed.publish(DeviceExternalPack())
        DeviceExternalChargerStatusFeed.publish(DeviceExternalChargerStatus())
        DeviceExternalMeterFeed.publish(DeviceExternalPack())
        onClosed(this)
    }

    private fun project(value: ExternalDevicesState, purpose: ExternalPurpose = activePurpose): DeviceExternalSnapshot {
        val valid = value.telemetryDevice != null && foreground
        val reading = value.reading.takeIf { valid }
        // 控制器槽位只要在线就一直有实时量，不看用户此刻停在哪个槽位。
        val controllerOnline = slotStates[ExternalPurpose.CONTROLLER]?.telemetryDevice != null && foreground
        val monitor = if (controllerOnline) ChiajouTuningBus.state.value.monitorMetrics else emptyMap()
        val monitorAt = if (controllerOnline) ChiajouTuningBus.state.value.monitorUpdatedAtMs else 0L
        val freshAt = if (purpose == ExternalPurpose.CONTROLLER) maxOf(value.lastDataAtMs, monitorAt) else value.lastDataAtMs
        return DeviceExternalSnapshot(
            devices = value.devices.map { DeviceExternalDevice(it.id, it.name, platformFamily(it.family), it.rssi) },
            remembered = value.remembered?.let { DeviceExternalDevice(it.id, it.name, platformFamily(it.family), slot = purpose.key) },
            connected = valid, scanning = value.scanning,
            busy = value.connection in setOf(ExternalConnectionState.CONNECTING, ExternalConnectionState.DISCOVERING, ExternalConnectionState.SUBSCRIBING),
            permissionGranted = value.permissionGranted, bluetoothEnabled = value.bluetoothEnabled, locationEnabled = value.locationEnabled,
            voltage = reading?.voltage, current = reading?.current, power = reading?.power,
            deltaVoltage = reading?.deltaVoltage, temperature = reading?.temperature, chargeState = reading?.chargeState?.name.orEmpty(),
            soc = reading?.soc, balancing = reading?.balancing,
            error = value.error?.name.orEmpty(),
            telemetryDevice = value.telemetryDevice?.takeIf { valid }?.let { DeviceExternalDevice(it.id, it.name, platformFamily(it.family)) },
            connection = value.connection.name, vehicleAvailable = value.vehicleAvailable, bluetoothSupported = value.bluetoothSupported,
            locationRequired = Build.VERSION.SDK_INT < 31, stale = value.stale,
            slot = purpose.key,
            // 实时量按参数名归类后取值（K/B 已在会话里换算）；没匹配到就是 null，界面显示「—」。
            busVoltage = monitor[ChiajouMonitor.BUS_VOLTAGE], busCurrent = monitor[ChiajouMonitor.BUS_CURRENT],
            phaseCurrent = monitor[ChiajouMonitor.PHASE_CURRENT], fieldCurrent = monitor[ChiajouMonitor.FIELD_CURRENT],
            throttleVoltage = monitor[ChiajouMonitor.THROTTLE], motorRpm = monitor[ChiajouMonitor.MOTOR_RPM],
            // 甲胄控制器没有 ExternalReading，实时量由 164 回包直接写 ChiajouTuningBus；
            // 页面新鲜度必须用 monitorUpdatedAtMs，否则数值在更新、整张监控卡却一直算过期。
            lastDataAtMs = freshAt,
            lastDataLabel = if (freshAt > 0) java.text.SimpleDateFormat(
                "HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(freshAt)) else "")
    }

    private fun publishFeeds() {
        syncMeterSoc()
        slotStates[ExternalPurpose.CONTROLLER]?.let { publishTuning(it) }
        publishPack(slotStates[ExternalPurpose.PACK])
        publishMeter(slotStates[ExternalPurpose.METER])
        publishCharger(slotStates[ExternalPurpose.CHARGER])
        publishChargerStatus()
    }

    /**
     * 手机同时连上保护板与计量模块时，把计量模块电量校准成保护板电量。
     * 差值到 2% 且距上次写入满 60 秒才写一次：里德写 SOC 没有回执，
     * 连续覆盖会打乱它自己的库仑积分，所以要给它留出回读与积分的时间。
     */
    private fun syncMeterSoc() {
        if (!meterSocSyncEnabled || !foreground || !current()) return
        val pack = slotStates[ExternalPurpose.PACK] ?: return
        val meter = slotStates[ExternalPurpose.METER] ?: return
        if (pack.telemetryDevice == null || meter.telemetryDevice == null) return
        val packSoc = pack.reading.soc ?: return
        val meterSoc = meter.reading.soc ?: return
        if (kotlin.math.abs(packSoc - meterSoc) < METER_SOC_SYNC_MIN_DELTA) return
        val now = System.currentTimeMillis()
        if (now - meterSocSyncLastAt < METER_SOC_SYNC_MIN_INTERVAL_MS) return
        meterSocSyncLastAt = now
        ExternalWriteBus.writeMeterSoc(packSoc)
    }

    /**
     * 充电器设置项的当前真实值（输出/模式/定时/灯光/电流百分比/温度预警/额定值）。
     * 值来自 `AT+XXX?` 每条查询的回包；链路没连上或本轮没读到就是 null，界面显示未知。
     */
    private fun publishChargerStatus() {
        val value = slotStates[ExternalPurpose.CHARGER]
        val family = value?.remembered?.family ?: value?.activeDevice?.family
        val charger = family == ExternalFamily.BEIWA
        val status = BeiwaChargerBus.state.value
        DeviceExternalChargerStatusFeed.publish(DeviceExternalChargerStatus(
            available = charger,
            connected = charger && value?.telemetryDevice != null && foreground,
            outputOn = status.outputOn,
            mode = status.mode,
            timerHours = status.timerHours,
            lightOn = status.lightOn,
            warningTemperature = status.warningTemperature,
            temperature = status.temperature,
            ratedCurrent = status.ratedCurrent,
            ratedVoltage = status.ratedVoltage,
            batteryType = status.batteryType,
            currentPercent = status.currentPercent,
            updatedAtMs = status.updatedAtMs,
        ))
    }

    /** 充电器只读行：实时电压/电流/功率；开关、模式等设置项走 [publishChargerStatus]。 */
    private fun publishCharger(value: ExternalDevicesState?) {
        val family = value?.remembered?.family ?: value?.activeDevice?.family
        if (value == null || family != ExternalFamily.BEIWA) {
            DeviceExternalChargerFeed.publish(DeviceExternalPack())
            return
        }
        val connected = value.telemetryDevice != null && foreground
        val reading = value.reading
        val unknown = "—"
        fun volts(v: Double?) = externalNumber(v, 2, unknown).let { if (it == unknown) it else "$it V" }
        fun amps(v: Double?) = externalNumber(v, 2, unknown).let { if (it == unknown) it else "$it A" }
        val watts = reading.power ?: reading.voltage?.let { v -> reading.current?.let { i -> v * i } }
        DeviceExternalChargerFeed.publish(DeviceExternalPack(
            available = true,
            connected = connected,
            message = if (connected) "" else "充电器未连接，下面是上一次的读数",
            rows = listOf(
                DeviceExternalPackRow("实时电压", volts(reading.voltage)),
                DeviceExternalPackRow("实时电流", amps(reading.current)),
                DeviceExternalPackRow("实时功率", externalNumber(watts, 1, unknown).let { if (it == unknown) it else "$it W" }),
                DeviceExternalPackRow("状态", if (connected) "已连接" else "未连接"),
            ),
        ))
    }

    /**
     * 冷启动、这一进程还没连过控制器时的骨架：结构照甲胄参数表原样铺满，
     * 数值显示官方表默认值，所有非动作项都可点击先改。连上读到真实参数表后自动换成实时值。
     */
    private val catalogSkeleton: List<DeviceExternalTuningParam> by lazy {
        ChiajouCatalog.groups.flatMap { group ->
            group.items.map { item ->
                DeviceExternalTuningParam(
                    id = item.key, name = item.name, group = item.group,
                    value = item.defaultValue, writable = group.name !in chiajouActionGroups, isSwitch = item.isSwitch,
                    // 未连接时只是草稿输入，范围放宽，避免 25% 被估成最多 50% 而改不动；连接后以设备回包范围为准。
                    min = minOf(0.0, item.defaultValue), max = maxOf(item.defaultValue * 4, 100.0),
                    unit = item.unit,
                    options = item.options.map { it.label },
                    optionValues = item.options.map { it.value.toDouble() },
                    help = ChiajouHelp.of(item.key, item.name),
                )
            }
        }
    }

    /** 甲胄控制器已读到的参数表在本进程内保留一份，断连后车辆设置仍能显示上一份表和上一次的值。 */
    private fun publishTuning(value: ExternalDevicesState) {
        val chiajou = value.remembered?.family == ExternalFamily.CHIAJOU || value.activeDevice?.family == ExternalFamily.CHIAJOU
        // 这里必须看电视链路是否还在，不能拿界面前后台代替：否则熄屏/回桌面会被误判成断线，
        // 导致保存流程中止、connectEpoch 变化、重连后又清掉离线草稿。
        val connected = value.telemetryDevice != null
        val tuning = ChiajouTuningBus.state.value
        val params = tuning.params.ifEmpty { cachedParams }
        if (tuning.params.isNotEmpty()) cachedParams = tuning.params
        if (tuning.values.isNotEmpty()) cachedValues = cachedValues + tuning.values
        val connectedNow = chiajou && connected
        if (connectedNow && !tuningWasConnected) tuningConnectEpoch++
        tuningWasConnected = connectedNow
        val ready = connectedNow && tuning.phase == ChiajouPhase.VALUES && tuning.params.isNotEmpty()
        val readTotal = if (chiajou) params.count { it.writable || it.spec.readable } else 0
        val readCount = if (connectedNow) params.count { tuning.values.containsKey(it.key) } else 0
        if (tuning.diagnosis.isNotBlank() && tuning.diagnosis != savedTuningDiagnosis) {
            savedTuningDiagnosis = tuning.diagnosis
            tuningDiagnosisPrefs.edit().putString("report", savedTuningDiagnosis).apply()
            scope.launch(Dispatchers.IO) {
                runCatching {
                    app.getExternalFilesDir(null)?.let { File(it, "chiajou-diagnosis.txt").writeText(savedTuningDiagnosis) }
                }
            }
        }
        val diagnosis = tuning.diagnosis.ifBlank { savedTuningDiagnosis }
        DeviceExternalTuning.publish(DeviceExternalTuningFeed(
            available = chiajou,
            ready = ready,
            connected = connectedNow,
            connectEpoch = tuningConnectEpoch,
            readCount = readCount,
            readTotal = readTotal,
            diagnosis = diagnosis,
            message = when {
                !chiajou -> "还没有配对甲胄控制器（DMX-036），到「设备 › 蓝牙外设」里连一次"
                !connected -> "未连接甲胄控制器，可以先改，保存前请连接控制器"
                tuning.params.isEmpty() && tuning.phase == ChiajouPhase.IDLE -> tuning.message.ifBlank { "等待控制器回传参数" }
                tuning.params.isEmpty() -> tuning.message.ifBlank { "正在读取控制器参数" }
                else -> tuning.message
            },
            params = if (!chiajou) emptyList() else params.map { param ->
                // 未连接时：上次值 → 官方表默认值；连接后未读到的项保持空，等设备回读。
                val value = tuning.values[param.key] ?: cachedValues[param.key]
                    ?: if (!connected) param.item.defaultValue else null
                DeviceExternalTuningParam(
                    id = param.key, name = param.name, group = param.group,
                    value = value, writable = param.writable,
                    isSwitch = param.isSwitch, min = param.min, max = param.max,
                    unit = param.unit,
                    options = param.item.options.map { it.label },
                    optionValues = param.item.options.map { it.value.toDouble() },
                    help = ChiajouHelp.of(param.key, param.name),
                )
            }.ifEmpty { catalogSkeleton },
            writeSeq = tuning.writeSeq,
            writeOk = tuning.writeOk,
        ))
    }

    /** 电池保护板读数发布到「电池与充电」：只读，断连后保留最后一份读数并标明未连接。 */
    private fun publishPack(value: ExternalDevicesState?) {
        if (value == null) return
        val family = value.remembered?.family ?: value.activeDevice?.family
        if (family == null || family in setOf(ExternalFamily.CHIAJOU, ExternalFamily.LIDE, ExternalFamily.BEIWA) || !family.supportsConnection) {
            cachedReading = ExternalReading()
            DeviceExternalPackFeed.publish(DeviceExternalPack())
            return
        }
        val connected = value.telemetryDevice != null && foreground
        if (value.reading.voltage != null || value.reading.soc != null) cachedReading = value.reading
        DeviceExternalPackFeed.publish(packSurface(connected, if (connected) value.reading else cachedReading,
            empty = "保护板未连接，下面是上一次的读数"))
    }

    /** 计量模块读数：与保护板分开一槽、分开一组，避免两路数据互相覆盖。 */
    private fun publishMeter(value: ExternalDevicesState?) {
        if (value == null) return
        val family = value.remembered?.family ?: value.activeDevice?.family
        if (family != ExternalFamily.LIDE) {
            cachedMeter = ExternalReading()
            DeviceExternalMeterFeed.publish(DeviceExternalPack())
            return
        }
        val connected = value.telemetryDevice != null && foreground
        if (value.reading.voltage != null || value.reading.soc != null) cachedMeter = value.reading
        DeviceExternalMeterFeed.publish(packSurface(connected, if (connected) value.reading else cachedMeter,
            empty = "计量模块未连接，下面是上一次的读数", autoSync = meterSocSyncEnabled, showDelta = false))
    }

    private fun packSurface(
        connected: Boolean,
        shown: ExternalReading,
        empty: String,
        autoSync: Boolean = false,
        /** 里德计量模块的单体电压帧解析不可靠，压差不显示；保护板仍按原样显示。 */
        showDelta: Boolean = true,
    ): DeviceExternalPack {
        val unknown = "—"
        fun volts(v: Double?) = externalNumber(v, 2, unknown).let { if (it == unknown) it else "$it V" }
        fun amps(v: Double?) = externalNumber(v, 2, unknown).let { if (it == unknown) it else "$it A" }
        fun watts(v: Double?) = externalNumber(v, 1, unknown).let { if (it == unknown) it else "$it W" }
        val state = when (shown.chargeState) {
            ExternalChargeState.CHARGING -> "充电中"
            ExternalChargeState.DISCHARGING -> "放电中"
            ExternalChargeState.IDLE -> "静置"
            null -> unknown
        } + if (shown.balancing == true) " · 均衡中" else ""
        return DeviceExternalPack(
            available = true,
            connected = connected,
            message = if (connected) "" else empty,
            autoSyncSoc = autoSync,
            rows = buildList {
                add(DeviceExternalPackRow("电量", shown.soc?.let { "$it %" } ?: unknown))
                add(DeviceExternalPackRow("总电压", volts(shown.voltage)))
                add(DeviceExternalPackRow("电流", amps(shown.current)))
                add(DeviceExternalPackRow("功率", watts(shown.power)))
                if (showDelta) add(DeviceExternalPackRow("压差", externalNumber(externalDeltaMillivolts(shown.deltaVoltage), 0, unknown)
                    .let { if (it == unknown) it else "$it mV" }))
                add(DeviceExternalPackRow("温度", shown.temperature?.let { externalNumber(it, 1, unknown) + " ℃" } ?: unknown))
                add(DeviceExternalPackRow("状态", state))
            },
        )
    }

    /** 共用的家族枚举没有的家族一律按未知处理，绝不因为 valueOf 抛错打断整条外设链路。 */
    private fun platformFamily(family: ExternalFamily): DeviceExternalFamily =
        runCatching { DeviceExternalFamily.valueOf(family.name) }.getOrDefault(DeviceExternalFamily.UNKNOWN)
}

/** 计量模块自动跟随保护板电量：开关存在外设偏好里，和配对记录同一个文件。 */
private const val METER_SOC_SYNC_PREFERENCES = "coui_external_device_v1"
private const val METER_SOC_SYNC_KEY = "meter.syncPackSoc"
/** 差值达到几个百分点才写一次。 */
private const val METER_SOC_SYNC_MIN_DELTA = 2
/** 两次写入之间的最小间隔：给里德回读确认与自己积分留出时间。 */
private const val METER_SOC_SYNC_MIN_INTERVAL_MS = 60_000L
