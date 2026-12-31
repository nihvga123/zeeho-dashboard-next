package io.github.lswlc33.zeehowebnext

import io.github.lswlc33.zeehocoui.platform.DeviceExternalLog
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.round

/**
 * 甲胄控制器（DMX / 柯蒂斯）调参通道。
 *
 * 命令帧：0x60 | cmd | lenHi | lenLo | data
 * 162 握手（入：MTU 2B）→ 166 读 DCF 配置定义 → 163 读实时结构树 → 164 批量读值 → 165 批量写值。
 *
 * DNx 的 163 实时树里没有 CONFIG 参数（实测配置 0 项）。配置页保留原版小程序的 135 项，
 * 技术参数（id / 位号 / 换算 / 范围 / 读写属性）来自 166 回传的 DCF 定义并经 PC 解析生成
 * [ChiajouCatalog]；163 只用来提供实时监控项。
 *
 * 163/164 的载荷都是 MessagePack（小程序里用 msgpack5 的 decode），
 * 163 第一包只带总条数，之后一包一条 25 项的定长记录；164 回包是一串原始整数，
 * 与请求里的 id 顺序一一对应。字段含义照抄小程序 phraseParamsOne 与换算函数 R/B。
 */
internal enum class ChiajouPhase { IDLE, HANDSHAKE, DCF, TREE, VALUES }

/** 164/165 里 params_rang_length 对应的字节数，与小程序 y=[0,1,2,4] 完全一致。 */
private val CHIAJOU_RANG_BYTES = intArrayOf(0, 1, 2, 4)

/** DNx 的 164 一次最多回 4 个值。 */
private const val CHIAJOU_BATCH_SIZE = 4

/** 只对甲胄的读取调度使用：等回包时快速查看，空闲时慢下来但不退出。 */
private const val CHIAJOU_READ_TIMEOUT_MS = 1_500L
private const val CHIAJOU_MONITOR_INTERVAL_MS = 2_000L
/** 162 连续无回包时提前放弃并通知宿主重连，不再静默空等 20 秒。 */
private const val CHIAJOU_HANDSHAKE_TRIES = 12

private enum class ChiajouReadKind { PREFETCH, PRIORITY, MONITOR, REFRESH, SWITCH }

/** 参数树里一条记录里换算需要的字段（phraseParamsOne 的第 2~25 项）。 */
internal data class ChiajouSpec(
    val id: Int,
    val boolBit: Int,
    /** 0/1 数值型，2/3 位型（3 为反相位）。 */
    val dataType: Int,
    /** params_rang_length 原值，取值 0..3。 */
    val rang: Int,
    val readK: Double,
    val readB: Double,
    val writeK: Double,
    val writeB: Double,
    val min: Double,
    val max: Double,
    /** 小数位数：物理值按它四舍五入。 */
    val pointEffective: Int,
    val editMin: Double,
    val readable: Boolean,
    val writable: Boolean,
    /** 记录里第 25 项 index，用于组内排序。 */
    val seq: Int = 0,
    /** 记录里第 6 项的名称（控制器给的原文，多为英文）。 */
    val name: String = "",
    /** 记录里第 13 项 params_type，原厂按它分组。 */
    val groupType: Int = 0,
    /** 记录里第 10 项 lang_index，原厂用它查语言表，不是参数 id。 */
    val langIndex: Int = 0,
    /** 记录里第 9 项单位原文（E(e[8])）；固件没给就留空。 */
    val unit: String = "",
) {
    val isBit: Boolean get() = dataType == 2 || dataType == 3
    val invertedBit: Boolean get() = dataType == 3

    /** 164/165 载荷里的第二个 2 字节字段。 */
    val rangBytes: Int get() = if (rang in CHIAJOU_RANG_BYTES.indices) CHIAJOU_RANG_BYTES[rang] else 4

    companion object {
        /** 位型参数缺自己的记录时，用同 id 的数值型记录派生一份，寄存器还是同一份。 */
        fun bitFrom(base: ChiajouSpec, bit: Int): ChiajouSpec =
            base.copy(boolBit = bit, dataType = 2)
    }
}

/** 一条可显示的参数：中文名与分组按英文名查本机表，换算系数来自控制器回包。 */
internal data class ChiajouParam(val item: ChiajouItem, val spec: ChiajouSpec) {
    val key: Int get() = item.key
    val id: Int get() = item.id
    val name: String get() = item.name
    val group: String get() = item.group
    val unit: String get() = item.unit
    val kind: ChiajouKind get() = item.kind
    val isSwitch: Boolean get() = item.isSwitch
    val boolBit: Int get() = item.boolBit
    val writable: Boolean get() = spec.writable

    /** 上下限优先用控制器给的，缺失或反了就退回按默认值估的合理区间。 */
    val min: Double
        get() = if (spec.min < spec.max) spec.min else minOf(0.0, item.defaultValue)
    val max: Double
        get() = if (spec.min < spec.max) spec.max else maxOf(item.defaultValue * 2, 10.0)

    /** 物理值 = 原始值 * read_K + read_B，按 point_effective 位小数取整；位型取第 bool_bit 位。 */
    fun decode(raw: Int): Double {
        if (spec.isBit) {
            val bit = (raw ushr (boolBit and 31)) and 1
            val on = if (spec.invertedBit) bit == 0 else bit == 1
            return if (on) 1.0 else 0.0
        }
        var value = raw.toLong()
        if (spec.dataType == 1) {
            // 有符号量按 rang 的字节宽度做二补数还原，与小程序 R() 的补位取反一致。
            val bits = spec.rangBytes * 8
            if (bits in 1..31) {
                val mask = (1L shl bits) - 1
                val masked = value and mask
                val sign = 1L shl (bits - 1)
                value = if (masked and sign != 0L) masked - (mask + 1) else masked
            }
        }
        val physical = value * spec.readK + spec.readB
        if (abs(physical) < 1e-5) return 0.0
        val places = spec.pointEffective.coerceIn(0, 6)
        val scale = 10.0.pow(places)
        return round(physical * scale) / scale
    }

    /** 写入原始值：raw = 值 * write_K + write_B（与小程序 B() 一致）。 */
    fun encode(value: Double): Int {
        val encoded = value * spec.writeK + spec.writeB
        val rounded = if (encoded >= 0) round(encoded) else -round(abs(encoded))
        return rounded.toLong().toInt()
    }
}

/**
 * 同型号/同版本控制器的参数规格与监控换算。只存内存，进程重启后首次连接仍完整读取；
 * 自动重连命中后可直接恢复 135 项与六项监控的规格，不再下载 166 DCF、等待 163 参数树。
 */
internal data class ChiajouWarmProfile(
    val model: String,
    val nodeId: Int,
    val paramVersion: String,
    val paramBlockVersion: String,
    val protocolVersion: Int,
    val params: List<ChiajouParam>,
    val monitorParams: List<ChiajouParam>,
    val controllerModel: String,
    val dcfBytes: ByteArray = ByteArray(0),
)

/** 仪表页六项实时量：id 取自小程序仪表页的 monitor 列表。 */
internal enum class ChiajouMonitor(val label: String, val id: Int, val unit: String) {
    BUS_VOLTAGE("母线电压", 0x0448, "V"),
    BUS_CURRENT("母线电流", 0x0450, "A"),
    PHASE_CURRENT("相线峰值电流", 0x0458, "A"),
    FIELD_CURRENT("弱磁电流", 0x096E, "A"),
    THROTTLE("油门电压", 0x0442, "V"),
    MOTOR_RPM("电机转速", 0x0452, "rpm"),
}

internal data class ChiajouTuningState(
    val phase: ChiajouPhase = ChiajouPhase.IDLE,
    val message: String = "",
    val progress: Int = 0,
    /** 162/163 探测结论，给手机上的「控制器参数树诊断」页显示；不依赖 logcat。 */
    val diagnosis: String = "",
    /** 166 读回来的 DCF 定义文件原始字节，宿主会保存到应用外部目录供导出解析。 */
    val dcfBytes: ByteArray = ByteArray(0),
    val params: List<ChiajouParam> = emptyList(),
    val values: Map<Int, Double> = emptyMap(),
    /** 实时量原始换算值，键是参数 id。 */
    val monitor: Map<Int, Double> = emptyMap(),
    /** 实时量按语法归类后的物理值；没匹配到的项不出现，界面显示「—」。 */
    val monitorMetrics: Map<ChiajouMonitor, Double> = emptyMap(),
    /** 最近一次收到实时量回包的本机时间；控制器页用它判断数据是否新鲜。 */
    val monitorUpdatedAtMs: Long = 0L,
    val log: List<String> = emptyList(),
    val busy: Boolean = false,
    /** 每收到一次 165 回包就加一；界面靠它判断自己那条写完了没有。 */
    val writeSeq: Int = 0,
    /** 最近一次 165 的结果：true=已生效、false=设备明确拒绝、null=未等到明确回执。 */
    val writeOk: Boolean? = null,
    /** 调参握手失败时递增，宿主据此自动重新连接，而不是把“已连接”留在空白状态。 */
    val recoverySeq: Int = 0,
)

/** 页面与 BLE 会话之间的唯一通道；所有调用都在主线程。 */
internal object ChiajouTuningBus {
    private val mutable = MutableStateFlow(ChiajouTuningState())
    val state: StateFlow<ChiajouTuningState> = mutable.asStateFlow()

    private val writes = ArrayDeque<Pair<ChiajouParam, Double>>()
    private val refreshes = ArrayDeque<Int>()
    private val groupRequests = ArrayDeque<String>()
    private var treeRequested = false
    private var fullRefreshRequested = false
    /** 上次完整读到的控制器规格，供同一进程内的自动重连复用。 */
    internal var warmProfile: ChiajouWarmProfile? = null

    fun update(block: (ChiajouTuningState) -> ChiajouTuningState) { mutable.value = block(mutable.value) }

    fun log(line: String) {
        val next = (mutable.value.log + line).takeLast(60)
        mutable.value = mutable.value.copy(log = next)
        // 解析侧的结论也进手机内诊断日志，和原始收发排在同一条时间线上。
        DeviceExternalLog.append(
            java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date()),
            "控制器 解析", line,
        )
    }

    /** 新会话建立时保留界面上的上一轮值，只把阶段切回握手，避免断链重连时读数闪空、进度重走。 */
    fun attach() {
        writes.clear(); refreshes.clear(); treeRequested = false; fullRefreshRequested = false
        mutable.value = mutable.value.copy(
            phase = ChiajouPhase.HANDSHAKE,
            message = "正在握手",
            progress = 0,
            busy = false,
        )
    }

    fun detach() {
        writes.clear(); refreshes.clear(); treeRequested = false; fullRefreshRequested = false
        // 保留 values / params / 监控值供断开后查看；connected 另有 GATT 状态决定。
        mutable.value = mutable.value.copy(phase = ChiajouPhase.IDLE, message = "未连接", progress = 0, busy = false)
    }

    fun requestTree() {
        treeRequested = true
        fullRefreshRequested = true
        warmProfile = null
        mutable.value = mutable.value.copy(phase = ChiajouPhase.HANDSHAKE, message = "重新读取参数")
    }

    /** 控制器握手无响应时由会话触发；宿主收到后立即重连控制器。 */
    fun requestRecovery(reason: String) {
        log(reason)
        mutable.value = mutable.value.copy(message = reason, busy = false, recoverySeq = mutable.value.recoverySeq + 1)
    }

    /** 换车/换账号或改配另一台控制器时清掉上一台的显示值和规格缓存，避免串车。 */
    fun clearDisplayedData() {
        warmProfile = null
        writes.clear(); refreshes.clear(); groupRequests.clear()
        treeRequested = false; fullRefreshRequested = false
        mutable.value = ChiajouTuningState(message = "未连接")
    }

    fun requestWrite(param: ChiajouParam, value: Double) {
        writes.addLast(param to value)
        mutable.value = mutable.value.copy(busy = true, message = "待写入 ${param.name}")
    }

    /** 165 回包或超时后的结果；界面按 seq 变化确认自己那一项到底成没成。 */
    /** ok=null 表示没有等到设备明确回执（超时/未写入），不能冒充“设备拒绝”。 */
    fun reportWrite(ok: Boolean?, message: String) {
        mutable.value = mutable.value.copy(busy = false, message = message, writeSeq = mutable.value.writeSeq + 1, writeOk = ok)
    }

    fun requestRefresh(id: Int) { refreshes.addLast(id) }

    /** 进入参数组时只登记当前组名；会话读到它后只把该组排到读取队列前面。 */
    fun requestGroup(group: String) { groupRequests.addLast(group) }

    internal fun takeTreeRequest(): Boolean = treeRequested.also { treeRequested = false }

    internal fun takeFullRefreshRequest(): Boolean = fullRefreshRequested.also { fullRefreshRequested = false }

    internal fun takeWrite(): Pair<ChiajouParam, Double>? = writes.removeFirstOrNull()

    internal fun takeRefresh(): Int? = refreshes.removeFirstOrNull()

    internal fun takeGroupRequest(): String? {
        var latest: String? = null
        while (groupRequests.isNotEmpty()) latest = groupRequests.removeFirst()
        return latest
    }

    internal fun markIdle(message: String) {
        mutable.value = mutable.value.copy(phase = ChiajouPhase.IDLE, message = message, busy = false)
    }
}

// ---------- MessagePack 最小解码器 ----------

private class MpReader(private val bytes: ByteArray, private val rawStrings: Boolean = false) {
    private var at = 0

    val exhausted: Boolean get() = at >= bytes.size

    /** 一条通知里可能有多个连续编码的对象（表头 + 若干条记录），全部读出来。 */
    fun readAll(): List<Any?> {
        val out = ArrayList<Any?>()
        var guard = 0
        while (!exhausted && guard++ < 4096) {
            val before = at
            out.add(read())
            if (at == before) break
        }
        return out
    }

    fun read(): Any? {
        if (at >= bytes.size) return null
        val code = bytes[at++].toInt() and 0xFF
        return when {
            code <= 0x7F -> code.toLong()
            code >= 0xE0 -> (code - 0x100).toLong()
            code and 0xF0 == 0x80 -> readMap(code and 0x0F)
            code and 0xF0 == 0x90 -> readArray(code and 0x0F)
            code and 0xE0 == 0xA0 -> readText(code and 0x1F)
            code == 0xC0 -> null
            code == 0xC2 -> false
            code == 0xC3 -> true
            code == 0xC4 -> readBinary(u8())
            code == 0xC5 -> readBinary(u16())
            code == 0xC6 -> readBinary(u32().toInt())
            code == 0xCA -> Float.fromBits(s32()).toDouble()
            code == 0xCB -> Double.fromBits(s64())
            code == 0xCC -> u8().toLong()
            code == 0xCD -> u16().toLong()
            code == 0xCE -> u32()
            code == 0xCF -> s64()
            code == 0xD0 -> bytes[at++].toLong()
            code == 0xD1 -> s16()
            code == 0xD2 -> s32().toLong()
            code == 0xD3 -> s64()
            code == 0xD9 -> readText(u8())
            code == 0xDA -> readText(u16())
            code == 0xDB -> readText(u32().toInt())
            code == 0xDC -> readArray(u16())
            code == 0xDD -> readArray(u32().toInt())
            code == 0xDE -> readMap(u16())
            code == 0xDF -> readMap(u32().toInt())
            else -> null
        }
    }

    private fun u8(): Int = if (at < bytes.size) bytes[at++].toInt() and 0xFF else 0
    private fun u16(): Int = (u8() shl 8) or u8()
    private fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()
    private fun s16(): Long = u16().toShort().toLong()
    private fun s32(): Int = ((u16().toLong() shl 16) or u16().toLong()).toInt()
    private fun s64(): Long = (u32() shl 32) or u32()

    /** 握手包里的 DCF 记录是原始字节串，不能被 UTF-8 解码破坏，所以单独提供原始模式。 */
    private fun readText(size: Int): Any = if (rawStrings) readBinary(size) else readString(size)

    private fun readString(size: Int): String {
        if (at + size > bytes.size) { at = bytes.size; return "" }
        val text = String(bytes, at, size, Charsets.UTF_8)
        at += size
        return text
    }

    private fun readBinary(size: Int): ByteArray {
        val end = (at + size).coerceAtMost(bytes.size)
        val out = bytes.copyOfRange(at, end)
        at = end
        return out
    }

    private fun readArray(size: Int): List<Any?> {
        val count = size.coerceAtMost(bytes.size)
        val out = ArrayList<Any?>(count)
        repeat(count) { out.add(read()) }
        return out
    }

    private fun readMap(size: Int): Map<Any?, Any?> {
        val count = size.coerceAtMost(bytes.size)
        val out = LinkedHashMap<Any?, Any?>(count)
        repeat(count) { out[read()] = read() }
        return out
    }
}

private fun Any?.asLongOrNull(): Long? = when (this) {
    is Long -> this
    is Int -> toLong()
    is Double -> toLong()
    is Float -> toLong()
    is Boolean -> if (this) 1L else 0L
    else -> null
}

private fun Any?.asDoubleOrNull(): Double? = when (this) {
    is Long -> toDouble()
    is Int -> toDouble()
    is Double -> this
    is Float -> toDouble()
    else -> null
}

private fun Any?.asText(): String = this as? String ?: ""

// ---------- 参数树记录 ----------

/** 参数记录：node_type(1) + 25 项定长，索引对应小程序 phraseParamsOne。 */
private fun asParamRecord(value: List<Any?>): ChiajouSpec? {
    if (value.size < 25) return null
    if ((value[0].asLongOrNull() ?: -1L) != 1L) return null
    // 原厂 phraseParamsOne：node_type=e[0]，id=e[1]，name=e[5]，lang_index=e[9]，
    // level=e[11]，params_type=e[12]，data_type=e[13]，index=e[24]。
    // 早前把 e[9]（lang_index）当成参数 id，是"缺项 + 值串位 + 不可编辑"的根因。
    val id = value[1].asLongOrNull()?.toInt() ?: return null
    if (id < 0 || id > 0xFFFF) return null
    val readK = value[15].asDoubleOrNull() ?: 0.0
    val writeK = value[20].asDoubleOrNull() ?: 0.0
    return ChiajouSpec(
        id = id,
        boolBit = value[4].asLongOrNull()?.toInt()?.coerceIn(0, 31) ?: 0,
        dataType = value[13].asLongOrNull()?.toInt() ?: 0,
        rang = value[18].asLongOrNull()?.toInt() ?: 3,
        readK = if (readK == 0.0) 1.0 else readK,
        readB = value[16].asDoubleOrNull() ?: 0.0,
        writeK = if (writeK == 0.0) if (readK != 0.0) 1.0 / readK else 1.0 else writeK,
        writeB = value[21].asDoubleOrNull() ?: 0.0,
        min = value[6].asDoubleOrNull() ?: 0.0,
        max = value[7].asDoubleOrNull() ?: 0.0,
        pointEffective = value[14].asLongOrNull()?.toInt() ?: 0,
        editMin = value[10].asDoubleOrNull()?.takeIf { it > 0 } ?: 0.01,
        readable = (value[2].asLongOrNull() ?: 1L) != 0L,
        writable = (value[3].asLongOrNull() ?: 0L) != 0L,
        seq = value[24].asLongOrNull()?.toInt() ?: 0,
        name = value[5].asText(),
        groupType = value[12].asLongOrNull()?.toInt() ?: 0,
        langIndex = value[9].asLongOrNull()?.toInt() ?: 0,
        unit = value[8].asText().trim(),
    )
}

/** 界面键与 ChiajouItem.key 一致：同 id 的多个位型参数靠位号区分。 */
private fun ChiajouSpec.recordKey(): Long = (id.toLong() and 0xFFFFL) shl 5 or (boolBit.toLong() and 0x1FL)

/** 从一段 msgpack 里挑出所有参数记录（表头、分组节点、空包都丢掉）。 */
internal fun chiajouSpecsOf(values: Collection<Any?>): List<ChiajouSpec> {
    val out = ArrayList<ChiajouSpec>()
    fun walk(value: Any?) {
        when (value) {
            is List<*> -> {
                @Suppress("UNCHECKED_CAST")
                val list = value as List<Any?>
                val spec = asParamRecord(list)
                if (spec != null) { out.add(spec); return }
                list.forEach { walk(it) }
            }
            is Map<*, *> -> value.values.forEach { walk(it) }
        }
    }
    values.forEach { walk(it) }
    return out
}

/** 表头（第一包）里的总条数；拿不到就返回 0。 */
internal fun chiajouTreeTotal(value: Any?): Int {
    val number = when (value) {
        is List<*> -> if (value.size == 1) value[0].asLongOrNull() else null
        else -> value.asLongOrNull()
    }
    return number?.takeIf { it in 1..10000 }?.toInt() ?: 0
}

/** 164 回包：一串原始整数，顺序与请求的 id 一一对应。认不出的位置填 MIN_VALUE 占位。 */
internal fun chiajouNumbers(values: List<Any?>): List<Long> {
    val out = ArrayList<Long>()
    fun walk(value: Any?) {
        when (value) {
            null -> out.add(Long.MIN_VALUE)
            is List<*> -> value.forEach { walk(it) }
            else -> out.add(value.asLongOrNull() ?: Long.MIN_VALUE)
        }
    }
    values.forEach { walk(it) }
    return out
}

// ---------- 162 握手里的控制器 DCF 信息 ----------

/** 162 回包里的一条控制器信息；163 的请求载荷要带它的 nodeId。 */
private data class ChiajouDcf(
    val model: String,
    val nodeId: Int,
    val paramVersion: String,
    val paramBlockVersion: String,
    val protocolVersion: Int,
    val dcfFileLength: Int = 0,
    val limitFileLength: Int = 0,
)

/**
 * 解析 162 回包：msgpack 数组里偶数位是 DCF 记录（原始字节串），奇数位是 nodeId。
 * 原厂小程序读 SystemInfo 后，用 `01 + nodeId` 发 163 请求参数树；
 * 之前固定发 `01 00 00`，拿到的是另一棵(更多参数/数据记录)树，id 自然对不上配置表。
 */
private fun chiajouDcfRecords(payload: ByteArray): List<ChiajouDcf> {
    val roots = runCatching { MpReader(payload, rawStrings = true).readAll() }.getOrNull().orEmpty()
    val out = ArrayList<ChiajouDcf>()
    roots.forEach { root ->
        val list = root as? List<*> ?: return@forEach
        var i = 0
        while (i < list.size) {
            val record = list[i]
            val bytes = when (record) {
                is ByteArray -> record
                is String -> record.toByteArray(Charsets.ISO_8859_1)
                else -> null
            }
            val hasNodeId = list.getOrNull(i + 1) is Number
            val nodeId = (list.getOrNull(i + 1) as? Number)?.toInt() ?: 0
            if (bytes != null) parseChiajouDcf(bytes, nodeId)?.let { out.add(it) }
            // 实际 DNx 回包只有一条 DCF 记录、没有 nodeId，原厂也按 0 处理。
            i += if (hasNodeId) 2 else 1
        }
    }
    return out
}

private fun parseChiajouDcf(bytes: ByteArray, nodeId: Int): ChiajouDcf? {
    // KDS 记录用 | 分隔；普通 DCF 记录最少 54 字节，Model 在第 2..14 字节。
    // 实际 DNx 回包是 54 字节（校验在 52..53），不是 60 字节，旧代码要求 >=60 导致一直解析失败。
    if (bytes.isNotEmpty() && bytes.first() == '|'.code.toByte() && bytes.last() == '|'.code.toByte()) {
        val fields = String(bytes, Charsets.ISO_8859_1).trim('|').split('|')
        val model = fields.getOrNull(0).orEmpty().trim()
        if (model.isNotEmpty()) {
            return ChiajouDcf(model, nodeId, "", fields.getOrNull(5).orEmpty().trim(), 0)
        }
    }
    if (bytes.size >= 54) {
        fun ascii(from: Int, length: Int): String =
            String(bytes, from, length, Charsets.US_ASCII).trim { it == '\u0000' || it.isWhitespace() }
        val model = ascii(2, 12)
        if (model.isNotEmpty()) {
            val protocol = ((bytes[38].toInt() and 0xFF) shl 8) or (bytes[39].toInt() and 0xFF)
            val dcfLength = ((bytes[46].toInt() and 0xFF) shl 8) or (bytes[47].toInt() and 0xFF)
            val limitLength = ((bytes[50].toInt() and 0xFF) shl 8) or (bytes[51].toInt() and 0xFF)
            return ChiajouDcf(
                model = model,
                nodeId = nodeId,
                paramVersion = ascii(14, 8),
                paramBlockVersion = (bytes[1].toInt() and 0xFF).toString().padStart(4, '0'),
                protocolVersion = protocol,
                dcfFileLength = dcfLength,
                limitFileLength = limitLength,
            )
        }
    }
    return null
}

// ---------- 帧构造 ----------

/** 162 握手载荷：本机 MTU 500（0x01F4）。 */
private val HANDSHAKE_PAYLOAD = byteArrayOf(0x01, 0xF4.toByte())

private fun chiajouFrame(cmd: Int, payload: ByteArray): ByteArray {
    val out = ByteArray(4 + payload.size)
    out[0] = 0x60
    out[1] = cmd.toByte()
    out[2] = ((payload.size shr 8) and 0xFF).toByte()
    out[3] = (payload.size and 0xFF).toByte()
    payload.copyInto(out, 4)
    return out
}

private fun beInt16(value: Int): ByteArray = byteArrayOf(((value shr 8) and 0xFF).toByte(), (value and 0xFF).toByte())

private fun beInt32(value: Int): ByteArray = byteArrayOf(
    ((value shr 24) and 0xFF).toByte(), ((value shr 16) and 0xFF).toByte(),
    ((value shr 8) and 0xFF).toByte(), (value and 0xFF).toByte(),
)

private fun ByteArray.beInt32(at: Int): Int =
    ((this[at].toInt() and 0xFF) shl 24) or ((this[at + 1].toInt() and 0xFF) shl 16) or
        ((this[at + 2].toInt() and 0xFF) shl 8) or (this[at + 3].toInt() and 0xFF)

/** 回包可能带 4 字节头，也可能被精简成纯载荷；这里两种都认。 */
private fun chiajouSplit(bytes: ByteArray): Pair<Int, ByteArray>? {
    for (at in 0..(bytes.size - 4)) {
        if ((bytes[at].toInt() and 0xFF) != 0x60) continue
        val cmd = bytes[at + 1].toInt() and 0xFF
        if (cmd < 160 || cmd > 183) continue
        val length = ((bytes[at + 2].toInt() and 0xFF) shl 8) or (bytes[at + 3].toInt() and 0xFF)
        if (length == bytes.size - at - 4) return cmd to bytes.copyOfRange(at + 4, bytes.size)
    }
    return null
}

/** 164 请求/165 写入里的一条参数：id(2B) + 字节数(2B)。 */
private fun chunkOf(param: ChiajouParam): ByteArray = beInt16(param.id) + beInt16(param.spec.rangBytes)

// ---------- BLE 会话 ----------

internal class ChiajouSession : ExternalDeviceProtocol {
    private var phase = ChiajouPhase.HANDSHAKE
    private var handshakeTries = 0
    /** 手动“重新读取参数”必须重读 166/163，不能被上次规格缓存跳过。 */
    private var forceFullTree = false

    private val records = LinkedHashMap<Long, ChiajouSpec>()
    private var specsById: Map<Int, ChiajouSpec> = emptyMap()
    private var specsByBit: Map<Long, ChiajouSpec> = emptyMap()
    private var params: List<ChiajouParam> = emptyList()
    private val paramsByKey = HashMap<Int, ChiajouParam>()
    private var monitorParams: List<ChiajouParam> = emptyList()

    private var treeTotal = 0
    /** 162 回包解析出的主控制器节点；163 必须带它，不能固定写 0。 */
    private var controllerNodeId = 0
    private var controllerModel = ""
    private var treeSent = false
    private var treeSends = 0
    private var lastTreeSendAt = 0L
    private var lastTreePacketAt = 0L
    private var treeStartedAt = 0L
    /** 163 收到的记录包数（分组节点 + 参数节点都算），官方按包数对比 treeTotal。 */
    private var treeRecords = 0
    private val treeParamByType = IntArray(6)
    private val treeGroupByType = IntArray(6)
    /** 162 拿到的全部 DCF 节点；探针会逐个请求 163，找含官方配置参数的那棵树。 */
    private var probeNodes: List<ChiajouDcf> = emptyList()
    private var probeIndex = 0
    private var probeFirstRecords: LinkedHashMap<Long, ChiajouSpec>? = null
    private var probeFirstNodeId = 0
    private var probeFirstModel = ""
    private var probeBestRecords: LinkedHashMap<Long, ChiajouSpec>? = null
    private var probeBestNodeId = 0
    private var probeBestModel = ""
    private var probeBestMatched = 0
    private val probeReport = StringBuilder()
    /** 166 读 DCF 定义文件：控制器把配置文件分片推回来。 */
    private val dcfBuffer = ByteArrayOutputStream()
    private var dcfSent = false
    private var dcfSends = 0
    private var dcfStartedAt = 0L
    private var dcfLastPacketAt = 0L

    /** 配置值只按需读：当前组优先，没打开过组时后台补一遍；之后不再整表循环。 */
    private val priorityKeys = ArrayDeque<Int>()
    private val prefetchKeys = ArrayDeque<Int>()
    private var monitorBatches: List<List<ChiajouParam>> = emptyList()
    private var monitorBatchIndex = 0
    private var monitorCycleActive = false
    private var monitorCycleSuccesses = 0
    private var lastMonitorCycleAt = 0L
    private var awaitingResponse = false
    private var awaitingSince = 0L
    private var readCooldownUntil = 0L
    private var pendingReadKind: ChiajouReadKind? = null
    private var writePendingAt = 0L
    private var pendingBatch: List<ChiajouParam> = emptyList()
    private var pendingMonitor = false
    /** 位型参数写入前若还没读到旧值，先记下这条写入，读回寄存器后再发 165。 */
    private var switchWrite: Pair<ChiajouParam, Double>? = null
    private var switchReadAt = 0L
    /** 位型写入成功后，165 回包里才把这个值提交进 rawWords，失败不能污染本机基线。 */
    private var pendingBitRaw: Pair<Int, Int>? = null
    private val rawWords = HashMap<Int, Int>()
    private val metrics = HashMap<ChiajouMonitor, Double>()

    /**
     * 只影响甲胄会话：VALUES 阶段不再固定 1 秒空等。
     * 只要还有在途回包、当前组读取、后台补读或监控批次，就按 120ms 轻节拍查一次；
     * 全空时 250ms 一次，便于进入分组后半秒内接上新请求。没有请求时不会向 GATT 写任何字节。
     */
    override val pollIntervalMs: Long
        get() = when {
            phase != ChiajouPhase.VALUES -> 1_000L
            awaitingResponse || priorityKeys.isNotEmpty() || prefetchKeys.isNotEmpty() || monitorCycleActive -> 120L
            else -> 250L
        }

    init { ChiajouTuningBus.attach() }

    override fun initialFrames(): List<ByteArray> {
        phase = ChiajouPhase.HANDSHAKE
        handshakeTries = 0
        resetTreeState()
        return listOf(chiajouFrame(162, HANDSHAKE_PAYLOAD))
    }

    override fun nextPollFrames(): List<ByteArray> {
        if (ChiajouTuningBus.takeTreeRequest()) {
            phase = ChiajouPhase.HANDSHAKE
            handshakeTries = 0
            forceFullTree = ChiajouTuningBus.takeFullRefreshRequest()
            resetTreeState()
        }
        return when (phase) {
            ChiajouPhase.HANDSHAKE -> {
                handshakeTries++
                if (handshakeTries > CHIAJOU_HANDSHAKE_TRIES) {
                    phase = ChiajouPhase.IDLE
                    ChiajouTuningBus.requestRecovery("控制器无响应（162 未回包），正在重新连接")
                    emptyList()
                } else listOf(chiajouFrame(162, HANDSHAKE_PAYLOAD))
            }
            // 先读 166 的 DCF 定义文件（配置参数的 id/系数/范围都在里面），再探测 163 参数树。
            ChiajouPhase.DCF -> dcfPoll()
            // 树的整包是一次性推完的：只发一次 163，之后等通知把记录推齐，中途不重发。
            ChiajouPhase.TREE -> treePoll()
            ChiajouPhase.VALUES -> { expirePendingWrite(); nextValueFrame() }
            ChiajouPhase.IDLE -> emptyList()
        }
    }

    /** 165 没有回包时最多等 3 秒：超时明确判失败，不能让界面一直停在「写入中」。 */
    private fun expirePendingWrite() {
        if (writePendingAt <= 0L) return
        if (System.currentTimeMillis() - writePendingAt <= 3_000L) return
        writePendingAt = 0L
        awaitingResponse = false
        awaitingSince = 0L
        pendingMonitor = false
        pendingReadKind = null
        pendingBatch = emptyList()
        pendingBitRaw = null
        ChiajouTuningBus.reportWrite(null, "未确认（设备超时）")
    }

    private fun resetTreeState() {
        records.clear()
        specsById = emptyMap()
        specsByBit = emptyMap()
        params = emptyList()
        paramsByKey.clear()
        monitorParams = emptyList()
        rawWords.clear()
        metrics.clear()
        treeTotal = 0
        treeSent = false
        treeSends = 0
        lastTreeSendAt = 0L
        lastTreePacketAt = 0L
        treeStartedAt = 0L
        treeRecords = 0
        treeParamByType.fill(0)
        treeGroupByType.fill(0)
        priorityKeys.clear()
        prefetchKeys.clear()
        monitorBatches = emptyList()
        monitorBatchIndex = 0
        monitorCycleActive = false
        monitorCycleSuccesses = 0
        lastMonitorCycleAt = 0L
        awaitingResponse = false
        awaitingSince = 0L
        readCooldownUntil = 0L
        pendingReadKind = null
        writePendingAt = 0L
        pendingBatch = emptyList()
        pendingMonitor = false
        switchWrite = null
        switchReadAt = 0L
        pendingBitRaw = null
    }

    /** 原厂小程序 163 载荷是「类型 01 + 控制器 nodeId」各 1 字节。 */
    private fun treeFrame(): ByteArray =
        chiajouFrame(163, byteArrayOf(0x01, (controllerNodeId and 0xFF).toByte()))

    /** 166 读控制器 DCF 定义文件：文件头 4 字节是总长度，后面分片推送。 */
    private fun dcfPoll(): List<ByteArray> {
        val now = System.currentTimeMillis()
        if (!dcfSent) {
            dcfSent = true
            dcfSends = 1
            dcfStartedAt = now
            dcfLastPacketAt = now
            ChiajouTuningBus.log("166 开始读取 DCF 定义文件")
            return listOf(chiajouFrame(166, ByteArray(0)))
        }
        if (dcfBuffer.size() == 0) {
            if (now - dcfStartedAt > 3_000L && dcfSends < 2) {
                dcfSends++
                dcfStartedAt = now
                ChiajouTuningBus.log("166 DCF 无数据，重发第 $dcfSends 次")
                return listOf(chiajouFrame(166, ByteArray(0)))
            }
            if (now - dcfStartedAt > 9_000L) {
                finishDcfRead("未收到 DCF 定义文件")
            }
            return emptyList()
        }
        if (now - dcfLastPacketAt > 2_000L || now - dcfStartedAt > 15_000L) {
            finishDcfRead("")
        }
        return emptyList()
    }

    private fun onDcf(payload: ByteArray) {
        if (phase != ChiajouPhase.DCF || payload.isEmpty()) return
        if (payload.size == 1 && payload[0] == 0xFF.toByte()) {
            finishDcfRead("控制器返回 0xFF")
            return
        }
        dcfBuffer.write(payload)
        dcfLastPacketAt = System.currentTimeMillis()
        ChiajouTuningBus.update { it.copy(message = "已读取 DCF 定义 ${dcfBuffer.size()} 字节") }
    }

    private fun finishDcfRead(note: String) {
        val raw = dcfBuffer.toByteArray()
        val declared = if (raw.size >= 4) {
            (raw[0].toInt() and 0xFF) or ((raw[1].toInt() and 0xFF) shl 8) or
                ((raw[2].toInt() and 0xFF) shl 16) or ((raw[3].toInt() and 0xFF) shl 24)
        } else 0
        probeReport.append("DCF 定义文件：收到 ${raw.size} 字节")
        if (declared > 0) probeReport.append("，声明总长度 $declared")
        if (note.isNotBlank()) probeReport.append("（$note）")
        probeReport.append("\n")
        android.util.Log.i("ChiajouProbe", "dcf file bytes=${raw.size} declared=$declared note=$note")
        resetTreeState()
        phase = ChiajouPhase.TREE
        ChiajouTuningBus.update {
            it.copy(
                phase = ChiajouPhase.TREE, progress = 0,
                diagnosis = probeReport.toString(),
                dcfBytes = raw,
                message = if (probeNodes.size > 1) "正在探测控制器参数树 1/${probeNodes.size}" else "正在读取参数结构",
            )
        }
    }

    /**
     * 探测当前 DCF 节点：官方按「收到记录包数 >= treeTotal」判断读完，并给 15 秒总超时；
     * 之前用参数记录数对比 treeTotal（没算分组节点）、只等 1.5 秒空闲，可能在配置段之前就提前收尾。
     */
    private fun treePoll(): List<ByteArray> {
        val now = System.currentTimeMillis()
        if (!treeSent) {
            treeSent = true
            treeSends = 1
            lastTreeSendAt = now
            treeStartedAt = now
            return listOf(treeFrame())
        }
        if (treeRecords == 0) {
            // 一条记录都没收到：3 秒重发一次，最多 3 次，总计 9 秒后换下一个节点。
            if (now - lastTreeSendAt > 3_000L && treeSends < 3) {
                treeSends++
                lastTreeSendAt = now
                return listOf(treeFrame())
            }
            if (now - treeStartedAt > 9_000L) {
                return finishProbeNode("超时未回传参数树")
            }
            return emptyList()
        }
        val idle = now - lastTreePacketAt
        val done = (treeTotal > 0 && treeRecords >= treeTotal) || idle > 4_000L || now - treeStartedAt > 15_000L
        if (!done) return emptyList()
        return finishProbeNode(if (treeTotal > 0 && treeRecords >= treeTotal) "" else "超时结束")
    }

    private fun countMatched(recs: Map<Long, ChiajouSpec>): Int {
        val byId = recs.values.filter { !it.isBit }.sortedBy { it.seq }.associateBy { it.id }
        val byBit = recs.values.filter { it.isBit }.sortedBy { it.seq }
            .associateBy { (it.id.toLong() shl 5) or (it.boolBit.toLong() and 0x1F) }
        var count = 0
        ChiajouCatalog.groups.forEach { group ->
            group.items.forEach { item ->
                val spec = when {
                    item.isSwitch -> byBit[(item.id.toLong() shl 5) or (item.boolBit.toLong() and 0x1F)]
                        ?: byId[item.id]?.let { ChiajouSpec.bitFrom(it, item.boolBit) }
                    else -> byId[item.id]?.takeIf { !it.isBit }
                }
                if (spec != null) count++
            }
        }
        return count
    }

    private fun finishProbeNode(note: String): List<ByteArray> {
        val matched = countMatched(records)
        val line = "node=$controllerNodeId model=$controllerModel total=$treeTotal packets=$treeRecords " +
            "params=${treeParamByType.joinToString("/")} groups=${treeGroupByType.joinToString("/")} matched=$matched" +
            if (note.isNotBlank()) " note=$note" else ""
        android.util.Log.i("ChiajouProbe", line)
        ChiajouTuningBus.log("163探针 $line")
        probeReport.append("节点 ${controllerNodeId}（${controllerModel}）：记录 ${treeRecords}/${treeTotal}，配置 ${treeParamByType[1]}，监控 ${treeParamByType[2]}，故障 ${treeParamByType[3]}，系统 ${treeParamByType[4]}，分组 ${treeGroupByType.sum()}，163 配置项命中 ${matched}")
        if (note.isNotBlank()) probeReport.append("（$note）")
        probeReport.append("\n")
        ChiajouTuningBus.update { it.copy(diagnosis = probeReport.toString()) }
        if (probeFirstRecords == null) {
            probeFirstRecords = LinkedHashMap(records)
            probeFirstNodeId = controllerNodeId
            probeFirstModel = controllerModel
        }
        if (matched > probeBestMatched) {
            probeBestMatched = matched
            probeBestRecords = LinkedHashMap(records)
            probeBestNodeId = controllerNodeId
            probeBestModel = controllerModel
        }
        // 163 若确实带 CONFIG 段，命中达到 50 就选中它做监控来源；配置页仍由 DCF 定义提供。
        if (matched >= 50) {
            ChiajouTuningBus.log("163探针 选中 node=$controllerNodeId（163 配置项命中 $matched 项）")
            probeReport.append("→ 选中该节点做监控（163 配置项命中 ${matched} 项）\n")
            finishTree("")
            return nextValueFrame()
        }
        if (probeIndex + 1 < probeNodes.size) {
            probeIndex++
            val next = probeNodes[probeIndex]
            controllerNodeId = next.nodeId
            controllerModel = next.model
            resetTreeState()
            phase = ChiajouPhase.TREE
            ChiajouTuningBus.update {
                it.copy(
                    phase = ChiajouPhase.TREE, progress = 0,
                    message = "正在探测控制器参数树 ${probeIndex + 1}/${probeNodes.size}",
                )
            }
            return emptyList()
        }
        if (probeBestMatched > 0) {
            ChiajouTuningBus.log("163探针 所有节点探测完，选命中最多 node=$probeBestNodeId（$probeBestMatched 项）")
            probeReport.append("→ 所有节点探测完，选命中最多节点 $probeBestNodeId（${probeBestMatched} 项）\n")
            val best = probeBestRecords
            resetTreeState()
            if (best != null) records.putAll(best)
            controllerNodeId = probeBestNodeId
            controllerModel = probeBestModel
            finishTree("")
            return nextValueFrame()
        }
        // 所有节点都没带 CONFIG：这是 DNx 的实测情况。配置页改用 DCF 定义，163 仍然提供监控项。
        ChiajouTuningBus.log("163探针 所有节点均未含配置项，使用第一棵树的监控项 node=$probeFirstNodeId")
        probeReport.append("→ 163 实时树不含 CONFIG 参数，配置页使用 DCF 定义\n")
        val fallback = probeFirstRecords
        resetTreeState()
        if (fallback != null) records.putAll(fallback)
        controllerNodeId = probeFirstNodeId
        controllerModel = probeFirstModel
        finishTree("")
        return nextValueFrame()
    }

    private fun nextValueFrame(): List<ByteArray> {
        var now = System.currentTimeMillis()
        expirePendingWrite()
        if (awaitingResponse) {
            // 写指令由 expirePendingWrite 按 3 秒处理；其余 164 读取统一 1.5 秒超时。
            if (writePendingAt > 0L) return emptyList()
            if (now - awaitingSince < CHIAJOU_READ_TIMEOUT_MS) return emptyList()
            handleReadTimeout(now)
        }
        if (now < readCooldownUntil) return emptyList()

        ChiajouTuningBus.takeGroupRequest()?.let { group ->
            // 换组时，把上一组还没发出的项目还给后台补读队列，优先读新打开的组。
            while (priorityKeys.isNotEmpty()) prefetchKeys.addLast(priorityKeys.removeFirst())
            val items = ChiajouCatalog.groups.firstOrNull { it.name == group }?.items.orEmpty()
            items.forEach { item ->
                if (paramsByKey.containsKey(item.key)) {
                    prefetchKeys.remove(item.key)
                    priorityKeys.addLast(item.key)
                }
            }
            ChiajouTuningBus.log("优先读取分组 $group（${items.size} 项）")
        }

        ChiajouTuningBus.takeWrite()?.let { (param, value) ->
            if (param.spec.isBit && rawWords[param.id] == null) {
                // 没读到旧值就按 0 基线改位，会顺手改掉同寄存器的其它开关位；先读一次。
                switchWrite = param to value
                switchReadAt = 0L
                ChiajouTuningBus.log("位型参数先读旧值 ${param.name}(${param.id}) 再写入")
            } else {
                return sendWrite(param, value)
            }
        }
        switchWrite?.let { (param, value) ->
            if (rawWords[param.id] != null) {
                switchWrite = null
                return sendWrite(param, value)
            }
            if (switchReadAt == 0L) {
                switchReadAt = now
                return sendRead(listOf(param), monitor = false, kind = ChiajouReadKind.SWITCH)
            }
            if (now - switchReadAt > 2_000L) {
                switchWrite = null
                ChiajouTuningBus.reportWrite(null, "未确认（当前值未知，未写入）")
                ChiajouTuningBus.log("位型参数读旧值超时 ${param.name}(${param.id})")
            }
            return emptyList()
        }
        ChiajouTuningBus.takeRefresh()?.let { key ->
            val param = paramsByKey[key] ?: return@let
            return sendRead(listOf(param), monitor = false, kind = ChiajouReadKind.REFRESH)
        }

        takeReadBatch(priorityKeys)?.let { return sendRead(it, monitor = false, kind = ChiajouReadKind.PRIORITY) }

        now = System.currentTimeMillis()
        if (!monitorCycleActive && monitorBatches.isNotEmpty() &&
            (lastMonitorCycleAt == 0L || now - lastMonitorCycleAt >= CHIAJOU_MONITOR_INTERVAL_MS)) {
            monitorBatchIndex = 0
            monitorCycleActive = true
            monitorCycleSuccesses = 0
            lastMonitorCycleAt = now
        }
        if (monitorCycleActive) {
            val batch = monitorBatches.getOrNull(monitorBatchIndex)
            if (batch != null) {
                monitorBatchIndex++
                if (monitorBatchIndex >= monitorBatches.size) {
                    monitorCycleActive = false
                    monitorBatchIndex = 0
                }
                return sendRead(batch, monitor = true, kind = ChiajouReadKind.MONITOR)
            }
            monitorCycleActive = false
            monitorBatchIndex = 0
        }

        takeReadBatch(prefetchKeys)?.let { return sendRead(it, monitor = false, kind = ChiajouReadKind.PREFETCH) }
        return emptyList()
    }

    private fun takeReadBatch(queue: ArrayDeque<Int>): List<ChiajouParam>? {
        if (queue.isEmpty()) return null
        val batch = ArrayList<ChiajouParam>(CHIAJOU_BATCH_SIZE)
        while (batch.size < CHIAJOU_BATCH_SIZE && queue.isNotEmpty()) {
            paramsByKey[queue.removeFirst()]?.let { batch.add(it) }
        }
        return batch.takeIf { it.isNotEmpty() }
    }

    private fun sendRead(batch: List<ChiajouParam>, monitor: Boolean, kind: ChiajouReadKind): List<ByteArray> {
        if (batch.isEmpty()) return emptyList()
        pendingBatch = batch
        pendingMonitor = monitor
        pendingReadKind = kind
        awaitingResponse = true
        awaitingSince = System.currentTimeMillis()
        writePendingAt = 0L
        pendingBitRaw = null
        val payload = batch.fold(ByteArray(0)) { acc, p -> acc + chunkOf(p) }
        return listOf(chiajouFrame(164, payload))
    }

    private fun sendWrite(param: ChiajouParam, value: Double): List<ByteArray> {
        pendingBatch = listOf(param)
        pendingMonitor = false
        pendingReadKind = null
        awaitingResponse = true
        awaitingSince = System.currentTimeMillis()
        writePendingAt = awaitingSince
        pendingBitRaw = null
        return listOf(writeFrame(param, value))
    }

    private fun handleReadTimeout(now: Long) {
        val kind = pendingReadKind
        val lost = pendingBatch
        val wasMonitor = pendingMonitor
        awaitingResponse = false
        awaitingSince = 0L
        pendingReadKind = null
        pendingBatch = emptyList()
        pendingMonitor = false
        readCooldownUntil = now + 400L
        if (!wasMonitor && lost.isNotEmpty()) {
            ChiajouTuningBus.log("164 读取超时 ${kind?.name ?: "?"} ${lost.size} 项")
        }
        if (!wasMonitor && lost.isNotEmpty()) {
            // 不让一次超时把这几项永久丢掉。读取失败的组优先项退到后台补读，不抢监控和写入。
            if (kind == ChiajouReadKind.PREFETCH || kind == ChiajouReadKind.PRIORITY) {
                lost.asReversed().forEach { prefetchKeys.addFirst(it.key) }
            }
        }
    }

    private fun writeFrame(param: ChiajouParam, value: Double): ByteArray {
        val raw = if (param.spec.isBit) {
            val base = rawWords[param.id] ?: 0
            val on = value != 0.0
            val bit = if (param.spec.invertedBit) !on else on
            if (bit) base or (1 shl (param.boolBit and 31)) else base and (1 shl (param.boolBit and 31)).inv()
        } else {
            val encoded = param.encode(value)
            rawWords[param.id] = encoded
            encoded
        }
        if (param.spec.isBit) pendingBitRaw = param.id to raw
        ChiajouTuningBus.log("写入 ${param.name}(${param.id}) = $value → raw $raw")
        return chiajouFrame(165, chunkOf(param) + beInt32(raw))
    }

    override fun onNotification(bytes: ByteArray): List<ExternalReading> {
        val (cmd, payload) = chiajouSplit(bytes) ?: return emptyList()
        when (cmd) {
            162 -> onHandshake(payload)
            163 -> onTree(payload)
            164 -> onValues(payload)
            165 -> onWrite(payload)
            166 -> onDcf(payload)
        }
        return emptyList()
    }

    private fun onHandshake(payload: ByteArray) {
        if (phase != ChiajouPhase.HANDSHAKE && phase != ChiajouPhase.IDLE) return
        // 先读控制器信息：后面的 163 要带这里的 nodeId，否则会拿到另一棵树。
        val records = if (payload.isNotEmpty()) chiajouDcfRecords(payload) else emptyList()
        val nodes = if (records.isNotEmpty()) {
            val main = records.first()
            ChiajouTuningBus.log("162 控制器 ${main.model} node=${main.nodeId} block=${main.paramBlockVersion} param=${main.paramVersion} proto=${main.protocolVersion}" +
                if (records.size > 1) "，共 ${records.size} 条DCF" else "")
            if (records.size > 1) {
                ChiajouTuningBus.log("162 其余节点: " + records.drop(1).joinToString(", ") { "${it.model}#${it.nodeId}" })
            }
            android.util.Log.i("ChiajouProbe", "dcf " + records.joinToString("; ") {
                "${it.model}#node${it.nodeId}#block${it.paramBlockVersion}#param${it.paramVersion}#proto${it.protocolVersion}"
            })
            records.distinctBy { it.nodeId }
        } else {
            ChiajouTuningBus.log("162 未解出 DCF（${payload.size}B），按 node=0 请求参数树")
            android.util.Log.i("ChiajouProbe", "dcf 未解析出节点，fallback node=0")
            listOf(ChiajouDcf("?", 0, "", "", 0))
        }
        probeNodes = nodes
        probeIndex = 0
        probeFirstRecords = null
        probeBestRecords = null
        probeBestMatched = 0
        val main = nodes.first()
        controllerNodeId = main.nodeId
        controllerModel = main.model
        probeReport.clear()
        if (records.isNotEmpty()) {
            probeReport.append("控制器：${main.model}  node=${main.nodeId}\n")
            probeReport.append("DCF 节点 ${nodes.size} 个：\n")
            nodes.forEach {
                probeReport.append("  ${it.model}  node=${it.nodeId}  block=${it.paramBlockVersion}  param=${it.paramVersion}  proto=${it.protocolVersion}  dcf=${it.dcfFileLength}\n")
            }
        } else {
            probeReport.append("162 未解析出 DCF，按 node=0 探测\n")
        }
        // 自动重连优先复用上一轮的规格；手动“重新读取参数” forceFullTree 强制走完整读取。
        val cached = ChiajouTuningBus.warmProfile
        val warmNode = if (!forceFullTree && cached != null) nodes.firstOrNull { it.sameAs(cached) } else null
        if (cached != null && warmNode != null) {
            applyWarmProfile(cached, nodes, warmNode)
            return
        }
        forceFullTree = false
        dcfBuffer.reset()
        dcfSent = false
        dcfSends = 0
        dcfStartedAt = 0L
        dcfLastPacketAt = 0L
        resetTreeState()
        phase = ChiajouPhase.DCF
        ChiajouTuningBus.update {
            it.copy(
                phase = ChiajouPhase.DCF, progress = 0,
                diagnosis = probeReport.toString(),
                dcfBytes = ByteArray(0),
                message = "正在读取控制器配置定义",
            )
        }
    }

    private fun ChiajouDcf.sameAs(profile: ChiajouWarmProfile): Boolean = model == profile.model && nodeId == profile.nodeId &&
        paramVersion == profile.paramVersion && paramBlockVersion == profile.paramBlockVersion && protocolVersion == profile.protocolVersion

    private fun applyWarmProfile(profile: ChiajouWarmProfile, nodes: List<ChiajouDcf>, node: ChiajouDcf) {
        probeNodes = nodes
        controllerNodeId = node.nodeId
        controllerModel = profile.controllerModel.ifBlank { node.model }
        probeReport.append("→ 复用上次参数规格与监控换算（跳过 166 DCF 与 163 参数树）\n")
        ChiajouTuningBus.log("162 命中缓存 ${node.model} node=${node.nodeId}；复用参数规格，跳过 166/163")
        resetTreeState()
        params = profile.params
        paramsByKey.clear(); params.forEach { paramsByKey[it.key] = it }
        monitorParams = profile.monitorParams
        monitorBatches = monitorParams.chunked(CHIAJOU_BATCH_SIZE)
        monitorBatchIndex = 0
        monitorCycleActive = false
        monitorCycleSuccesses = 0
        lastMonitorCycleAt = 0L
        params.forEach { prefetchKeys.addLast(it.key) }
        phase = ChiajouPhase.VALUES
        ChiajouTuningBus.update {
            it.copy(
                phase = ChiajouPhase.VALUES,
                params = params,
                progress = params.size,
                diagnosis = probeReport.toString(),
                dcfBytes = profile.dcfBytes,
                message = "参数已就绪，正在刷新",
            )
        }
        ChiajouTuningBus.log("缓存恢复：配置 ${params.size} 项，实时量 ${monitorParams.size} 项 / ${monitorBatches.size} 批")
    }

    private fun onTree(payload: ByteArray) {
        if (payload.isEmpty()) return
        val roots = runCatching { MpReader(payload).readAll() }.getOrNull()
        if (roots.isNullOrEmpty()) {
            ChiajouTuningBus.log("163 未解出 msgpack（${payload.size}B）")
            return
        }
        lastTreePacketAt = System.currentTimeMillis()
        var added = 0
        roots.forEach { root ->
            val list = root as? List<*> ?: return@forEach
            val first = list.getOrNull(0).asLongOrNull()
            // 第一包只有一个数字：总记录包数。分组节点和参数节点都会各占一包，必须一起计数。
            if (list.size == 1 && first != null) {
                if (treeTotal == 0 && first in 1..10000) treeTotal = first.toInt()
                return@forEach
            }
            val nodeType = first ?: return@forEach
            val type = list.getOrNull(12).asLongOrNull()?.toInt() ?: 0
            when (nodeType) {
                0L -> {
                    if (type in treeGroupByType.indices) treeGroupByType[type]++
                    treeRecords++
                }
                1L -> {
                    if (type in treeParamByType.indices) treeParamByType[type]++
                    treeRecords++
                    val spec = asParamRecord(list)
                    if (spec != null && records.put(spec.recordKey(), spec) == null) added++
                }
            }
        }
        if (treeRecords > 0) {
            ChiajouTuningBus.update {
                it.copy(
                    phase = ChiajouPhase.TREE,
                    progress = treeRecords,
                    message = if (treeTotal > 0) "已读取 $treeRecords/$treeTotal 条参数" else "已读取 $treeRecords 条参数",
                )
            }
        }
    }

    /**
     * 配置页回到原版 135 项；每一项的 id、位号、读写系数、范围和读写属性来自控制器
     * 166 回传、在 PC 上解析后生成的 DCF 定义表。
     * 163 实时树当前只有监控/故障/系统参数，这里只从它取监控项的换算系数，不再拿它拼配置页。
     */
    private fun finishTree(note: String) {
        // 同 id 多条时按序号取第一条，保证每组系数稳定（只用于实时监控）。
        specsById = records.values.filter { !it.isBit }.sortedBy { it.seq }.associateBy { it.id }
        specsByBit = records.values.filter { it.isBit }.sortedBy { it.seq }.associateBy { (it.id.toLong() shl 5) or (it.boolBit.toLong() and 0x1F) }
        val resolved = ChiajouCatalog.definitions.map { ChiajouParam(it.item, it.spec) }
        params = resolved
        paramsByKey.clear()
        resolved.forEach { paramsByKey[it.key] = it }
        monitorParams = ChiajouMonitor.values().mapNotNull { metric ->
            val spec = specsById[metric.id]
                ?: records.values.firstOrNull { it.id == metric.id && !it.isBit }
                ?: monitorFallbackSpec(metric)
                ?: return@mapNotNull null
            val item = ChiajouCatalog.byId[metric.id]?.firstOrNull { !it.isSwitch } ?: syntheticItem(metric)
            ChiajouParam(item, spec)
        }
        monitorBatches = monitorParams.chunked(CHIAJOU_BATCH_SIZE)
        monitorBatchIndex = 0
        monitorCycleActive = false
        monitorCycleSuccesses = 0
        lastMonitorCycleAt = 0L
        priorityKeys.clear()
        prefetchKeys.clear()
        resolved.forEach { prefetchKeys.addLast(it.key) }
        awaitingResponse = false
        awaitingSince = 0L
        pendingReadKind = null
        pendingBatch = emptyList()
        pendingMonitor = false
        switchWrite = null
        switchReadAt = 0L
        phase = ChiajouPhase.VALUES
        val configCount = resolved.size
        val configWritable = resolved.count { it.writable }
        probeReport.append("配置页：原版 $configCount 项显示，技术参数来自 DCF（可写 $configWritable 项），不依赖 163 实时树\n")
        ChiajouTuningBus.update {
            it.copy(
                phase = ChiajouPhase.VALUES,
                params = params,
                progress = params.size,
                diagnosis = probeReport.toString(),
                message = note.ifBlank { "参数已就绪" },
            )
        }
        ChiajouTuningBus.log("原版配置表 $configCount 项（可写 $configWritable），后台补读 ${prefetchKeys.size} 项；实时量 ${monitorParams.size} 项 / ${monitorBatches.size} 批")
        ChiajouTuningBus.log("控制器 $controllerModel node=$controllerNodeId")
        if (monitorParams.size < ChiajouMonitor.values().size) {
            ChiajouTuningBus.warmProfile = null
            ChiajouTuningBus.requestRecovery("监控规格不完整（${monitorParams.size}/${ChiajouMonitor.values().size}），正在重新初始化")
        } else {
            rememberWarmProfile()
        }
    }

    private fun rememberWarmProfile() {
        // 只有六项监控都拿到了规格才缓存，残缺的树下次仍会重新读。
        if (monitorParams.size < ChiajouMonitor.values().size) return
        val node = probeNodes.firstOrNull { it.nodeId == controllerNodeId } ?: return
        ChiajouTuningBus.warmProfile = ChiajouWarmProfile(
            model = node.model,
            nodeId = node.nodeId,
            paramVersion = node.paramVersion,
            paramBlockVersion = node.paramBlockVersion,
            protocolVersion = node.protocolVersion,
            params = params,
            monitorParams = monitorParams,
            controllerModel = controllerModel,
            dcfBytes = ChiajouTuningBus.state.value.dcfBytes.copyOf(),
        )
    }

    /** 实时量用语义名造一条只读项，和参数树里的同 id 条目分开显示。 */
    private fun syntheticItem(metric: ChiajouMonitor): ChiajouItem = ChiajouItem(
        id = metric.id, boolBit = 0, name = metric.label, group = "实时监控",
        kind = ChiajouKind.NUMBER, unit = metric.unit, options = emptyList(), defaultValue = 0.0,
    )

    /**
     * 原版仪表固定六项里的后两项（0x0450 母线电流、0x096E 弱磁电流）不在当前 DNx 的
     * 163 树和 DCF monitor 段里，但原版怠速就能显示 0A，说明必须按固定 ID 直接读。
     * 这两项按同一电流通道的 16 位有符号、0.1 A 原始单位换算；无电流时原始 0 会正确显示 0.0A。
     * 0x0448 / 0x0442 / 0x0452 / 0x0458 继续使用 163 树给出的规格，不改现有换算。
     */
    private fun monitorFallbackSpec(metric: ChiajouMonitor): ChiajouSpec? = when (metric) {
        ChiajouMonitor.BUS_CURRENT, ChiajouMonitor.FIELD_CURRENT -> ChiajouSpec(
            id = metric.id, boolBit = 0, dataType = 1, rang = 2,
            readK = 0.1, readB = 0.0, writeK = 10.0, writeB = 0.0,
            min = -3276.8, max = 3276.7, pointEffective = 1, editMin = 0.1,
            readable = true, writable = false, seq = 0, name = metric.label,
            groupType = 2, langIndex = 0, unit = metric.unit,
        )
        else -> null
    }

    private fun onValues(payload: ByteArray) {
        val batch = pendingBatch
        if (batch.isEmpty() || payload.isEmpty()) return
        val isMonitor = pendingMonitor
        val kind = pendingReadKind
        val numbers = runCatching {
            chiajouNumbers(MpReader(payload).readAll())
        }.getOrNull().orEmpty()
        // 兜底：个别固件直接回 4 字节原始整数，按请求顺序对齐。
        val raw = when {
            numbers.size >= batch.size -> numbers
            payload.size == batch.size * 4 -> List(batch.size) { payload.beInt32(it * 4).toLong() }
            else -> numbers
        }
        if (raw.isEmpty()) {
            clearPendingRead()
            if (kind == ChiajouReadKind.PREFETCH || kind == ChiajouReadKind.PRIORITY) {
                batch.asReversed().forEach { prefetchKeys.addFirst(it.key) }
            }
            ChiajouTuningBus.log("164 回包无法解析（${batch.size} 项），稍后重试")
            return
        }
        val values = HashMap<Int, Double>()
        val monitor = HashMap<Int, Double>()
        batch.forEachIndexed { index, param ->
            val value = raw.getOrNull(index) ?: return@forEachIndexed
            if (value == 16777215L || value == Long.MIN_VALUE) return@forEachIndexed
            val word = value.toInt()
            rawWords[param.id] = word
            val decoded = param.decode(word)
            if (!decoded.isFinite()) return@forEachIndexed
            if (isMonitor) {
                monitor[param.id] = decoded
                ChiajouMonitor.values().firstOrNull { it.id == param.id }?.let { metrics[it] = decoded }
            } else {
                paramsByKey[param.key]?.let { values[it.key] = decoded }
                if (param.spec.isBit) {
                    // 同一个寄存器上的其它开关位一起更新。
                    params.filter { it.id == param.id && it.isSwitch }.forEach {
                        values[it.key] = it.decode(word)
                    }
                }
            }
        }
        if (isMonitor) {
            if (monitor.isNotEmpty()) monitorCycleSuccesses += 1
            // 六项现在分两批；只有这一轮的批次全部成功，才把“更新时间”推到最新。
            val fullCycle = monitor.isNotEmpty() && monitorCycleSuccesses >= monitorBatches.size && !monitorCycleActive
            clearPendingRead()
            if (monitor.isEmpty()) return
            ChiajouTuningBus.update {
                it.copy(
                    monitor = it.monitor + monitor,
                    monitorMetrics = it.monitorMetrics + metrics,
                    monitorUpdatedAtMs = if (fullCycle) System.currentTimeMillis() else it.monitorUpdatedAtMs,
                )
            }
            return
        }
        clearPendingRead()
        if (values.isEmpty()) return
        ChiajouTuningBus.update { it.copy(values = it.values + values, message = "参数已就绪") }
    }

    private fun clearPendingRead() {
        awaitingResponse = false
        awaitingSince = 0L
        pendingReadKind = null
        pendingBatch = emptyList()
        pendingMonitor = false
    }

    private fun onWrite(payload: ByteArray) {
        // 已经按 3 秒超时判失败的迟到回包不能再翻案，避免 UI 和实际状态错位。
        if (writePendingAt <= 0L) {
            ChiajouTuningBus.log("忽略迟到 165 回包（${payload.size}B）")
            return
        }
        // 控制器回 60 a5 | len | 91 cc 2a，即 MessagePack 的 [42]；以前只认裸字节 2a，
        // 把“控制器已接受”误报成“设备拒绝”。
        val numbers = runCatching { chiajouNumbers(MpReader(payload).readAll()) }.getOrNull().orEmpty()
        val ok = when {
            numbers.isNotEmpty() -> numbers.all { it == 42L }
            else -> payload.isNotEmpty() && payload.all { (it.toInt() and 0xFF) == 0x2A }
        }
        val target = pendingBatch.firstOrNull()
        writePendingAt = 0L
        awaitingResponse = false
        awaitingSince = 0L
        pendingReadKind = null
        pendingBatch = emptyList()
        pendingMonitor = false
        if (ok) pendingBitRaw?.let { (id, raw) -> rawWords[id] = raw }
        pendingBitRaw = null
        ChiajouTuningBus.reportWrite(ok, if (ok) "已生效" else "未生效（设备拒绝）")
        ChiajouTuningBus.log(if (ok) "165 写入成功" else "165 写入失败：${payload.size}B")
        target?.let { ChiajouTuningBus.requestRefresh(it.key) }
    }

    override fun reset() {
        val pending = writePendingAt > 0L
        phase = ChiajouPhase.IDLE
        resetTreeState()
        if (pending) ChiajouTuningBus.reportWrite(null, "未确认（连接中断，未重发）")
        ChiajouTuningBus.detach()
    }
}
