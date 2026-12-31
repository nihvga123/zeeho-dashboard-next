package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.*
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.lswlc33.zeehocoui.platform.DeviceExternalLog
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 所有状态在主线程串行变更；每轮 GATT/扫描都以对象身份隔离迟到回调。 */
@SuppressLint("MissingPermission")
class ExternalDeviceController internal constructor(
    context: Context, vin: String?, private var reconnectEnabled: Boolean = true,
    private val purpose: ExternalPurpose = ExternalPurpose.PACK,
    private val ownerCurrent: () -> Boolean,
) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = ExternalDeviceStore(app, externalVehicleSlot(vin), purpose)
    private val mutableState = MutableStateFlow(ExternalDevicesState(remembered = store.read(), vehicleAvailable = externalVehicleSlot(vin) != null))
    val state: StateFlow<ExternalDevicesState> = mutableState.asStateFlow()
    private val manager = app.getSystemService(BluetoothManager::class.java)
    private val adapter get() = manager?.adapter
    private var foreground = false
    /** 控制器槽位由前台服务保活；其它三个模块仍按原规则在后台释放 GATT。 */
    private val keepsLinkAlive = purpose == ExternalPurpose.CONTROLLER
    private val linkAllowed: Boolean get() = foreground || keepsLinkAlive
    private var pageVisible = false
    private var closed = false
    private var manuallyDisconnected = false
    private var scanCallback: ScanCallback? = null
    private var scanTarget: String? = null
    private var scanStartedAt = 0L
    private var nextScanAt = 0L
    private var scanWanted = true
    private var pageScanRequested = false
    private var gatt: BluetoothGatt? = null
    private var generation = 0L
    private var connectionJob: Job? = null
    private var reconnectAt = 0L
    private var failures = 0
    private var profileIndex = 0
    /** 直连失败后才回退扫描；手动重连会把这两个状态清掉。 */
    private var preferScanReconnect = false
    private var directAttempt = false
    private var writeWaiter: CompletableDeferred<Boolean>? = null
    private var servicesWaiter: CompletableDeferred<Boolean>? = null
    private var descriptorWaiter: CompletableDeferred<Boolean>? = null
    private var writeTarget: BluetoothGattCharacteristic? = null
    private var notifyTarget: BluetoothGattCharacteristic? = null
    private var preferWriteWithResponse = true
    private var flippedWriteMode = false
    private var protocol: ExternalDeviceProtocol? = null
    private var lastLiveAt = 0L
    private var lastRawLogAt = 0L
    /** 是否收到过任何协议层回包（甲胄没有遥测读数，lastLiveAt 永远为 0，不能拿它判断设备有没有响应）。 */
    private var heardFromDevice = false
    private var waitingSince = 0L
    /** 本槽位对应的写队列名字；控制器与保护板没有可写指令。 */
    private val writeSlot: String? = when (purpose) {
        ExternalPurpose.CHARGER -> "charger"
        ExternalPurpose.METER -> "meter"
        else -> null
    }
    private var awaitingWrite: ExternalWriteRequest? = null
    private var awaitingWriteAt = 0L
    /** 在途写指令的等回执定时器：到点由协议给出的策略决定重试还是判超时。 */
    private var writeAckJob: Job? = null
    private val metricTimes = LongArray(8)
    private val records = linkedMapOf<String, ExternalScanDevice>()
    private var secret: String? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { refreshEnvironment() }
    }

    init {
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply { addAction(LocationManager.MODE_CHANGED_ACTION) }
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") app.registerReceiver(receiver, filter)
        refreshEnvironment()
        scope.launch {
            while (isActive) {
                delay(1_000)
                if (!current() || !linkAllowed) continue
                refreshEnvironment()
                val now = SystemClock.elapsedRealtime()
                records.entries.removeAll { now - it.value.seenAtMs > 30_000 }
                publishDevices()
                expireMetrics(now)
                val s = state.value
                // 写指令的等回执窗口由 armWriteAck 的定时器按协议策略收尾，这里只做状态巡检。
                // 甲胄控制器是「按需调参」会话，不产出实时读数，因此不套用遥测超时。
                val tuningSession = s.activeDevice?.family?.readsTelemetry == false
                if (!tuningSession && s.connection == ExternalConnectionState.CONNECTED && now - lastLiveAt > 15_000) {
                    fail(ExternalError.DATA_TIMEOUT)
                } else if (!tuningSession && s.connection == ExternalConnectionState.WAITING_DATA && now - waitingSince > 15_000) {
                    fail(ExternalError.DATA_TIMEOUT)
                }
                if (canReconnect() && reconnectAt > 0 && now >= reconnectAt && (!preferScanReconnect || canScan())) {
                    state.value.remembered?.let { beginConnection(it, retrying = true, allowDirect = true) }
                }
                // 不允许停在“显示重连中但没有任何定时器/扫描在推进”的状态。
                if (linkAllowed && canReconnect() && reconnectAt == 0L && gatt == null &&
                    state.value.connection == ExternalConnectionState.RECONNECTING) {
                    reconnectAt = now + 500
                }
                if (scanCallback != null && now - scanStartedAt >= ExternalScanPolicy.WINDOW_MS) {
                    pageScanRequested = false; stopScanner()
                }
                if (wantsScanner() && canScan()) {
                    if (scanCallback == null && now >= nextScanAt && !handshaking()) startScanner()
                }
            }
        }
        if (keepsLinkAlive) scope.launch {
            // 保活通知只跟“实际已连接”走：记住过设备、正在扫描或正在重连时都不显示前台服务。
            // 连接建立后前台服务才启动；一旦断链/权限或蓝牙关闭，立即撤掉服务和通知。
            var serviceShown = false
            state.collect { current ->
                val connected = current.telemetryDevice != null
                if (connected != serviceShown) {
                    serviceShown = connected
                    if (connected) ControllerLinkService.ensureStarted(app)
                    else ControllerLinkService.stop(app)
                }
            }
        }
    }

    /** Only the home data/display barrier opens this gate. Never undo an explicit disconnect. */
    internal fun enableRememberedReconnect() {
        if (!current() || reconnectEnabled) return
        reconnectEnabled = true
        startKeepAlive()
        refreshEnvironment()
        if (canReconnect() && (canScan() || !preferScanReconnect)) state.value.remembered?.let { beginConnection(it, retrying = true, allowDirect = true) }
    }

    fun setForeground(value: Boolean) {
        if (!current() || foreground == value) return
        foreground = value
        if (!value) {
            pageScanRequested = false
            if (keepsLinkAlive) {
                // 熄屏/回桌面后控制器连接、读取和监控继续跑；只停页面级全量扫描。
                if (scanTarget == null) stopScanner()
                return
            }
            reconnectAt = 0
            stopScanner()
            records.clear(); publishDevices()
            closeGatt()
            mutableState.value = state.value.copy(connection = ExternalConnectionState.DISCONNECTED,
                activeDevice = null, reading = ExternalReading(), lastDataAtMs = 0, stale = false)
        } else {
            startKeepAlive()
            refreshEnvironment()
            if (canReconnect() && (canScan() || !preferScanReconnect)) state.value.remembered?.let { beginConnection(it, retrying = true, allowDirect = true) }
        }
    }

    fun setPageVisible(value: Boolean) {
        if (!current()) return
        pageVisible = value
        if (!value) {
            pageScanRequested = false
            if (scanTarget == null) stopScanner()
        } else startScan()
    }

    fun refreshEnvironment() {
        if (!current()) return
        val permission = missingPermissions(app).isEmpty()
        val supported = adapter != null && app.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        val enabled = permission && supported && runCatching { adapter?.isEnabled == true }.getOrDefault(false)
        val location = Build.VERSION.SDK_INT >= 31 || runCatching {
            val lm = app.getSystemService(LocationManager::class.java)
            if (Build.VERSION.SDK_INT >= 28) lm?.isLocationEnabled == true
            else lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true || lm?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
        }.getOrDefault(false)
        val before = state.value
        val environmentError = when { !permission -> ExternalError.PERMISSION; !enabled && supported -> ExternalError.BLUETOOTH_OFF; else -> null }
        mutableState.value = before.copy(permissionGranted = permission, bluetoothEnabled = enabled,
            bluetoothSupported = supported, locationEnabled = location,
            error = environmentError ?: before.error?.takeUnless { it in listOf(ExternalError.PERMISSION, ExternalError.BLUETOOTH_OFF, ExternalError.LOCATION_OFF) })
        if (!permission || !enabled || !location) stopScanner()
        if (!permission || !enabled) {
            records.clear(); publishDevices()
            if (gatt != null) {
                closeGatt()
                mutableState.value = state.value.copy(connection = ExternalConnectionState.DISCONNECTED,
                    activeDevice = null, reading = ExternalReading(), lastDataAtMs = 0, stale = false)
            }
        }
        if (canReconnect() && canScan() && reconnectAt == 0L) reconnectAt = SystemClock.elapsedRealtime() + 500
    }

    fun startScan() {
        if (!current()) return
        if (scanTarget != null) stopScanner()
        scanWanted = true; pageScanRequested = true
        refreshEnvironment()
        when {
            !state.value.permissionGranted -> setError(ExternalError.PERMISSION)
            !state.value.bluetoothEnabled -> setError(ExternalError.BLUETOOTH_OFF)
            !state.value.locationEnabled -> setError(ExternalError.LOCATION_OFF)
            linkAllowed && !handshaking() -> startScanner()
        }
    }
    fun stopScan() { if (!current()) return; scanWanted = false; pageScanRequested = false; stopScanner() }

    /** 用户在确认框选定家族后调用；先成功保存，才开始首次连接。 */
    fun connect(device: ExternalScanDevice, family: ExternalFamily, secret: String = "") {
        if (!current() || !state.value.vehicleAvailable) return
        if (externalFreshDiscovery(records[device.id], device.id, SystemClock.elapsedRealtime()) == null) { setError(ExternalError.CONNECT_FAILED); return }
        if (!family.supportsConnection || ExternalDeviceIdentity.excludesController(device.name)) { setError(ExternalError.UNSUPPORTED_FAMILY); return }
        val code = normalizeSecret(secret)
        if (family == ExternalFamily.LANBAO && !validSecret(code)) { setError(ExternalError.INVALID_SECRET); return }
        val remembered = ExternalRememberedDevice(device.id, device.name, family)
        if (!BluetoothAdapter.checkBluetoothAddress(device.id)) { setError(ExternalError.CONNECT_FAILED); return }
        if (purpose == ExternalPurpose.CONTROLLER) {
            if (state.value.remembered?.id != device.id) ChiajouTuningBus.clearDisplayedData()
            else ChiajouTuningBus.warmProfile = null
        }
        try { store.save(remembered, code.takeIf { family == ExternalFamily.LANBAO }) }
        catch (_: Exception) { setError(ExternalError.STORAGE_FAILED); return }
        this.secret = code.takeIf { family == ExternalFamily.LANBAO }
        reconnectEnabled = true; manuallyDisconnected = false; scanWanted = true; failures = 0; profileIndex = 0
        preferScanReconnect = false; directAttempt = false
        closeGatt()
        // 已选定并记住这一台，立刻停扫描：部分机型在连着设备时继续扫描会把已有连接踢掉。
        stopScanner()
        mutableState.value = state.value.copy(remembered = remembered, error = null)
        startKeepAlive()
        refreshEnvironment()
        if (linkAllowed && canConnect()) beginConnection(remembered, retrying = false)
    }

    fun disconnect() {
        if (!current()) return
        manuallyDisconnected = true; reconnectAt = 0; pageScanRequested = false
        preferScanReconnect = false; directAttempt = false
        stopKeepAlive()
        stopScanner(); closeGatt()
        mutableState.value = state.value.copy(connection = ExternalConnectionState.DISCONNECTED, activeDevice = null,
            reading = ExternalReading(), lastDataAtMs = 0, stale = false, error = null)
    }
    fun forget() {
        if (!current()) return
        disconnect()
        if (!store.clear()) { setError(ExternalError.STORAGE_FAILED); return }
        secret = null
        mutableState.value = state.value.copy(remembered = null)
        if (purpose == ExternalPurpose.CONTROLLER) ChiajouTuningBus.clearDisplayedData()
    }
    fun retry() {
        if (!current()) return
        reconnectEnabled = true; manuallyDisconnected = false; scanWanted = true; failures = 0; profileIndex = 0
        preferScanReconnect = false; directAttempt = false
        startKeepAlive()
        refreshEnvironment()
        if (!linkAllowed || !canConnect()) return
        val device = state.value.remembered ?: return
        // 点重连立即接管：掐掉旧尝试，不等广播/上一次回退定时器，直接向已记忆的地址发起连接。
        closeGatt()
        reconnectAt = 0
        mutableState.value = state.value.copy(connection = ExternalConnectionState.RECONNECTING, error = null,
            reading = ExternalReading(), lastDataAtMs = 0, stale = false)
        beginConnection(device, retrying = true, allowDirect = true)
    }
    fun close() {
        if (closed) return
        closed = true; stopScanner(); closeGatt(); scope.cancel()
        stopKeepAlive()
        records.clear(); secret = null
        mutableState.value = ExternalDevicesState(vehicleAvailable = false)
        runCatching { app.unregisterReceiver(receiver) }
    }

    private fun startKeepAlive() {
        if (keepsLinkAlive && state.value.telemetryDevice != null) {
            ControllerLinkService.ensureStarted(app)
        }
    }

    private fun stopKeepAlive() {
        if (keepsLinkAlive) ControllerLinkService.stop(app)
    }

    /** 先核对同步身份再接纳回调；不能等 Compose 释放旧 controller。 */
    private fun current(): Boolean {
        if (closed) return false
        if (ownerCurrent()) return true
        close()
        return false
    }
    private fun canConnect() = current() && state.value.vehicleAvailable && linkAllowed && state.value.permissionGranted && state.value.bluetoothEnabled
    private fun canScan() = canConnect() && state.value.locationEnabled
    private fun canReconnect() = reconnectEnabled && scanWanted && !manuallyDisconnected && gatt == null &&
        state.value.remembered?.family?.supportsConnection == true
    private fun wantsScanner() = (pageVisible && pageScanRequested && scanWanted) || canReconnect()
    private fun handshaking() = gatt != null && state.value.connection in listOf(ExternalConnectionState.CONNECTING,
        ExternalConnectionState.DISCOVERING, ExternalConnectionState.SUBSCRIBING, ExternalConnectionState.RECONNECTING)
    private fun setError(error: ExternalError) { mutableState.value = state.value.copy(error = error) }

    /** 诊断用：每条日志都带家族与设备地址后 5 位，真机 logcat 才能一眼看出卡在哪一步。 */
    private fun gattLog(step: String, detail: String = "", g: BluetoothGatt? = gatt) {
        val family = state.value.activeDevice?.family?.name ?: "?"
        val address = g?.device?.address ?: state.value.activeDevice?.id.orEmpty()
        android.util.Log.d("ExternalGatt", "[$step] family=$family addr=${address.takeLast(5)} $detail")
        // 同一条也进手机内的诊断日志：不连电脑也能把现场复制出来。
        DeviceExternalLog.append(
            java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date()),
            "$family $step", detail,
        )
    }

    private fun hex(bytes: ByteArray, limit: Int = bytes.size): String =
        bytes.take(limit).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** 原始收发帧只做限频留痕；阶段切换、失败和写入结果仍完整写入诊断日志。 */
    private fun rawLogAllowed(now: Long = SystemClock.elapsedRealtime()): Boolean {
        if (now - lastRawLogAt < 400L) return false
        lastRawLogAt = now
        return true
    }

    private fun writeTypeName(type: Int): String = when (type) {
        BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE -> "NO_RESPONSE"
        BluetoothGattCharacteristic.WRITE_TYPE_SIGNED -> "SIGNED"
        else -> "DEFAULT"
    }

    private fun publishDevices() {
        val remembered = state.value.remembered?.id
        val devices = externalVisibleDevices(records.values, remembered)
        if (devices != state.value.devices) mutableState.value = state.value.copy(devices = devices)
    }
    private fun startScanner() {
        if (!current() || scanCallback != null || !linkAllowed || !wantsScanner() || !canScan() || handshaking() || SystemClock.elapsedRealtime() < nextScanAt) return
        // Only explicit discovery on the devices page can scan beyond the saved address.
        val target = if (pageVisible && pageScanRequested) null else state.value.remembered?.id ?: return
        val scanner = runCatching { adapter?.bluetoothLeScanner }.getOrNull() ?: return
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) { main.post { acceptScan(this, result) } }
            override fun onBatchScanResults(results: MutableList<ScanResult>) { main.post { results.forEach { acceptScan(this, it) } } }
            override fun onScanFailed(errorCode: Int) { main.post {
                if (current() && scanCallback === this) { stopScanner(); nextScanAt = SystemClock.elapsedRealtime() + 30_000; setError(ExternalError.SCAN_FAILED) }
            } }
        }
        records.clear(); publishDevices()
        scanCallback = callback; scanTarget = target
        try {
            val filters = target?.let { listOf(ScanFilter.Builder().setDeviceAddress(it).build()) }
            scanner.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(), callback)
            scanStartedAt = SystemClock.elapsedRealtime()
            mutableState.value = state.value.copy(scanning = true, error = state.value.error?.takeUnless { it == ExternalError.SCAN_FAILED || it == ExternalError.LOCATION_OFF })
        } catch (_: SecurityException) { scanCallback = null; scanTarget = null; setError(ExternalError.PERMISSION) }
        catch (_: Exception) { scanCallback = null; scanTarget = null; nextScanAt = SystemClock.elapsedRealtime() + 30_000; setError(ExternalError.SCAN_FAILED) }
    }
    private fun acceptScan(callback: ScanCallback, result: ScanResult) {
        if (!current() || scanCallback !== callback || !linkAllowed || !wantsScanner() || !state.value.permissionGranted) return
        try {
            val id = result.device.address
            if (scanTarget != null && (id != scanTarget || id != state.value.remembered?.id)) return
            val record = result.scanRecord
            val name = externalScanName(record?.deviceName, result.device.name) ?: return
            val old = records[id]
            val services = record?.serviceUuids?.map { it.uuid.toString().uppercase() }.orEmpty().ifEmpty { old?.serviceUuids.orEmpty() }
            val manufacturers = record?.manufacturerSpecificData?.let { data -> (0 until data.size()).map { data.keyAt(it) } }.orEmpty().ifEmpty { old?.manufacturerIds.orEmpty() }
            val effectiveName = name
            records[id] = ExternalScanDevice(id, effectiveName, result.rssi, services, manufacturers,
                ExternalDeviceIdentity.matchName(effectiveName), SystemClock.elapsedRealtime())
            // 持续广播很多时也限制缓存；保留最近见到的设备，不把实时RSSI写磁盘。
            if (records.size > 120) records.entries.minByOrNull { it.value.seenAtMs }?.key?.let(records::remove)
            // 列表由一秒节拍合并发布，不随每个广播重组。
        } catch (_: SecurityException) { refreshEnvironment() }
    }
    private fun stopScanner() {
        val callback = scanCallback ?: return
        scanCallback = null; scanTarget = null
        runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
        nextScanAt = maxOf(nextScanAt, scanStartedAt + ExternalScanPolicy.COOLDOWN_MS)
        mutableState.value = state.value.copy(scanning = false)
    }

    private fun beginConnection(device: ExternalRememberedDevice, retrying: Boolean, allowDirect: Boolean = false) {
        if (!canConnect() || !device.family.supportsConnection) return
        val now = SystemClock.elapsedRealtime()
        val fresh = externalFreshDiscovery(records[device.id], device.id, now)
        val direct = allowDirect && !preferScanReconnect
        val discovered = fresh ?: if (direct) {
            // 已记忆的设备不需要等下一次广播；直连失败后由 preferScanReconnect 回退扫描。
            ExternalScanDevice(device.id, device.name, -127, family = device.family, seenAtMs = now)
        } else null
        if (discovered == null) {
            // 没有直连证据时先扫描；getRemoteDevice/已保存列表不算真实发现。
            reconnectAt = now + 1_000
            if (canScan()) startScanner()
            return
        }
        closeGatt(); stopScanner(); reconnectAt = 0; pageScanRequested = false
        preferScanReconnect = false
        directAttempt = direct
        val token = generation
        val loadedSecret = try { if (device.family == ExternalFamily.LANBAO) secret ?: store.secret(device.id) else null }
            catch (_: Exception) { manuallyDisconnected = true; setError(ExternalError.STORAGE_FAILED); return }
        if (device.family == ExternalFamily.LANBAO && !validSecret(loadedSecret.orEmpty())) {
            manuallyDisconnected = true; setError(ExternalError.INVALID_SECRET); return
        }
        val decoder = ExternalDeviceProtocol.forFamily(device.family, loadedSecret, device.id)
        if (decoder == null) { setError(ExternalError.UNSUPPORTED_FAMILY); return }
        protocol = decoder
        lastLiveAt = 0; waitingSince = 0; metricTimes.fill(0); heardFromDevice = false
        mutableState.value = state.value.copy(activeDevice = device.copy(name = discovered.name), discoveredDevice = discovered,
            connection = if (retrying) ExternalConnectionState.RECONNECTING else ExternalConnectionState.CONNECTING,
            reading = ExternalReading(), lastDataAtMs = 0, error = null, stale = false)
        try {
            val remote = adapter?.getRemoteDevice(device.id) ?: throw IllegalStateException()
            gatt = remote.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) throw IllegalStateException()
            connectionJob = scope.launch { delay(15_000); if (generation == token && handshaking()) fail(ExternalError.CONNECT_FAILED) }
        } catch (_: SecurityException) { fail(ExternalError.PERMISSION) }
        catch (_: Exception) { fail(ExternalError.CONNECT_FAILED) }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) { main.post {
            if (!current() || g !== gatt) return@post
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                val active = state.value.activeDevice ?: return@post
                if (active.id != g.device.address || state.value.discoveredDevice?.id != active.id) return@post
                mutableState.value = state.value.copy(connectedDevice = active)
                // 一旦物理链路已建立，后续 handshake/notify 失败不再当作“直连失败”，
                // 下次仍优先直连；只有 connectGatt 本身失败才回退扫描。
                directAttempt = false
                preferScanReconnect = false
                connectionJob?.cancel()
                val token = generation
                connectionJob = scope.launch { configure(g, token) }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) fail(ExternalError.CONNECT_FAILED)
        } }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { main.post {
            if (current() && g === gatt) servicesWaiter?.complete(status == BluetoothGatt.GATT_SUCCESS)
        } }
        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) { main.post {
            if (current() && g === gatt && descriptor.characteristic === notifyTarget && descriptor.uuid == CCCD) descriptorWaiter?.complete(status == BluetoothGatt.GATT_SUCCESS)
        } }
        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) { main.post {
            if (current() && g === gatt && characteristic === writeTarget) writeWaiter?.complete(status == BluetoothGatt.GATT_SUCCESS)
        } }
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            val copy = value.copyOf(); main.post { acceptNotification(g, characteristic, copy) }
        }
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) {
                val copy = characteristic.value?.copyOf() ?: return
                main.post { acceptNotification(g, characteristic, copy) }
            }
        }
    }

    private suspend fun configure(g: BluetoothGatt, token: Long) {
        gattLog("[1] configure enter", "generation=$token conn=${state.value.connection}", g)
        if (!current() || g !== gatt || token != generation) {
            gattLog("[1] configure aborted", "closed=$closed sameGatt=${g === gatt} token=$token generation=$generation", g)
            return
        }
        try {
            mutableState.value = state.value.copy(connection = ExternalConnectionState.DISCOVERING)
            val discovered = CompletableDeferred<Boolean>(); servicesWaiter = discovered
            if (!g.discoverServices() || !withTimeout(10_000) { discovered.await() }) {
                gattLog("[2] discoverServices failed", "waiter=${discovered.isCompleted}", g)
                fail(ExternalError.UNSUPPORTED_GATT); return
            }
            gattLog("[2] services discovered", "count=${g.services.orEmpty().size}", g)
            for (service in g.services.orEmpty()) {
                gattLog("[2] service", "uuid=${service.uuid}", g)
                for (characteristic in service.characteristics) {
                    gattLog("[2] characteristic",
                        "uuid=${characteristic.uuid} props=${characteristic.properties} descriptors=${characteristic.descriptors.size}", g)
                }
            }
            if (!current() || g !== gatt || token != generation) return
            val family = state.value.activeDevice?.family ?: return
            val seenPairs = linkedSetOf<Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>>()
            for (profile in ExternalDeviceIdentity.gattProfiles(family)) {
                // "*" 表示不限定服务：遍历设备所有服务，按属性找可写 + 可通知（小程序就是这么做的）。
                // AE00/AE01/AE02 对非 BEIWA 家族是 OTA 通道，日常读写跳过；BEIWA 的 AT 指令就走这一组，不能排除。
                val targets = if (profile.serviceUuid == "*") g.services.orEmpty().filter {
                    family == ExternalFamily.BEIWA || !it.uuid.toString().lowercase().contains("ae00")
                } else listOfNotNull(g.getService(uuid(profile.serviceUuid)))
                for (service in targets) {
                if (profile.discoverByProperties) {
                    val writes = service.characteristics.filter { isWritable(it) }
                    val notifies = service.characteristics.filter { isNotifiable(it) }
                    var added = 0
                    for (w in writes) {
                        for (n in notifies) {
                            if (added >= 4) break
                            if (seenPairs.add(w to n)) added++
                        }
                        if (added >= 4) break
                    }
                } else {
                    val write = service.getCharacteristic(uuid(profile.writeUuid)) ?: continue
                    val notify = service.getCharacteristic(uuid(profile.notifyUuid)) ?: continue
                    if (isWritable(write) && isNotifiable(notify)) seenPairs.add(write to notify)
                }
                }
            }
            val candidates = seenPairs.toList().filter {
                // 非 BEIWA 家族里 AE0x 只用于刷固件，日常读写一律跳过；BEIWA 的 AE01/AE02 就是业务通道。
                family == ExternalFamily.BEIWA || (
                    !it.first.uuid.toString().lowercase().contains("ae0") &&
                        !it.second.uuid.toString().lowercase().contains("ae0")
                    )
            }
            candidates.forEach { (w, n) ->
                gattLog("[3] cand", "write=${w.uuid} notify=${n.uuid} svc=${w.service.uuid}", g)
            }
            if (candidates.isEmpty()) {
                gattLog("[3] no candidate", "family=$family profileIndex=$profileIndex", g)
                fail(ExternalError.UNSUPPORTED_GATT); return
            }
            val (write, notify) = candidates[profileIndex % candidates.size]
            gattLog("[4] select",
                "write=${write.uuid} wprops=${write.properties} wcccd=${write.getDescriptor(CCCD) != null} wdesc=${write.descriptors.size}" +
                    " notify=${notify.uuid} nprops=${notify.properties} ncccd=${notify.getDescriptor(CCCD) != null} ndesc=${notify.descriptors.size}" +
                    " pick=${profileIndex % candidates.size}/${candidates.size}", g)
            writeTarget = write; notifyTarget = notify
            preferWriteWithResponse = (write.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
            flippedWriteMode = false
            mutableState.value = state.value.copy(connection = ExternalConnectionState.SUBSCRIBING)
            val localSubscribed = runCatching { g.setCharacteristicNotification(notify, true) }.getOrDefault(false)
            gattLog("[5] setCharacteristicNotification", "ret=$localSubscribed", g)
            if (!localSubscribed && family != ExternalFamily.YANYANG) { fail(ExternalError.NOTIFY_FAILED); return }
            val descriptor = notify.getDescriptor(CCCD)
            if (descriptor == null) {
                gattLog("[6] cccd descriptor missing", "descriptors=${notify.descriptors.size} family=$family", g)
                // 部分设备（贝瓦云充）不暴露 CCCD：本地通知已打开就直接进轮询试一次，不因此判失败。
                if (family != ExternalFamily.YANYANG && family != ExternalFamily.BEIWA) { fail(ExternalError.NOTIFY_FAILED); return }
            }
            if (descriptor != null) {
                val bytes = if (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                val subscribed = CompletableDeferred<Boolean>(); descriptorWaiter = subscribed
                gattLog("[6] writeDescriptor call", "value=${hex(bytes)} sdk=${Build.VERSION.SDK_INT}", g)
                val accepted = try {
                    if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(descriptor, bytes) == BluetoothStatusCodes.SUCCESS
                    else { @Suppress("DEPRECATION") descriptor.value = bytes; @Suppress("DEPRECATION") g.writeDescriptor(descriptor) }
                } catch (error: Exception) {
                    gattLog("[6] writeDescriptor threw", "${error.javaClass.simpleName}: ${error.message}", g)
                    throw error
                }
                gattLog("[6] writeDescriptor ret", "accepted=$accepted", g)
                val startedAt = SystemClock.elapsedRealtime()
                val acknowledged = accepted && withTimeout(5_000) { subscribed.await() }
                gattLog("[7] subscribed", "ret=$acknowledged elapsed=${SystemClock.elapsedRealtime() - startedAt}ms", g)
                if (!acknowledged) { fail(ExternalError.NOTIFY_FAILED); return }
            }
            if (!current() || g !== gatt || token != generation) return
            waitingSince = SystemClock.elapsedRealtime()
            gattLog("[8] enter WAITING_DATA", "protocolNull=${protocol == null} protocol=${protocol?.javaClass?.simpleName}" +
                " write=${writeTarget?.uuid} notify=${notifyTarget?.uuid} withResponse=$preferWriteWithResponse", g)
            mutableState.value = state.value.copy(connection = ExternalConnectionState.WAITING_DATA)
            val decoder = protocol ?: return
            // 订阅成功就进轮询：首帧只决定「有没有数」，不再决定轮询和写队列要不要跑。
            var initialSent = false
            while (currentCoroutineContext().isActive && linkAllowed && g === gatt && token == generation) {
                if (!initialSent) {
                    initialSent = true
                    // 首帧发送失败不再结束整个会话：写失败已由 writeFrame 统一上报，这里只跳过。
                    for (frame in decoder.initialFrames()) { if (!writeFrame(g, token, frame)) break; delay(100) }
                }
                val now = SystemClock.elapsedRealtime()
                // 甲胄的 162 握手不是遥测首帧；没回包时由会话自己的超时触发重连，
                // 不能在这里翻写模式并重发 initialFrames，否则会把进行中的 DCF/参数树直接重置。
                if (!heardFromDevice && !flippedWriteMode && state.value.activeDevice?.family != ExternalFamily.CHIAJOU &&
                    waitingSince > 0L && now - waitingSince >= 4_500L && supportsDualWriteModes(write)) {
                    flippedWriteMode = true
                    preferWriteWithResponse = !preferWriteWithResponse
                    val retryFrames = decoder.initialFrames().ifEmpty { decoder.nextPollFrames() }
                    for (frame in retryFrames) { if (!writeFrame(g, token, frame)) break }
                }
                // 写队列先于轮询：写指令既不被读回帧挡住，也不要求设备先回过首帧。
                val queued = writeSlot?.let { ExternalWriteBus.take(it) }
                if (queued != null) sendQueuedWrite(g, token, queued)
                else for (frame in decoder.nextPollFrames()) { if (!writeFrame(g, token, frame)) break }
                delay(decoder.pollIntervalMs)
            }
        } catch (_: TimeoutCancellationException) {
            if (g === gatt) fail(if (state.value.connection == ExternalConnectionState.SUBSCRIBING) ExternalError.NOTIFY_FAILED else ExternalError.CONNECT_FAILED)
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: SecurityException) { if (g === gatt) fail(ExternalError.PERMISSION) }
        catch (_: Exception) { if (g === gatt) fail(ExternalError.CONNECT_FAILED) }
    }

    /**
     * 发一条写指令并把结果落到它的 deferred 上：写不出去直接 NOT_SENT；
     * 需要回执的挂到 awaitingWrite，由通知（协议判定）或 3 秒超时收尾。
     */
    private suspend fun sendQueuedWrite(g: BluetoothGatt, token: Long, request: ExternalWriteRequest) {
        gattLog("[10] queued write take", "slot=$writeSlot frame=${hex(request.frame)} needAck=${request.needAck}", g)
        if (!writeFrame(g, token, request.frame)) {
            gattLog("[10] queued write result", "slot=$writeSlot result=NOT_SENT", g)
            request.complete(ExternalWriteOutcome.NOT_SENT)
            return
        }
        if (!request.needAck) {
            gattLog("[10] queued write result", "slot=$writeSlot result=SENT", g)
            request.complete(ExternalWriteOutcome.SENT)
            return
        }
        gattLog("[10] queued write result", "slot=$writeSlot result=WAIT_ACK", g)
        // 设备一次只处理一条设置指令：上一条还没回执时直接判无响应，不能让界面一直等。
        awaitingWrite?.complete(ExternalWriteOutcome.NO_RESPONSE)
        awaitingWrite = request
        awaitingWriteAt = SystemClock.elapsedRealtime()
        // 协议也要知道这条写已经上线：贝瓦充电器据此把同一项的查询插到队首。
        val decoder = protocol
        runCatching { decoder?.onWriteDispatched(request.frame) }
        armWriteAck(request, decoder?.writeAckPolicy?.retries ?: 0)
    }

    /**
     * 在途写指令的等回执窗口：到点还没匹配的回包就先重发同一条（协议允许时），
     * 重试用尽才判超时。时限与次数由协议给出，没有回执可核对的家族保持「等 3 秒、不重试」。
     */
    private fun armWriteAck(request: ExternalWriteRequest, attemptsLeft: Int) {
        writeAckJob?.cancel()
        val policy = protocol?.writeAckPolicy ?: ExternalWriteAckPolicy()
        writeAckJob = scope.launch {
            var left = attemptsLeft
            while (true) {
                delay(policy.timeoutMs)
                if (awaitingWrite !== request) return@launch
                val g = gatt
                val token = generation
                if (left <= 0 || g == null || token != generation) break
                gattLog("[10] queued write retry", "slot=$writeSlot left=${left - 1} " +
                    "waited=${SystemClock.elapsedRealtime() - awaitingWriteAt}ms", g)
                if (!writeFrame(g, token, request.frame)) break
                awaitingWriteAt = SystemClock.elapsedRealtime()
                left--
            }
            if (awaitingWrite === request) awaitingWrite = null
            awaitingWriteAt = 0L
            gattLog("[10] queued write result", "slot=$writeSlot result=NO_RESPONSE")
            request.complete(ExternalWriteOutcome.NO_RESPONSE)
        }
    }

    private suspend fun writeFrame(g: BluetoothGatt, token: Long, frame: ByteArray): Boolean {
        val target = writeTarget ?: return false
        val primary = resolveWriteType(target, preferWriteWithResponse)
        if (writeFrameWithType(g, token, target, frame, primary)) return true
        if (supportsDualWriteModes(target) && token == generation && g === gatt && canConnect()) {
            val alternate = if (primary == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            } else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            if (writeFrameWithType(g, token, target, frame, alternate)) {
                preferWriteWithResponse = alternate == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                return true
            }
        }
        if (g === gatt) fail(ExternalError.WRITE_FAILED)
        return false
    }

    private suspend fun writeFrameWithType(
        g: BluetoothGatt,
        token: Long,
        target: BluetoothGattCharacteristic,
        frame: ByteArray,
        type: Int,
    ): Boolean {
        // 固定 ATT 20B 分片，无并发MTU操作；每片等回执，避免厂商栈GATT_BUSY和请求交织。
        val pieces = frame.asList().chunked(20).map { it.toByteArray() }
        for ((index, piece) in pieces.withIndex()) {
            if (token != generation || g !== gatt || !canConnect()) {
                gattLog("[9] send aborted", "chunk=${index + 1}/${pieces.size} token=$token generation=$generation", g)
                return false
            }
            val deferred = CompletableDeferred<Boolean>(); writeWaiter = deferred
            val accepted = if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(target, piece, type) == BluetoothStatusCodes.SUCCESS
                else { @Suppress("DEPRECATION") target.writeType = type; @Suppress("DEPRECATION") target.value = piece; @Suppress("DEPRECATION") g.writeCharacteristic(target) }
            val written = accepted && (type == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE || withTimeoutOrNull(5_000) { deferred.await() } == true)
            writeWaiter = null
            if (!written || rawLogAllowed()) {
                gattLog("[9] send", "frame=${hex(piece)} type=${writeTypeName(type)} ret=$written accepted=$accepted chunk=${index + 1}/${pieces.size}", g)
            }
            if (!written) return false
            delay(if (type == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) 60 else 20)
        }
        return true
    }

    private fun isWritable(c: BluetoothGattCharacteristic): Boolean =
        (c.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0

    private fun isNotifiable(c: BluetoothGattCharacteristic): Boolean =
        (c.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0

    private fun supportsDualWriteModes(c: BluetoothGattCharacteristic): Boolean =
        (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 &&
            (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0

    private fun resolveWriteType(c: BluetoothGattCharacteristic, withResponse: Boolean): Int {
        val canWithResp = (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
        val canNoResp = (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        return when {
            withResponse && canWithResp -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            !withResponse && canNoResp -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            canWithResp -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            else -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
    }

    private fun acceptNotification(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, bytes: ByteArray) {
        if (rawLogAllowed()) gattLog("[11] notify", "len=${bytes.size} hex=${hex(bytes, 64)} match=${characteristic === notifyTarget}", g)
        if (!current() || g !== gatt || characteristic !== notifyTarget || !linkAllowed || bytes.isEmpty() || bytes.size > 4096) return
        // 分帧与解析只做一次：协议在同一条数据流上既给读数，也给写指令的回执判定。
        val pending = awaitingWrite
        val result = runCatching { protocol?.consume(bytes, pending?.frame) }.getOrNull()
        if (result != null) {
            // 链路恢复后清掉之前累计的退避；甲胄控制器没有遥测帧，也必须在这里清，
            // 否则成功连过一轮后再出故障会沿用上一次的 30 秒退避。
            heardFromDevice = true
            failures = 0
            reconnectAt = 0
            preferScanReconnect = false
        }
        val ack = result?.ack
        if (pending != null && ack != null) {
            awaitingWrite = null
            awaitingWriteAt = 0L
            writeAckJob?.cancel(); writeAckJob = null
            gattLog("[10] queued write result", "slot=$writeSlot result=$ack")
            pending.complete(ack)
        }
        val readings = result?.readings.orEmpty()
        val now = SystemClock.elapsedRealtime()
        for (r in readings) {
            val old = state.value.reading
            fun value(index: Int, incoming: Double?, previous: Double?, valid: (Double) -> Boolean): Double? {
                return if (incoming != null && incoming.isFinite() && valid(incoming)) { metricTimes[index] = now; incoming } else previous
            }
            val voltage = value(0, r.voltage, old.voltage) { it in 0.0..1000.0 }
            val current = value(1, r.current, old.current) { kotlin.math.abs(it) <= 10000 }
            val power = value(2, r.power, old.power) { kotlin.math.abs(it) <= 10000000 }
            val delta = value(3, r.deltaVoltage, old.deltaVoltage) { it in 0.0..10.0 }
            val temperature = value(4, r.temperature, old.temperature) { it in -100.0..250.0 }
            val charge = r.chargeState?.also { metricTimes[5] = now } ?: old.chargeState
            val soc = r.soc?.takeIf { it in 0..100 }?.also { metricTimes[6] = now } ?: old.soc
            val balancing = r.balancing?.also { metricTimes[7] = now } ?: old.balancing
            val hasLive = metricTimes[0] == now || metricTimes[1] == now || metricTimes[2] == now
            if (hasLive) { lastLiveAt = now; failures = 0; reconnectAt = 0 }
            mutableState.value = state.value.copy(reading = ExternalReading(voltage = voltage, current = current, power = power,
                deltaVoltage = delta, temperature = temperature, chargeState = charge, soc = soc, balancing = balancing),
                lastDataAtMs = if (hasLive) System.currentTimeMillis() else state.value.lastDataAtMs,
                connection = if (hasLive) ExternalConnectionState.CONNECTED else state.value.connection,
                stale = false, error = if (hasLive) null else state.value.error)
        }
        if (readings.isEmpty()) {
            // 只回设置应答、不产出实时读数的模块（充电器 / 甲胄控制器）：收到任何回包就说明链路通了。
            // 否则状态会一直停在「等待首帧数据」，用户会以为设备根本没连上。
            val family = state.value.activeDevice?.family
            if (family != null && !family.readsTelemetry && state.value.connection == ExternalConnectionState.WAITING_DATA) {
                mutableState.value = state.value.copy(connection = ExternalConnectionState.CONNECTED, error = null)
            }
        }
    }
    private fun expireMetrics(now: Long) {
        if (lastLiveAt == 0L) return
        val r = state.value.reading
        fun fresh(i: Int) = metricTimes[i] > 0 && now - metricTimes[i] <= 15_000
        mutableState.value = state.value.copy(reading = ExternalReading(r.voltage.takeIf { fresh(0) }, r.current.takeIf { fresh(1) },
            r.power.takeIf { fresh(2) }, r.deltaVoltage.takeIf { fresh(3) }, r.temperature.takeIf { fresh(4) }, r.chargeState.takeIf { fresh(5) },
            r.soc.takeIf { fresh(6) }, r.balancing.takeIf { fresh(7) }),
            stale = now - lastLiveAt > 15_000)
    }
    private fun fail(error: ExternalError) {
        if (!current()) return
        gattLog("[12] fail", "error=${error.name} lastLiveAt=$lastLiveAt failures=$failures profileIndex=$profileIndex" +
            " conn=${state.value.connection} hasGatt=${gatt != null}")
        if (directAttempt) {
            preferScanReconnect = true
            directAttempt = false
        }
        // 首帧前的通道失败才切换已知GATT候选；物理断连和权限变化不改变协议。
        if (lastLiveAt == 0L && error in listOf(ExternalError.NOTIFY_FAILED, ExternalError.WRITE_FAILED, ExternalError.DATA_TIMEOUT)) profileIndex++
        closeGatt()
        failures++
        val delayMs = listOf(2_000L, 5_000L, 10_000L, 30_000L)[(failures - 1).coerceIn(0, 3)]
        reconnectAt = if (linkAllowed && canReconnect()) SystemClock.elapsedRealtime() + delayMs else 0
        mutableState.value = state.value.copy(connection = if (reconnectAt > 0) ExternalConnectionState.RECONNECTING else ExternalConnectionState.DISCONNECTED,
            reading = ExternalReading(), lastDataAtMs = 0, error = error, stale = error == ExternalError.DATA_TIMEOUT)
    }
    private fun closeGatt() {
        generation++
        connectionJob?.cancel(); connectionJob = null
        servicesWaiter?.cancel(); servicesWaiter = null; descriptorWaiter?.cancel(); descriptorWaiter = null; writeWaiter?.cancel(); writeWaiter = null
        // 连接没了就不能再有「写入中」：等回执的、还没发出去的一律按没发出去收尾。
        writeAckJob?.cancel(); writeAckJob = null
        awaitingWrite?.complete(ExternalWriteOutcome.NOT_SENT); awaitingWrite = null; awaitingWriteAt = 0L
        writeSlot?.let { ExternalWriteBus.failAll(it, ExternalWriteOutcome.NOT_SENT) }
        val old = gatt; gatt = null; writeTarget = null; notifyTarget = null
        state.value.activeDevice?.id?.let(records::remove)
        mutableState.value = state.value.withoutConnection()
        publishDevices()
        protocol?.reset(); protocol = null
        lastLiveAt = 0; waitingSince = 0; metricTimes.fill(0); heardFromDevice = false
        runCatching { old?.disconnect() }; runCatching { old?.close() }
    }
    companion object {
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private fun uuid(s: String) = UUID.fromString(if (s.length == 4) "0000" + s + "-0000-1000-8000-00805f9b34fb" else s)
        fun missingPermissions(context: Context): Array<String> = couiNearbyMissingPermissions(Build.VERSION.SDK_INT) {
            context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }.toTypedArray()
        private fun normalizeSecret(s: String) = s.trim().replace(" ", "").replace(":", "").replace("-", "")
        private fun validSecret(s: String) = normalizeSecret(s).let { v ->
            v.length == 6 && v.all { it in '0'..'9' } || v.length == 12 && v.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }
        }
    }
}

/** 匹配码以Android Keystore AES-GCM加密，MAC/名称/家族仅存应用私有偏好。 */
internal class ExternalDeviceStore(
    context: Context,
    private val slot: String?,
    private val purpose: ExternalPurpose? = null,
) {
    private val prefs = context.getSharedPreferences("coui_external_device_v1", Context.MODE_PRIVATE)
    /** 改装多槽位前只有一条记录；按家族只让对应槽位继承一次，避免丢掉已配对的设备。 */
    private fun field(name: String) = purpose?.let { "vehicle.$slot.${it.key}.$name" } ?: "vehicle.$slot.$name"
    private fun legacy(name: String) = "vehicle.$slot.$name"
    fun read(): ExternalRememberedDevice? = runCatching {
        if (slot == null) return null
        val ownId = prefs.getString(field("id"), null)
        if (ownId != null) {
            val family = ExternalFamily.valueOf(prefs.getString(field("family"), "UNKNOWN")!!)
            if (!BluetoothAdapter.checkBluetoothAddress(ownId) || !family.supportsConnection) return null
            return ExternalRememberedDevice(ownId, prefs.getString(field("name"), "").orEmpty(), family)
        }
        if (purpose == null) return null
        val id = prefs.getString(legacy("id"), null) ?: return null
        val family = runCatching { ExternalFamily.valueOf(prefs.getString(legacy("family"), "UNKNOWN")!!) }.getOrNull() ?: return null
        if (!purpose.matches(family) || !BluetoothAdapter.checkBluetoothAddress(id) || !family.supportsConnection) return null
        ExternalRememberedDevice(id, prefs.getString(legacy("name"), "").orEmpty(), family)
    }.getOrNull()
    fun save(device: ExternalRememberedDevice, secret: String?) {
        check(slot != null)
        val encrypted = secret?.let {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key())
            Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(cipher.doFinal(it.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        }
        check(prefs.edit().putString(field("id"), device.id).putString(field("name"), device.name).putString(field("family"), device.family.name)
            .putString(field("secret"), encrypted).commit())
    }
    fun secret(id: String): String? {
        if (slot == null) return null
        if (prefs.getString(field("id"), null) != id && prefs.getString(legacy("id"), null) != id) return null
        val parts = (prefs.getString(field("secret"), null) ?: prefs.getString(legacy("secret"), null))?.split(':', limit = 2) ?: return null
        require(parts.size == 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
    }
    fun clear(): Boolean {
        if (slot == null) return false
        val edits = prefs.edit().remove(field("id")).remove(field("name")).remove(field("family")).remove(field("secret"))
        // 旧单槽记录已被本槽位继承时一并清除，避免「忘记」后又被继承回来。
        if (purpose != null && prefs.getString(legacy("id"), null) == prefs.getString(field("id"), null)) {
            edits.remove(legacy("id")).remove(legacy("name")).remove(legacy("family")).remove(legacy("secret"))
        }
        return edits.commit()
    }
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    companion object { private const val KEY_ALIAS = "coui.external-device.match-code.v1" }
}
