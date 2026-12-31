package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CompletableDeferred

/** 一条写入的最后结果；界面只能按这个显示，不允许把「排进队列」当成成功。 */
enum class ExternalWriteOutcome {
    /** 帧已经从 GATT 写出去，但协议没有回执可核对。 */
    SENT,

    /** 帧已写出，且设备回执确认成功。 */
    CONFIRMED,

    /** 帧已写出，但设备没有在超时内回执。 */
    NO_RESPONSE,

    /** 设备回执明确表示拒绝。 */
    REJECTED,

    /** 连接已断开（或还队列满），这条指令没有发出去。 */
    NOT_SENT,
}

/** 一帧待写指令：帧本体、是否需要回执，以及给调用方等待结果用的 deferred。 */
internal class ExternalWriteRequest(val frame: ByteArray, val needAck: Boolean) {
    val result = CompletableDeferred<ExternalWriteOutcome>()

    fun complete(outcome: ExternalWriteOutcome) {
        result.complete(outcome)
    }
}

/**
 * 外设写指令队列：界面把要发的一帧放进来，控制器在线路上按轮询节奏取走。
 * 按槽位分开排队，互不阻塞；每队最多积压 8 帧，避免连点把设备刷爆。
 * 每条指令都带一个结果 deferred，控制器必须显式 complete，界面才不会静默当作成功。
 */
internal object ExternalWriteBus {
    private val queues = mutableMapOf<String, ArrayDeque<ExternalWriteRequest>>()

    private fun queue(slot: String) = queues.getOrPut(slot) { ArrayDeque() }

    fun take(slot: String): ExternalWriteRequest? = queue(slot).removeFirstOrNull()

    fun enqueue(slot: String, frame: ByteArray, needAck: Boolean = false): ExternalWriteRequest {
        val request = ExternalWriteRequest(frame, needAck)
        val target = queue(slot)
        if (target.size >= 8) request.complete(ExternalWriteOutcome.NOT_SENT) else target.addLast(request)
        return request
    }

    /** 连接断开时把没发出去的、以及还在等回执的全部收尾，避免界面一直停在「写入中」。 */
    fun failAll(slot: String, outcome: ExternalWriteOutcome = ExternalWriteOutcome.NOT_SENT) {
        val target = queue(slot)
        while (true) (target.removeFirstOrNull() ?: break).complete(outcome)
    }

    fun failAll(outcome: ExternalWriteOutcome = ExternalWriteOutcome.NOT_SENT) {
        queues.keys.toList().forEach { failAll(it, outcome) }
    }

    /**
     * 里德计量模块写 SOC：指令 0x0048，数据 1 字节百分比。
     * 帧 `4C 53 44 0A 0D 10 | 00 48 | 00 01 | soc | 校验2B | 0D 0A`，校验是从头到数据的累加和。
     * 依据：电池e管家 `PackLideNormalProtocol(10,13,16,72,[soc],1)`。
     * 该指令没有回执帧，结果只能等下一次 0x0000 回包里的 SOC 变化来确认，因此这里不需要回执。
     */
    fun writeMeterSoc(percent: Int): ExternalWriteRequest {
        val soc = percent.coerceIn(0, 100)
        val body = byteArrayOf(0x4C, 0x53, 0x44, 0x0A, 0x0D, 0x10, 0x00, 0x48, 0x00, 0x01, soc.toByte())
        val sum = body.sumOf { it.toInt() and 0xFF }
        return enqueue("meter", body + byteArrayOf((sum ushr 8).toByte(), sum.toByte(), 0x0D, 0x0A), needAck = false)
    }

    /**
     * 贝瓦云充：AT 文本指令，直接按 ASCII 发，不加 \r\n。
     * 依据小程序 `writeBLECharacteristicValue` 的封装：逐字节 `charCodeAt(i)` 填进 ArrayBuffer，原样写入。
     * 设备会回 `+OK`（或 `+ERR`），所以这条需要等回执。
     */
    fun writeCharger(command: String): ExternalWriteRequest? {
        if (!command.startsWith("AT+")) return null
        return enqueue("charger", command.toByteArray(Charsets.ISO_8859_1), needAck = true)
    }
}
