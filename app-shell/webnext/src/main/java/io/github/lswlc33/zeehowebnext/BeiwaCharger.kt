package io.github.lswlc33.zeehowebnext

import android.os.SystemClock
import android.util.Log
import io.github.lswlc33.zeehocoui.platform.DeviceExternalLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 贝瓦云充大功率充电器：BLE 上跑的是纯 ASCII 的 AT 指令，写字符串、通知回字符串。
 * 通道是 service AE30 / write AE01（设备只支持 WRITE_TYPE_NO_RESPONSE）/ notify AE02，与小程序的配置一致。
 *
 * 设备没有帧结束符、没有长度字段，一条回包会被拆成多条通知，`+OK` 之类的短回执还会和数据帧交错，
 * 因此协议层由三块组成：
 * 1. [BeiwaFramer] 只按「`+` 是帧头」切帧，双包 PAGE2 拼成一行，`+OK` 单独成帧；
 * 2. [BeiwaCommandQueue] 决定本轮发哪条指令，写指令成功后把对应查询插到队首；
 * 3. [BeiwaProtocol] 把帧内容解析成读数与设置项，不依赖字段位置是否齐全。
 *
 * 日志 tag 统一 `BeiwaLink`：`[BELWA-FRAME]` 帧、`[BELWA-SEND]` 发送、`[BELWA-PARSE]` 解析。
 */
internal object BeiwaCharger {
    private const val Tag = "BeiwaLink"

    fun log(line: String) {
        Log.d(Tag, line)
        // 手机内诊断日志只留关键几类：每轮八条查询的原始收发太密，会把别的模块的现场挤掉。
        if (line.startsWith("[BELWA-FRAME]") || line.startsWith("[BELWA-PARSE]") || line.startsWith("[BELWA-ACK]")) {
            DeviceExternalLog.append(
                java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date()),
                "BEIWA", line,
            )
        }
    }

    /** 原始字节的十六进制，日志里定位「到底收发了什么」用。 */
    fun hex(bytes: ByteArray): String =
        bytes.joinToString(" ") { (it.toInt() and 0xFF).toString(16).padStart(2, '0').uppercase() }

    /** 一条指令是否要求设备回 `+OK`；查询指令回的是数据帧，不等回执。 */
    fun isQuery(command: String): Boolean = command.trim().endsWith("?")
}

/**
 * PAGE2 实时页与各条 `AT+XXX?` 查询读到的设置项。
 * 每个字段都是「设备回包里读到就是真实值」，读不到保持 null，界面显示未知，不做乐观更新。
 */
internal data class BeiwaChargerStatus(
    /** payload 开头的电池类型字母，例 `C`。 */
    val batteryType: String = "",
    /** 第一段数字，例 `72` → 72 V。 */
    val ratedVoltage: Double? = null,
    /** 头部第二段数字 / 100，例 `8760` → 87.60 V。这是**设定**恒压点，不是实测输出电压。 */
    val outputVoltage: Double? = null,
    /** 第三段数字 / 100，例 `1000` → 10.00 A；电流写入按它把安培换算成百分比。 */
    val ratedCurrent: Double? = null,
    /** `AT+SW?` 或 PAGE2 的输出状态。 */
    val outputOn: Boolean? = null,
    /** `AT+CM?`：`0` 正常/家用充电，`1` 小区充电桩。 */
    val mode: Int? = null,
    /** `AT+TMR?` 定时小时，`0` 表示不定时。 */
    val timerHours: Int? = null,
    /** `AT+LED?` 灯光。 */
    val lightOn: Boolean? = null,
    /** PAGE2 末段温度，可能是负值（如 `-30`），按普通数字处理。 */
    val temperature: Double? = null,
    /** `AT+SIR?` 回读的电流百分比；界面按额定电流换算回安培显示。 */
    val currentPercent: Int? = null,
    /** `AT+EXTW?` 回读的温度预警阈值（℃）。 */
    val warningTemperature: Double? = null,
    val updatedAtMs: Long = 0,
)

/**
 * 进程内通道：协议层解析出的设置项交给宿主外设链路，再由链路发布给界面。
 * 页面上显示的就是设备回包里的真实值。
 */
internal object BeiwaChargerBus {
    private val mutable = MutableStateFlow(BeiwaChargerStatus())
    val state: StateFlow<BeiwaChargerStatus> = mutable.asStateFlow()

    fun publish(status: BeiwaChargerStatus) {
        mutable.value = status
    }

    /** 只改这一段字段，其余保持上一次读到的值：半截帧不会把已经读到的值抹成未知。 */
    fun update(transform: (BeiwaChargerStatus) -> BeiwaChargerStatus) {
        val before = mutable.value
        val after = transform(before).copy(updatedAtMs = System.currentTimeMillis())
        if (after != before) mutable.value = after
    }

    fun clear() {
        mutable.value = BeiwaChargerStatus()
    }
}

/**
 * 贝瓦云充的通知分帧器。
 *
 * 实测两包通知拼成一行 `+PAGE2:C72V8760C1000` + `,0,0,0,0,0,0,-30`，另一条 `+OK` 会插在中间；
 * 两条通知首尾不重叠，也没有 `\r\n`。所以这里只认一条规则：`+` 是帧头。
 *
 * - 缓冲里出现下一个 `+`：它之前的全部内容就是完整的一帧（双包 PAGE2 正好拼成整行）；
 * - 一直没有下一个 `+`：攒到 512 字节强制收尾，坏数据不会把缓冲撑爆；
 * - 300 ms 内没有新字节：把缓冲整体当一帧交出去（`+OK` 只有这一条路径能成帧）。
 */
internal class BeiwaFramer(private val clock: () -> Long = { SystemClock.elapsedRealtime() }) {
    private var buffer = ByteArray(InitialCapacity)
    private var count = 0
    private var lastAppendAt = 0L

    fun reset() {
        count = 0
        lastAppendAt = 0L
    }

    /** 追加一条通知，返回本次切出来的完整帧。 */
    fun append(bytes: ByteArray): List<String> {
        if (bytes.isEmpty()) return emptyList()
        // 帧头一定是 '+'。缓冲为空时先丢掉前导杂字节，避免把半截数据当帧解析。
        var from = 0
        if (count == 0) {
            from = indexOfHead(bytes, 0, bytes.size)
            if (from < 0) {
                BeiwaCharger.log("[BELWA-FRAME] 丢弃无帧头数据 len=${bytes.size}")
                return emptyList()
            }
        }
        ensureCapacity(count + bytes.size - from)
        bytes.copyInto(buffer, count, from, bytes.size)
        count += bytes.size - from
        lastAppendAt = clock()
        return drain()
    }

    /** 300 ms 静默：把缓冲里剩下的内容整体当作一帧交出去。 */
    fun flushIfIdle(): List<String> {
        if (count <= 0) return emptyList()
        if (clock() - lastAppendAt < SilentMs) return emptyList()
        val frame = take(count)
        return if (frame.isEmpty()) emptyList() else listOf(frame)
    }

    private fun drain(): List<String> {
        val frames = mutableListOf<String>()
        while (count > 0) {
            if (buffer[0] != Head) {
                // 没有帧头的续包只可能是丢了开头的残余，丢掉等下一个 '+'。
                val next = indexOfHead(buffer, 1, count)
                if (next < 0) { count = 0; break }
                dropFront(next)
                continue
            }
            val next = indexOfHead(buffer, 1, count)
            when {
                next > 0 -> frames += take(next)
                count >= ForceBytes -> frames += take(count)
                else -> break
            }
        }
        return frames
    }

    private fun take(size: Int): String {
        val text = String(buffer, 0, size, Charsets.ISO_8859_1).filter { it in ' '..'~' }.trim()
        dropFront(size)
        return text
    }

    private fun dropFront(size: Int) {
        if (size >= count) { count = 0; return }
        buffer.copyInto(buffer, 0, size, count)
        count -= size
    }

    private fun ensureCapacity(size: Int) {
        if (buffer.size >= size) return
        var capacity = buffer.size
        while (capacity < size) capacity *= 2
        buffer = buffer.copyOf(capacity)
    }

    /** 只在 `[from, until)` 里找帧头；缓冲尾部是上一轮的残留字节，不能算数。 */
    private fun indexOfHead(bytes: ByteArray, from: Int, until: Int): Int {
        for (index in from until minOf(until, bytes.size)) if (bytes[index] == Head) return index
        return -1
    }

    private companion object {
        const val Head = '+'.code.toByte()
        const val InitialCapacity = 128
        /** 一直没有新帧头也强制收尾，避免异常数据无限累积。 */
        const val ForceBytes = 512
        const val SilentMs = 300L
    }
}

/**
 * 贝瓦云充的指令调度。
 *
 * 轮次内固定顺序查询，同一时刻只放行一条等待回执的写指令；写指令确认成功后，
 * 把对应的查询插到队首（写 `AT+LED=1` 成功 → 下一条先发 `AT+LED?`），界面尽快看到设备真实值。
 * 单条查询没人回也不阻塞：游标照常前进，下一条继续发。
 */
internal class BeiwaCommandQueue(private val clock: () -> Long = { SystemClock.elapsedRealtime() }) {
    private val injected = ArrayDeque<String>()
    private var cursor = 0
    private var awaiting: String? = null
    private var awaitingSince = 0L

    /** 正在等 `+OK` 的那条写指令；非空说明有写在途。 */
    val pending: String? get() = awaiting

    /** 本轮该发的指令：插队查询优先，否则按固定顺序循环。 */
    fun next(): String {
        if (awaiting != null && clock() - awaitingSince > AwaitingMaxMs) {
            BeiwaCharger.log("[BELWA-SEND] ${awaiting} 没有回执，放弃等待")
            awaiting = null
        }
        injected.removeFirstOrNull()?.let { return it }
        val query = Queries[cursor]
        cursor = (cursor + 1) % Queries.size
        return query
    }

    /** 写入成功后要立刻回读的查询。 */
    fun inject(query: String?) {
        val text = query?.trim().orEmpty()
        if (text.isEmpty() || injected.contains(text)) return
        injected.addLast(text)
    }

    /** 一条写指令已经写到 GATT，从这一刻开始等它的回执。 */
    fun begin(command: String) {
        awaiting = command
        awaitingSince = clock()
    }

    /** 回执到了（或超时放弃）：结束在途状态并返回那条指令。 */
    fun settle(): String? {
        val done = awaiting
        awaiting = null
        awaitingSince = 0L
        return done
    }

    fun reset() {
        injected.clear()
        cursor = 0
        awaiting = null
        awaitingSince = 0L
    }

    companion object {
        /** 轮次内顺序：实时页 → 输出 → 电流 → 模式 → 定时 → 灯光 → 温度预警 → UR。 */
        val Queries = listOf("AT+PAGE2?", "AT+SW?", "AT+SIR?", "AT+CM?", "AT+TMR?", "AT+LED?", "AT+EXTW?", "AT+UR?")

        /** 控制器等回执的最长时限（1 秒超时 + 1 次重试）之外再留余量。 */
        private const val AwaitingMaxMs = 4_000L

        /** 写指令 `AT+LED=1` 对应的回读查询 `AT+LED?`。 */
        fun refreshQueryFor(command: String?): String? {
            val text = command?.trim().orEmpty()
            if (!text.startsWith("AT+")) return null
            val base = text.substringBefore('=')
            return if (base.endsWith("?")) base else "$base?"
        }
    }
}

/**
 * 协议实现：把分帧、调度、解析串起来。
 *
 * 轮询由控制器在 notify 订阅完成后驱动（[pollIntervalMs] = 250 ms），断开即随会话取消；
 * 写指令走控制器的写队列（无响应写），回执按帧逐条判定：`+OK` 成功、`+ERR` 拒绝、1 秒无回包重试一次。
 */
internal class BeiwaProtocol : ExternalDeviceProtocol {
    private val framer = BeiwaFramer()
    private val queue = BeiwaCommandQueue()
    /** 静默收尾时切出来的帧在这里等下一次通知一起解析（回执不会丢）。 */
    private val parked = ArrayDeque<String>()

    /** 一轮八条查询每条 250 ms：整轮 2 s，介于「界面够新」和「设备不卡」之间。 */
    override val pollIntervalMs: Long = 250L

    /** 写指令 1 秒没匹配回包算超时，自动重试 1 次，仍失败才判超时。 */
    override val writeAckPolicy: ExternalWriteAckPolicy = ExternalWriteAckPolicy(timeoutMs = 1_000L, retries = 1)

    override fun initialFrames(): List<ByteArray> = listOf(command("AT+PAGE2?"))

    override fun nextPollFrames(): List<ByteArray> {
        // 静默帧在这里收尾：轮询每 250 ms 一跳，300 ms 静默的帧不会被卡在缓冲里。
        framer.flushIfIdle().forEach {
            BeiwaCharger.log("[BELWA-FRAME] $it")
            parked.addLast(it)
        }
        return listOf(command(queue.next()))
    }

    override fun consume(notification: ByteArray, awaiting: ByteArray?): ExternalNotificationResult {
        BeiwaCharger.log("[BELWA-RAW] <- ${BeiwaCharger.hex(notification)} (${notification.size}B)")
        val fresh = framer.append(notification) + framer.flushIfIdle()
        fresh.forEach { BeiwaCharger.log("[BELWA-FRAME] $it") }
        if (fresh.isEmpty() && parked.isEmpty()) return ExternalNotificationResult()
        val frames = buildList {
            addAll(parked)
            parked.clear()
            addAll(fresh)
        }
        val request = awaiting?.let { String(it, Charsets.ISO_8859_1).trim() }
        val readings = mutableListOf<ExternalReading>()
        var ack: ExternalWriteOutcome? = null
        var confirmed: String? = null
        for (frame in frames) {
            if (frame.isEmpty()) continue
            when {
                frame.startsWith("+OK", ignoreCase = true) -> {
                    val done = queue.settle()
                    if (request != null || done != null) {
                        ack = ExternalWriteOutcome.CONFIRMED
                        confirmed = done ?: request
                        BeiwaCharger.log("[BELWA-ACK] ${confirmed} 成功")
                    } else {
                        BeiwaCharger.log("[BELWA-ACK] 迟到的 +OK，忽略")
                    }
                }
                frame.startsWith("+ERR", ignoreCase = true) -> {
                    val done = queue.settle()
                    if (request != null || done != null) {
                        ack = ExternalWriteOutcome.REJECTED
                        BeiwaCharger.log("[BELWA-ACK] ${done ?: request} 被设备拒绝")
                    } else {
                        BeiwaCharger.log("[BELWA-ACK] 迟到的 +ERR，忽略")
                    }
                }
                frame.startsWith("+PAGE2", ignoreCase = true) ->
                    page2(frame)?.let { readings.add(it) }
                else -> setting(frame)
            }
        }
        // 写成功立刻回读同一项，界面不用等下一轮才看到设备真实值。
        if (ack == ExternalWriteOutcome.CONFIRMED) queue.inject(BeiwaCommandQueue.refreshQueryFor(confirmed))
        return ExternalNotificationResult(readings, ack)
    }

    override fun onNotification(bytes: ByteArray): List<ExternalReading> = consume(bytes, null).readings

    override fun onWriteDispatched(frame: ByteArray) {
        val text = String(frame, Charsets.ISO_8859_1).trim()
        if (!text.startsWith("AT+") || BeiwaCharger.isQuery(text)) return
        queue.begin(text)
    }

    override fun reset() {
        framer.reset()
        queue.reset()
        parked.clear()
        // 换连接就是换设备：设置项回到未知，界面不会拿上一台的值冒充。
        BeiwaChargerBus.clear()
    }

    /**
     * `+PAGE2:<电池类型><额定电压><设定电压×100><额定电流×100>,<实测电压×100>,<功率W>,<输出>,<模式>,<定时>,<灯光>,<温度>`
     * 例 `+PAGE2:C72V8760C1000,8144,490,1,0,0,0,-30`：C 型 / 72 V 额定 / 设定 87.60 V / 额定 10.00 A，
     * 实测 81.44 V、490 W。
     *
     * 头部三段是设备设置：第 2 段是**设定**恒压点（24 串磷酸铁锂满充 87.6 V），不是实测输出电压，
     * 因此它不再充当界面上的「实时电压」。设备也不直接给电流，界面用 功率÷电压 换算。
     */
    private fun page2(frame: String): ExternalReading? {
        val body = frame.substringAfter(':', "").trim()
        if (body.isEmpty()) {
            BeiwaCharger.log("[BELWA-PARSE] PAGE2 空帧，忽略")
            return null
        }
        val fields = body.split(',')
        val head = fields.firstOrNull().orEmpty()
        val numbers = Digits.findAll(head).mapNotNull { it.value.toDoubleOrNull() }.toList()
        val ratedVoltage = numbers.getOrNull(0)
        val setVoltage = numbers.getOrNull(1)?.div(100.0)
        val ratedCurrent = numbers.getOrNull(2)?.div(100.0)
        val batteryType = head.firstOrNull { it.isLetter() }?.toString().orEmpty()
        // 第 1 段是实测电压×100（8144 → 81.44 V），第 2 段是功率（490 → 490 W），都不做多余换算。
        // 超出台架合理范围的数一律当没读到，避免把错位的字节当成真实读数摆到界面上。
        val liveVoltage = fields.getOrNull(1)?.trim()?.toDoubleOrNull()?.div(100.0)?.takeIf { it in 20.0..120.0 }
        val livePower = fields.getOrNull(2)?.trim()?.toDoubleOrNull()?.takeIf { it in 0.0..3000.0 }
        // 设备不给电流：功率÷电压换算；电压缺失或过小就保持未知。
        val liveCurrent = if (liveVoltage != null && livePower != null && liveVoltage > 1.0) livePower / liveVoltage else null
        val outputOn = fields.getOrNull(3)?.trim()?.toIntOrNull()?.let { it != 0 }
        val mode = fields.getOrNull(4)?.trim()?.toIntOrNull()
        val timerHours = fields.getOrNull(5)?.trim()?.toIntOrNull()
        val lightOn = fields.getOrNull(6)?.trim()?.toIntOrNull()?.let { it != 0 }
        val temperature = fields.getOrNull(7)?.trim()?.toDoubleOrNull()
        if (liveVoltage == null || livePower == null) {
            BeiwaCharger.log("[BELWA-PARSE] PAGE2 数值越界，已丢弃 v=${fields.getOrNull(1)} p=${fields.getOrNull(2)}")
        }
        BeiwaChargerBus.update { previous ->
            previous.copy(
                batteryType = batteryType.ifBlank { previous.batteryType },
                ratedVoltage = ratedVoltage ?: previous.ratedVoltage,
                outputVoltage = setVoltage ?: previous.outputVoltage,
                ratedCurrent = ratedCurrent ?: previous.ratedCurrent,
                outputOn = outputOn ?: previous.outputOn,
                mode = mode ?: previous.mode,
                timerHours = timerHours ?: previous.timerHours,
                lightOn = lightOn ?: previous.lightOn,
                temperature = temperature ?: previous.temperature,
            )
        }
        BeiwaCharger.log("[BELWA-PARSE] page2 type=$batteryType ratedV=$ratedVoltage setV=$setVoltage " +
            "liveV=$liveVoltage liveP=$livePower liveA=$liveCurrent ratedA=$ratedCurrent " +
            "sw=$outputOn cm=$mode tmr=$timerHours led=$lightOn temp=$temperature")
        return ExternalReading(voltage = liveVoltage, current = liveCurrent, power = livePower, temperature = temperature)
    }

    /**
     * `+SW:1` / `+TMR=3` / `+SW1` 三种写法都收：取指令名后面的第一个整数。
     * 解析不出来只记日志，不丢其它帧。
     */
    private fun setting(frame: String) {
        val body = frame.removePrefix("+")
        val key = body.takeWhile { it.isLetter() }.uppercase()
        val value = if (key.isEmpty()) null else Digits.find(body.substring(key.length))?.value?.toIntOrNull()
        if (key.isEmpty() || value == null) {
            BeiwaCharger.log("[BELWA-PARSE] 无法解析 $frame")
            return
        }
        when (key) {
            "SW" -> BeiwaChargerBus.update { it.copy(outputOn = value != 0) }
            "SIR" -> BeiwaChargerBus.update { it.copy(currentPercent = value.takeIf { percent -> percent in 0..100 }) }
            "CM" -> BeiwaChargerBus.update { it.copy(mode = value) }
            "TMR" -> BeiwaChargerBus.update { it.copy(timerHours = value) }
            "LED" -> BeiwaChargerBus.update { it.copy(lightOn = value != 0) }
            "EXTW" -> BeiwaChargerBus.update { it.copy(warningTemperature = value.toDouble()) }
            // `AT+UR?` 的含义还没对上小程序，先只记日志，不往界面塞一个来路不明的数。
            "UR" -> {
                BeiwaCharger.log("[BELWA-PARSE] ur=$value（暂不映射到界面）")
                return
            }
            else -> {
                BeiwaCharger.log("[BELWA-PARSE] 未识别字段 $frame")
                return
            }
        }
        BeiwaCharger.log("[BELWA-PARSE] ${key.lowercase()}=$value")
    }

    private fun command(text: String): ByteArray {
        val bytes = text.toByteArray(Charsets.ISO_8859_1)
        BeiwaCharger.log("[BELWA-SEND] $text")
        BeiwaCharger.log("[BELWA-RAW] -> ${BeiwaCharger.hex(bytes)}")
        return bytes
    }

    private companion object {
        val Digits = Regex("-?\\d+")
    }
}
