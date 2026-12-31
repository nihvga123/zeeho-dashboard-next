package io.github.lswlc33.zeehowebnext

import android.content.Context

/**
 * 一台车上的外设槽位集合：控制器、电池保护板、计量模块各占一槽，各自一条 GATT，可同时在线。
 * 每槽仍是独立的 [ExternalDeviceController]；这里只做生命周期与页面前台的统一转发。
 */
internal class ExternalDeviceHub(
    context: Context,
    vin: String?,
    ownerCurrent: () -> Boolean,
) {
    private val app = context.applicationContext
    val slots: Map<ExternalPurpose, ExternalDeviceController> = ExternalPurpose.values().associateWith {
        ExternalDeviceController(app, vin, reconnectEnabled = false, ownerCurrent = ownerCurrent, purpose = it)
    }

    fun controller(purpose: ExternalPurpose): ExternalDeviceController = slots.getValue(purpose)

    fun anyRemembered(): Boolean = slots.values.any { it.state.value.remembered != null }

    fun setForeground(value: Boolean) { slots.values.forEach { it.setForeground(value) } }

    fun refreshEnvironment() { slots.values.forEach { it.refreshEnvironment() } }

    fun enableRememberedReconnect() { slots.values.forEach { it.enableRememberedReconnect() } }

    /** 只有正在查看的槽位允许做无地址过滤的完整扫描，其余槽位继续按已记忆地址重连。 */
    fun setPageVisible(purpose: ExternalPurpose?) {
        slots.forEach { (slot, controller) -> controller.setPageVisible(slot == purpose) }
    }

    fun close() {
        slots.values.forEach { it.close() }
    }
}
