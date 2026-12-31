package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.staticCompositionLocalOf
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.ui.AndroidDeviceGaugeFormula
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject

/** Platform work starts only from an explicit command. Opening a session never requests permission. */
public interface DeviceHostPort {
    public fun open(identity: AppFeatureIdentity, route: String): DeviceHostSession

    /** Called after real home data has rendered. The host owns this read-only feed across pages.
     * Only an already remembered device may reconnect silently. Unsupported hosts do nothing. */
    public fun homeExternal(identity: AppFeatureIdentity): StateFlow<DeviceExternalSnapshot>? = null
}

public interface DeviceHostSession {
    public val state: StateFlow<DeviceHostSnapshot>
    public val defaultFlashPort: Int get() = 10086
    public val supportsBluetoothOta: Boolean get() = false
    public suspend fun pickMeterAppFile(key: Boolean): ByteArray? = null
    /** Called on a worker thread. Validate the captured route before each write. */
    public fun openMeterApps(revision: String): MeterAppConnection = error("HOST_REQUIRED")
    /** 仅在孪生仪表页处于前台时阻止自动息屏，不申请唤醒锁。 */
    public fun setScreenAwake(enabled: Boolean) {}
    public suspend fun perform(command: DeviceHostCommand): DeviceHostResult
    public suspend fun loadFirmware(file: FirmwareFile, localOnly: Boolean = false): Boolean = false
    /** Immediately revoke callbacks and queued writes, then release the platform transport. */
    public fun close()
}

public val LocalDeviceHostPort = staticCompositionLocalOf<DeviceHostPort?> { null }
public val LocalDeviceHostSession = staticCompositionLocalOf<DeviceHostSession?> { null }

public enum class DeviceHostAction {
    ControllerConnect, ControllerSelect, ControllerWrite,
    ExternalScan, ExternalStopScan, ExternalConnect, ExternalDisconnect, ExternalRetry, ExternalForget, ExternalPermissionSettings,
    ExternalSelectSlot,
    /** 计量模块写 SOC：percent 0~100。 */
    ExternalMeterSoc,
    /** 开关「计量模块自动跟随保护板电量」：enabled 为 true/false。 */
    ExternalMeterSocSync,
    /** 充电器 AT 指令：command 形如 `AT+SW=1`。 */
    ExternalChargerCommand,
    GaugeConnect, GaugeDisconnect, GaugeFormula, GaugeMaxOutputCurrent, GaugeBoostStyle, GaugeBoostThreshold, GaugeNitroCooldown, GaugeNitroTimer, GaugeGps, GaugeMaxRegenCurrent,
    InductiveRefresh, InductivePair,
    MeterDetect, MeterPickPackage, MeterScan, MeterStop, MeterConnect, MeterFlash, MeterPhoneOta,
    MeterBluetoothPeers, MeterBluetoothPush,
    MeterActualSpeed, MeterCardCount, MeterOpacity, MeterKey, MeterPickAudio, MeterAudio, MeterCopyLog,
}

/** The UI captures parameters before opening its confirmation, including the connection revision. */
public data class DeviceHostCommand(val action: DeviceHostAction, val params: Map<String, String> = emptyMap())
public data class DeviceHostResult(val code: String = "", val acknowledged: Boolean = false)

public enum class DeviceExternalFamily(val supportsConnection: Boolean) {
    UNKNOWN(false), ANT(true), YANYANG(true), JBD(true), GUOXUAN(true), JIKONG(true), YADI(true), MINGTANG(true),
    LANBAO(true), LUXING(true), CHIAJOU(true), LIDE(true), BEIWA(true), XINGHENG(false), ZHIBA(false), SHANCHONG(false), XIAOHA(false),
}
public data class DeviceExternalDevice(val id: String, val name: String, val family: DeviceExternalFamily, val rssi: Int? = null, val slot: String = "")

/** 甲胄控制器（DMX / 柯蒂斯）的一个可调参数；名称、上下限、单位全部来自控制器自己上报的参数树。 */
public data class DeviceExternalTuningParam(
    /** 界面键：数值型是 id，位型是 id 左移 5 位再加位号；写回时由宿主还原。 */
    val id: Int,
    val name: String,
    /** 甲胄小程序里的分组名；控制器上报了表里没有的参数时是「其他」。 */
    val group: String = "",
    /** 控制器参数树里的层级深度，仅用于保持控制器自己的排列顺序。 */
    val level: Int = 0,
    val value: Double? = null,
    val writable: Boolean = false,
    /** 位型参数（data_type 2/3）用开关；数值型用滑杆。 */
    val isSwitch: Boolean = false,
    val min: Double = 0.0,
    val max: Double = 0.0,
    val unit: String = "",
    /** 下拉型参数的选项标签，与 optionValues 一一对应；空表示不是下拉。 */
    val options: List<String> = emptyList(),
    val optionValues: List<Double> = emptyList(),
    /** 甲胄小程序里这一项自带的说明，点名称后的「?」显示；空表示没有说明。 */
    val help: String = "",
)

public data class DeviceExternalTuningFeed(
    /** 已记忆的外设是甲胄控制器。 */
    val available: Boolean = false,
    /** 参数树已就绪（已连接且读到参数表）；只影响数据是否来自设备，不再决定能不能点开编辑。 */
    val ready: Boolean = false,
    /** 控制器槽位当前真的连着；保存前用它判断，未连接时只提示「请先连接控制器」，不写设备。 */
    val connected: Boolean = false,
    /** 每次从「未连接」变成「已连接」加一；界面据此把连接前的离线草稿清掉。 */
    val connectEpoch: Int = 0,
    /** 本次连接已读到的参数值数量 / 应读数量，用来显示「正在读取 24/114」。 */
    val readCount: Int = 0,
    val readTotal: Int = 0,
    /** 最近一次 162/163 探测的结论（多行文本）；断开后保留上次结果，供手机端诊断页查看。 */
    val diagnosis: String = "",
    val message: String = "",
    val params: List<DeviceExternalTuningParam> = emptyList(),
    /** 每收到一次控制器 165 回包就加一；界面据此确认自己那条写入的真实结果。 */
    val writeSeq: Int = 0,
    /** 最近一次 165 的结果；true=已生效、false=设备明确拒绝、null=还没有或未等到明确回执。 */
    val writeOk: Boolean? = null,
)

/** 电池保护板（极空等）的一条只读读数，标题与数值都由宿主格式化好。 */
public data class DeviceExternalPackRow(val title: String, val value: String)

/** 「电池与充电」里展示的保护板读数；不涉及写入。 */
public data class DeviceExternalPack(
    /** 已记忆的外设是电池保护板。 */
    val available: Boolean = false,
    val connected: Boolean = false,
    val message: String = "",
    val rows: List<DeviceExternalPackRow> = emptyList(),
    /** 仅计量模块用：是否开启「自动跟随保护板电量」。 */
    val autoSyncSoc: Boolean = false,
)

public object DeviceExternalPackFeed {
    private val mutable = MutableStateFlow(DeviceExternalPack())
    public val state: StateFlow<DeviceExternalPack> = mutable.asStateFlow()
    public fun publish(pack: DeviceExternalPack) { mutable.value = pack }
}

/** 计量模块（电池e管家 / 里德 BPT）读数：结构与保护板一致，但来自独立槽位。 */
public object DeviceExternalMeterFeed {
    private val mutable = MutableStateFlow(DeviceExternalPack())
    public val state: StateFlow<DeviceExternalPack> = mutable.asStateFlow()
    public fun publish(meter: DeviceExternalPack) { mutable.value = meter }
}

/** 贝瓦云充充电器读数：同样是只读行，独立槽位，不与保护板/计量模块混用。 */
public object DeviceExternalChargerFeed {
    private val mutable = MutableStateFlow(DeviceExternalPack())
    public val state: StateFlow<DeviceExternalPack> = mutable.asStateFlow()
    public fun publish(charger: DeviceExternalPack) { mutable.value = charger }
}

/**
 * 贝瓦云充充电器的设置项状态：输出、模式、定时、灯光、电流百分比、温度预警、额定电流。
 * 每一项都是 `AT+XXX?` 回包里读到的真实值，读不到就是 null，界面据此显示未知，不做乐观更新。
 */
public data class DeviceExternalChargerStatus(
    /** 已记忆的外设是贝瓦云充充电器。 */
    val available: Boolean = false,
    val connected: Boolean = false,
    /** `AT+SW?` 输出状态。 */
    val outputOn: Boolean? = null,
    /** `AT+CM?` 充电模式：1 家用/正常、0 索引/小区充电桩。 */
    val mode: Int? = null,
    /** `AT+TMR?` 定时小时，0 表示不定时。 */
    val timerHours: Int? = null,
    /** `AT+LED?` 灯光。 */
    val lightOn: Boolean? = null,
    /** `AT+EXTW?` 温度预警阈值（℃），26~75 可设。 */
    val warningTemperature: Double? = null,
    /** PAGE2 末段的温度读数，可能是负值。 */
    val temperature: Double? = null,
    /** PAGE2 第三段数字 / 100：额定电流（A）；电流写入按它把安培换算成百分比。 */
    val ratedCurrent: Double? = null,
    /** PAGE2 第一段数字：额定电压（V）。 */
    val ratedVoltage: Double? = null,
    /** PAGE2 头部字母：电池类型。 */
    val batteryType: String = "",
    /** `AT+SIR?` 回读的电流百分比；界面按额定电流换算回安培显示。 */
    val currentPercent: Int? = null,
    val updatedAtMs: Long = 0,
)

public object DeviceExternalChargerStatusFeed {
    private val mutable = MutableStateFlow(DeviceExternalChargerStatus())
    public val state: StateFlow<DeviceExternalChargerStatus> = mutable.asStateFlow()
    public fun publish(status: DeviceExternalChargerStatus) { mutable.value = status }
}

/**
 * 甲胄控制器调参的进程内通道。车辆设置页没有外设详情页的会话，
 * 所以参数表由宿主外设链路发布到这里，写入请求也由这里转回去；未接线的平台什么都不做。
 */
public object DeviceExternalTuning {
    private val mutable = MutableStateFlow(DeviceExternalTuningFeed())
    public val state: StateFlow<DeviceExternalTuningFeed> = mutable.asStateFlow()
    internal var writer: ((Int, Double) -> Boolean)? = null
    internal var reloader: (() -> Unit)? = null
    internal var focuser: ((String) -> Unit)? = null

    public fun publish(feed: DeviceExternalTuningFeed) { mutable.value = feed }
    public fun reload() { reloader?.invoke() }
    public fun write(id: Int, value: Double): Boolean = writer?.invoke(id, value) ?: false
    /** 用户打开某个参数组时只通知宿主优先读这一组，不改连接，也不改任何写入。 */
    public fun focusGroup(group: String) { focuser?.invoke(group) }
    /** 由宿主外设链路接线；传 null 断开。 */
    public fun bind(writer: ((Int, Double) -> Boolean)?, reloader: (() -> Unit)?, focuser: ((String) -> Unit)? = null) {
        this.writer = writer
        this.reloader = reloader
        this.focuser = focuser
    }
}

/** 蓝牙诊断日志的一条：时间、步骤（家族 + 阶段）、原始收发或解析内容。 */
public data class DeviceExternalLogEntry(val time: String, val step: String, val detail: String)

/**
 * 蓝牙诊断日志的进程内缓冲：手机上直接看、直接复制发给工程师，不依赖连电脑抓 logcat。
 * 只保留最近 [CAPACITY] 条，避免长时间轮询把复现现场挤掉。
 */
public object DeviceExternalLog {
    private const val CAPACITY = 2000
    private val mutable = MutableStateFlow<List<DeviceExternalLogEntry>>(emptyList())
    public val state: StateFlow<List<DeviceExternalLogEntry>> = mutable.asStateFlow()

    public fun append(time: String, step: String, detail: String) {
        mutable.value = (mutable.value + DeviceExternalLogEntry(time, step, detail)).takeLast(CAPACITY)
    }

    public fun clear() { mutable.value = emptyList() }
}

public data class DeviceExternalSnapshot(
    val devices: List<DeviceExternalDevice> = emptyList(), val remembered: DeviceExternalDevice? = null,
    val connected: Boolean = false, val scanning: Boolean = false, val busy: Boolean = false,
    val permissionGranted: Boolean = false, val bluetoothEnabled: Boolean = false, val locationEnabled: Boolean = true,
    val voltage: Double? = null, val current: Double? = null, val power: Double? = null,
    val deltaVoltage: Double? = null, val temperature: Double? = null, val chargeState: String = "",
    /** 保护板自报电量 %；协议未提供时为 null，界面显示未知而不是 0。 */
    val soc: Int? = null, val balancing: Boolean? = null,
    val error: String = "",
    val telemetryDevice: DeviceExternalDevice? = null, val connection: String = "DISCONNECTED",
    val vehicleAvailable: Boolean = false, val bluetoothSupported: Boolean = false, val locationRequired: Boolean = false,
    /** 外设页当前查看的槽位：controller / pack / meter / charger。 */
    val slot: String = "pack",
    /** 甲胄控制器的实时量；控制器没上报时为 null，界面显示未知而不是 0。 */
    val busVoltage: Double? = null,
    val busCurrent: Double? = null,
    val phaseCurrent: Double? = null,
    val fieldCurrent: Double? = null,
    val throttleVoltage: Double? = null,
    val motorRpm: Double? = null,
    val stale: Boolean = false, val lastDataAtMs: Long = 0, val lastDataLabel: String = "",
)

public data class DeviceHostSnapshot(
    val controller: JsonObject = JsonObject(emptyMap()), val controllerRevision: String = "",
    val gauge: JsonObject = JsonObject(emptyMap()), val inductive: JsonObject = JsonObject(emptyMap()),
    val external: DeviceExternalSnapshot = DeviceExternalSnapshot(),
    val meter: JsonObject = JsonObject(emptyMap()),
    val powerFormula: String = AndroidDeviceGaugeFormula.DEFAULT_POWER_FORMULA,
    val maxOutputCurrentA: Int = AndroidDeviceGaugeFormula.DEFAULT_MAX_OUTPUT_CURRENT_A,
    val maxRegenCurrentA: Int = AndroidDeviceGaugeFormula.DEFAULT_MAX_REGEN_CURRENT_A,
    val boostStyle: String = AndroidDeviceGaugeFormula.BOOST_STYLE_SUSTAINED,
    val boostThresholdA: Int = AndroidDeviceGaugeFormula.DEFAULT_BOOST_THRESHOLD_A,
    val nitroTimerEnabled: Boolean = false,
    val nitroCooldownSeconds: Int = AndroidDeviceGaugeFormula.DEFAULT_NITRO_COOLDOWN_SECONDS,
    val useGpsAbove45: Boolean = false, val gpsMode: String = "off",
    val foreground: Boolean = true, val gpsPermissionDenied: Boolean = false,
)
