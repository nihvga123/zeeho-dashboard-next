/*
 * Protocol layouts and portions adapted from 麻衣BMS (ant_bms_open).
 * MIT License — Copyright (c) 2026 lswlc33
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package io.github.lswlc33.zeehowebnext

import java.util.Locale

/** 仅本机外设会话，不共享车辆钥匙、车控 GATT、云端车况或登录凭据。 */
data class ExternalScanDevice(
    val id: String, val name: String, val rssi: Int,
    val serviceUuids: List<String> = emptyList(), val manufacturerIds: List<Int> = emptyList(),
    val family: ExternalFamily = ExternalFamily.UNKNOWN, val seenAtMs: Long = 0,
)
data class ExternalRememberedDevice(val id: String, val name: String, val family: ExternalFamily)
enum class ExternalConnectionState { DISCONNECTED, CONNECTING, DISCOVERING, SUBSCRIBING, WAITING_DATA, CONNECTED, RECONNECTING }
enum class ExternalError { PERMISSION, BLUETOOTH_OFF, LOCATION_OFF, SCAN_FAILED, CONNECT_FAILED,
    UNSUPPORTED_GATT, NOTIFY_FAILED, WRITE_FAILED, DATA_TIMEOUT, UNSUPPORTED_FAMILY, INVALID_SECRET, STORAGE_FAILED }
data class ExternalDevicesState(
    val devices: List<ExternalScanDevice> = emptyList(), val remembered: ExternalRememberedDevice? = null,
    val connection: ExternalConnectionState = ExternalConnectionState.DISCONNECTED,
    val activeDevice: ExternalRememberedDevice? = null, val reading: ExternalReading = ExternalReading(),
    val lastDataAtMs: Long = 0, val scanning: Boolean = false, val permissionGranted: Boolean = false,
    val bluetoothEnabled: Boolean = false, val bluetoothSupported: Boolean = true, val locationEnabled: Boolean = true,
    val error: ExternalError? = null, val stale: Boolean = false,
    val discoveredDevice: ExternalScanDevice? = null,
    val connectedDevice: ExternalRememberedDevice? = null,
    val vehicleAvailable: Boolean = true,
)

/** 记忆、选中或收到旧样本不等于本轮已发现并连接；指标未知不影响连接资格。 */
internal val ExternalDevicesState.telemetryDevice: ExternalRememberedDevice?
    get() = connectedDevice?.takeIf {
        vehicleAvailable && permissionGranted && bluetoothEnabled && bluetoothSupported &&
            connection in setOf(ExternalConnectionState.WAITING_DATA, ExternalConnectionState.CONNECTED) &&
            it.id == activeDevice?.id && it.id == discoveredDevice?.id
    }

/** 只接纳近期真实扫描记录；保存的名称和地址不能制造发现证据。 */
internal fun externalFreshDiscovery(device: ExternalScanDevice?, id: String, now: Long): ExternalScanDevice? =
    device?.takeIf { it.id == id && it.seenAtMs > 0 && now >= it.seenAtMs && now - it.seenAtMs <= 30_000 }

internal fun ExternalDevicesState.withoutConnection(): ExternalDevicesState = copy(
    connection = ExternalConnectionState.DISCONNECTED, activeDevice = null,
    discoveredDevice = null, connectedDevice = null,
    reading = ExternalReading(), lastDataAtMs = 0, stale = false,
)


/** VIN 单槽：不读取无归属的旧全局配置，也不把 VIN 作为明文键。 */
internal fun externalVehicleSlot(vin: String?): String? = vin?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
    java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

/** 一台车上可同时保留并同时连接的用途槽位；每个槽位各记一台设备、各跑一条 GATT。 */
enum class ExternalPurpose(val key: String) {
    /** 甲胄控制器：调参，不产出实时读数。 */
    CONTROLLER("controller"),
    /** 电池保护板：电量、电压、温度等只读读数。 */
    PACK("pack"),
    /** 计量模块（电池e管家 / 里德 BPT）：读数与配置。 */
    METER("meter"),
    /** 贝瓦云充充电器：ASCII AT 指令调输出、电流百分比、模式、定时、灯光、温度预警。 */
    CHARGER("charger"),
}

/** 槽位缺省设备名关键字：只在扫描列表里做候选提示，最终仍由用户确认家族。 */
internal fun ExternalPurpose.matches(family: ExternalFamily): Boolean = when (this) {
    ExternalPurpose.CONTROLLER -> family == ExternalFamily.CHIAJOU
    ExternalPurpose.PACK -> family in setOf(ExternalFamily.ANT, ExternalFamily.JIKONG, ExternalFamily.JBD,
        ExternalFamily.GUOXUAN, ExternalFamily.YANYANG, ExternalFamily.YADI, ExternalFamily.MINGTANG,
        ExternalFamily.LANBAO, ExternalFamily.LUXING)
    ExternalPurpose.METER -> family == ExternalFamily.LIDE
    ExternalPurpose.CHARGER -> family == ExternalFamily.BEIWA
}

/** 只接纳扫描到的有名称设备；允许使用 Android 蓝牙栈提供的设备名，不使用应用保存的名称补齐。 */
internal fun externalScanName(advertised: String?, cached: String?): String? =
    (advertised?.trim()?.takeIf { it.isNotEmpty() } ?: cached?.trim()?.takeIf { it.isNotEmpty() })
        ?.takeUnless(ExternalDeviceIdentity::excludesController)

/** RSSI 变化不重排列表；相同地址只保留一行，当前车已记忆设备置顶。 */
internal fun externalVisibleDevices(records: Collection<ExternalScanDevice>, remembered: String?): List<ExternalScanDevice> =
    records.filter { it.name.isNotBlank() && !ExternalDeviceIdentity.excludesController(it.name) }
        .distinctBy { it.id }
        .sortedWith(compareByDescending<ExternalScanDevice> { it.id == remembered }
            .thenBy { it.name.lowercase(Locale.ROOT) }.thenBy { it.id }).take(40)

internal object ExternalScanPolicy {
    const val WINDOW_MS = 8_000L
    const val COOLDOWN_MS = 30_000L
}

/** 家族识别只是候选提示；有效响应与完整校验才建立可用会话。 */
enum class ExternalFamily(val supportsConnection: Boolean) {
    ANT(true), YANYANG(true), JBD(true), GUOXUAN(true), JIKONG(true), YADI(true), MINGTANG(true),
    LANBAO(true), LUXING(true), CHIAJOU(true), LIDE(true), BEIWA(true), XINGHENG(false), ZHIBA(false), SHANCHONG(false), XIAOHA(false), UNKNOWN(false),
}

/** 甲胄控制器、贝瓦充电器与未接入协议的家族不发遥测轮询，不套用 15 秒读数超时。 */
internal val ExternalFamily.readsTelemetry: Boolean
    get() = this !in setOf(ExternalFamily.CHIAJOU, ExternalFamily.BEIWA, ExternalFamily.XINGHENG, ExternalFamily.ZHIBA,
        ExternalFamily.SHANCHONG, ExternalFamily.XIAOHA, ExternalFamily.UNKNOWN)

enum class ExternalChargeState { CHARGING, DISCHARGING, IDLE }

/** 本帧更新量（非缓存快照）：V / A / W / V / 摄氏度 / % / 均衡开关。电流与功率为放电正、充电负。null 不刷新该字段，0 是有效读数；由会话按字段计时过期。 */
data class ExternalReading(
    val voltage: Double? = null,
    val current: Double? = null,
    val power: Double? = null,
    val deltaVoltage: Double? = null,
    val temperature: Double? = null,
    val chargeState: ExternalChargeState? = null,
    /** 保护板自报电量百分比；只有协议里确有该字段的家族才给值，未提供保持 null。 */
    val soc: Int? = null,
    /** 均衡开关：true 表示正在均衡；协议未提供该状态时保持 null。 */
    val balancing: Boolean? = null,
)

/** 外接设备数值的唯一显示精度：正常外设页和孪生仪表共用，避免同源读数出现两种格式。 */
internal fun externalNumber(value: Double?, decimals: Int, unknown: String): String =
    value?.takeIf { it.isFinite() }?.let { String.format(Locale.getDefault(), "%." + decimals + "f", it) } ?: unknown

/** 协议压差单位是 V；界面统一按 mV 展示，换算只在这里做一次。 */
internal fun externalDeltaMillivolts(volts: Double?): Double? = volts?.times(1000.0)

data class ExternalGattProfile(
    val serviceUuid: String,
    val writeUuid: String = "",
    val notifyUuid: String = "",
    val discoverByProperties: Boolean = false,
)

/** 参考麻衣 BMS 的名称/通道事实；不包含设备地址、序列号或配对凭据。 */
object ExternalDeviceIdentity {
    private val prefixes = listOf(
        "ANT" to ExternalFamily.ANT,
        "YYBMS" to ExternalFamily.YANYANG, "YY-" to ExternalFamily.YANYANG, "彦阳" to ExternalFamily.YANYANG,
        "JBD" to ExternalFamily.JBD, "SP" to ExternalFamily.JBD, "DB" to ExternalFamily.JBD, "嘉佰达" to ExternalFamily.JBD,
        "XIAOXIANG" to ExternalFamily.JBD, "DP04S" to ExternalFamily.JBD, "GJ-" to ExternalFamily.JBD,
        "国轩" to ExternalFamily.GUOXUAN, "GOTION" to ExternalFamily.GUOXUAN, "GUOXUAN" to ExternalFamily.GUOXUAN,
        "JK-" to ExternalFamily.JIKONG, "JK_" to ExternalFamily.JIKONG, "极空" to ExternalFamily.JIKONG,
        "亚迪智电" to ExternalFamily.YADI, "明唐" to ExternalFamily.MINGTANG, "MINGTANG" to ExternalFamily.MINGTANG,
        "星恒星蓝" to ExternalFamily.XINGHENG, "星恒" to ExternalFamily.XINGHENG, "XINGHENG" to ExternalFamily.XINGHENG,
        "智霸锂电" to ExternalFamily.ZHIBA, "智霸" to ExternalFamily.ZHIBA, "闪充智行" to ExternalFamily.SHANCHONG,
        "小哈锂电" to ExternalFamily.XIAOHA, "小哈智电" to ExternalFamily.XIAOHA,
        "BLUEBABE" to ExternalFamily.LANBAO, "BLUE" to ExternalFamily.LANBAO, "LB" to ExternalFamily.LANBAO, "蓝宝" to ExternalFamily.LANBAO,
        "EM2APP" to ExternalFamily.LUXING,
        "LD" to ExternalFamily.LIDE, "LIDE" to ExternalFamily.LIDE, "里德" to ExternalFamily.LIDE,
        "DMX" to ExternalFamily.CHIAJOU, "DMX-" to ExternalFamily.CHIAJOU,
        "DNX" to ExternalFamily.CHIAJOU, "DNX-" to ExternalFamily.CHIAJOU,
        // 贝瓦云充：蓝牙名形如 BW_45110000EBCE（BW_ + 出厂编号）。
        "BW_" to ExternalFamily.BEIWA, "BEIWA" to ExternalFamily.BEIWA,
        "JIAZHOU" to ExternalFamily.CHIAJOU, "甲胄" to ExternalFamily.CHIAJOU,
    ).sortedByDescending { it.first.length }

    fun excludesController(name: String?): Boolean = normalized(name).startsWith("CJ01")

    fun matchName(name: String?): ExternalFamily {
        val value = normalized(name)
        if (value.isEmpty() || excludesController(value)) return ExternalFamily.UNKNOWN
        if (Regex("FD[0-9A-F]{6,}").matches(value)) return ExternalFamily.YADI
        val soc = Regex("HBB[0-9]+SOC([0-9]{3})").matchEntire(value)?.groupValues?.get(1)?.toIntOrNull()
        if (soc != null && soc in 0..100) return ExternalFamily.XIAOHA
        if (Regex("BT[0-9]+").matches(value)) return ExternalFamily.YANYANG
        if (Regex("AP2[0-9]S.*").matches(value)) return ExternalFamily.JBD
        if (value.startsWith("BLUETOOTH")) return ExternalFamily.UNKNOWN
        return prefixes.firstOrNull { value.startsWith(it.first) }?.second ?: ExternalFamily.UNKNOWN
    }

    /** 通用 FFE0 / Nordic UART 不能独自证明品牌；返回候选而不是自动选中设备。 */
    fun serviceHints(serviceUuids: List<String>, manufacturerIds: List<Int> = emptyList()): Set<ExternalFamily> {
        val services = serviceUuids.map { uuid(it) }.toSet()
        return buildSet {
            if (uuid("FF00") in services) add(ExternalFamily.JBD)
            if (uuid("726E") in services) add(ExternalFamily.GUOXUAN)
            if (uuid("FEE9") in services) add(ExternalFamily.YANYANG)
            if (uuid("FA00") in services) add(ExternalFamily.MINGTANG)
            if (uuid("FFE0") in services && manufacturerIds.any { it == 0x0B65 || it == 0x4B4A }) add(ExternalFamily.JIKONG)
        }
    }

    fun gattProfiles(family: ExternalFamily): List<ExternalGattProfile> = when (family) {
        ExternalFamily.ANT, ExternalFamily.JIKONG -> listOf(profile("FFE0", "FFE1", "FFE1"))
        ExternalFamily.LANBAO -> listOf(
            profile("FFE0", "FFE2", "FFE1"),
            profile("FFE0", "FFE1", "FFE1"),
            propertyProfile("FFE0"),
        )
        ExternalFamily.LUXING -> listOf(
            profile("FFE0", "FFE2", "FFE1"),
            profile("FFE0", "FFE1", "FFE1"),
        )
        ExternalFamily.JBD -> listOf(profile("FF00", "FF02", "FF01"), profile("FFE0", "FFE1", "FFE1"))
        ExternalFamily.GUOXUAN -> listOf(
            propertyProfile("726E"),
            profile("FF00", "FF02", "FF01"),
            profile("FFE0", "FFE1", "FFE1"),
        )
        ExternalFamily.YADI -> listOf(
            profile("6E400001-B5A3-F393-E0A9-E50E24DCCA9E", "6E400002-B5A3-F393-E0A9-E50E24DCCA9E", "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"),
        )
        ExternalFamily.MINGTANG -> listOf(propertyProfile("FA00"))
        ExternalFamily.CHIAJOU -> listOf(
            profile("FF00", "FF05", "FF06"),
            propertyProfile("FF00"),
            // DS11 封装的控制器（蓝牙名形如 DS11_DNx-xxxx）走 F004 写 / F005 通知。
            profile("F000", "F004", "F005"),
            propertyProfile("F000"),
            propertyProfile("FFF0"),
            propertyProfile("FFE0"),
            anyProfile(),
        )
        /** 里德计量模块（电池e管家）：小程序依次尝试 FF00 / FFE0 / FFF0，按属性发现写与通知。 */
        ExternalFamily.LIDE -> listOf(
            propertyProfile("FFF0"),
            propertyProfile("FFE0"),
            propertyProfile("FF00"),
        )
        /**
         * 贝瓦云充充电器：AT 指令走 AE30 服务的 AE01 写 / AE02 通知。
         * 真机上 AE00 与 AE30 各有一组同名 AE01/AE02，AE00 是固件升级通道，往里写 AT 指令设备一个字都不回；
         * AE30 才是业务通道。AE00 只作为兜底。
         */
        ExternalFamily.BEIWA -> listOf(
            profile("AE30", "AE01", "AE02"),
            profile("AE00", "AE01", "AE02"),
        )
        ExternalFamily.YANYANG -> listOf(
            profile("FFE0", "FFE2", "FFE1"),
            profile("FEE9", "D44BC439-ABFD-45A2-B575-925416129600", "FEE1"),
            profile("FEE9", "8EC90001-F315-4F60-9FB8-838830DAEA50", "8EC90002-F315-4F60-9FB8-838830DAEA50"),
            profile("FFE0", "FFE1", "FFE1"),
        )
        else -> emptyList()
    }

    private fun normalized(value: String?): String = value?.trim()?.uppercase(Locale.ROOT).orEmpty()
    private fun uuid(value: String): String = normalized(value).let {
        when (it.length) { 4 -> "0000" + it + "-0000-1000-8000-00805F9B34FB"; 8 -> it + "-0000-1000-8000-00805F9B34FB"; else -> it }
    }
    private fun profile(service: String, write: String, notify: String) = ExternalGattProfile(uuid(service), uuid(write), uuid(notify))
    private fun propertyProfile(service: String) = ExternalGattProfile(uuid(service), discoverByProperties = true)

    /** 不限定服务：遍历全部服务找可写 + 可通知的一对特征。 */
    private fun anyProfile() = ExternalGattProfile("*", discoverByProperties = true)
}
