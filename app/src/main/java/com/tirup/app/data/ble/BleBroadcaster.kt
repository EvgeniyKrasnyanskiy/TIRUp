package com.tirup.app.data.ble

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.tirup.app.TirupApplication
import com.tirup.app.domain.model.BleBridgeRole
import com.tirup.app.domain.model.BleBridgeSettings
import com.tirup.app.domain.model.GlucoseReading
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalCoroutinesApi::class)
object BleBroadcaster {

    private const val TAG = "BleBroadcaster"
    const val BURST_1MIN_MS = 10_000L  // 10 seconds for 1-minute CGM sensors (covers two ~5.1s ECO/OEM scan windows; hardware-timed)
    const val BURST_5MIN_MS = 15_000L  // 15 seconds for 5-minute CGM sensors (Libre 1/2, Dexcom G6)
    const val HEARTBEAT_BURST_MS = 15_000L // 15 seconds for 5-minute fallback heartbeat timer for max reliability
    const val TEST_PING_BURST_MS = 30_000L // 30 seconds for manual diagnostic test ping
    const val ALARM_ACK_BURST_MS = 8_000L  // 8 seconds hardware-timed alarm ACK burst (reaches both LOW_LATENCY and ECO scanners)
    const val WAKE_LOCK_START_TIMEOUT_MS = 2_500L // Short safety cap; released as soon as BT controller confirms start

    internal const val START_AWAIT_TIMEOUT_MS = 2_500L
    internal const val STOP_AWAIT_TIMEOUT_MS = 500L
    internal const val DATA_UPDATE_AWAIT_TIMEOUT_MS = 1_000L
    internal const val POST_STOP_SETTLE_MS = 80L
    internal const val LEGACY_STOP_SETTLE_MS = 150L
    internal const val RETRY_AFTER_TOO_MANY_MS = 250L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val wakeLockSync = Any()
    private var appContext: Context? = null

    private var currentAdvertiser: BluetoothLeAdvertiser? = null
    private var activeAdvertisingSet: AdvertisingSet? = null
    private var activeSetCallback: AdvertisingSetCallback? = null
    private var activeSetIsLongRange: Boolean? = null
    private var pendingStopDeferred: CompletableDeferred<Unit>? = null
    private var pendingDataSetDeferred: CompletableDeferred<Int>? = null
    private var pendingEnableDeferred: CompletableDeferred<Int>? = null

    private var activeCallback: AdvertiseCallback? = null
    private var cleanupBurstJob: Job? = null
    private var heartbeatJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var alarmAckAdvertiser: BluetoothLeAdvertiser? = null
    private var alarmAckCallback: AdvertiseCallback? = null
    private var alarmAckCleanupJob: Job? = null
    private val alarmAckMutex = Mutex()

    private var lastReadingCache: GlucoseReading? = null
    private var lastRateCache: Double = 0.0
    private var lastSettingsCache: BleBridgeSettings? = null

    private val _isBroadcasting = MutableStateFlow(false)
    val isBroadcasting: StateFlow<Boolean> = _isBroadcasting.asStateFlow()

    private val _broadcastEndTargetMs = MutableStateFlow(0L)
    private val _nextHeartbeatTargetMs = MutableStateFlow(0L)

    /**
     * Lazy UI countdowns: tick only while a lifecycle-aware screen actively observes them.
     * Zero background CPU wakeups when the app is stopped or the screen is off.
     */
    val broadcastRemainingSec: StateFlow<Int> = _broadcastEndTargetMs
        .flatMapLatest { endMs ->
            flow {
                if (endMs <= 0L) {
                    emit(0)
                } else {
                    while (true) {
                        val rem = ((endMs - System.currentTimeMillis() + 999L) / 1000L).toInt().coerceAtLeast(0)
                        emit(rem)
                        if (rem <= 0) break
                        delay(1000L)
                    }
                }
            }
        }
        .stateIn(scope, SharingStarted.WhileSubscribed(0L), 0)

    val nextHeartbeatRemainingSec: StateFlow<Int> = _nextHeartbeatTargetMs
        .flatMapLatest { targetMs ->
            flow {
                if (targetMs <= 0L) {
                    emit(300)
                } else {
                    while (true) {
                        val rem = ((targetMs - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)
                        emit(rem)
                        if (rem <= 0) break
                        delay(1000L)
                    }
                }
            }
        }
        .stateIn(scope, SharingStarted.WhileSubscribed(0L), 300)

    internal fun computeLegacyTimeoutMs(burstDurationMs: Long): Int =
        burstDurationMs.coerceIn(1_000L, 180_000L).toInt()

    internal fun computeAdvertisingSetDurationTenMs(burstDurationMs: Long): Int =
        ((burstDurationMs + 9L) / 10L).coerceIn(100L, 65_535L).toInt()

    internal fun formatAdvertiseError(errorCode: Int, isRu: Boolean): String {
        val errDesc = when (errorCode) {
            AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE ->
                if (isRu) "Пакет слишком велик" else "Data too large"
            AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS ->
                if (isRu) "Слишком много вещателей BLE (перезагрузите телефон)" else "Too many advertisers (reboot phone)"
            AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED ->
                if (isRu) "Вещание уже запущено" else "Already advertising"
            AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR ->
                if (isRu) "Внутренняя ошибка Bluetooth" else "Internal Bluetooth error"
            AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED ->
                if (isRu) "BLE-вещание не поддерживается" else "BLE advertising not supported"
            else ->
                if (isRu) "Код ошибки $errorCode" else "Error code $errorCode"
        }
        return if (isRu) "Ошибка BLE: $errDesc" else "BLE error: $errDesc"
    }

    private fun dispatchStatus(onStatus: ((Boolean, String) -> Unit)?, success: Boolean, message: String) {
        if (onStatus == null) return
        val mainLooper = try { Looper.getMainLooper() } catch (_: Exception) { null }
        if (mainLooper == null || Looper.myLooper() == mainLooper) {
            onStatus(success, message)
        } else {
            Handler(mainLooper).post { onStatus(success, message) }
        }
    }

    private fun acquireShortStartWakeLock(context: Context) {
        synchronized(wakeLockSync) {
            try {
                if (wakeLock?.isHeld == true) {
                    wakeLock?.release()
                }
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TIRUp:BleBroadcasterWakeLock")?.apply {
                    setReferenceCounted(false)
                    acquire(WAKE_LOCK_START_TIMEOUT_MS)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to acquire short WakeLock: ${e.message}")
            }
        }
    }

    private fun releaseStartWakeLock() {
        synchronized(wakeLockSync) {
            try {
                if (wakeLock?.isHeld == true) {
                    wakeLock?.release()
                }
            } catch (_: Exception) {}
            wakeLock = null
        }
    }

    /**
     * Broadcasts a telemetry packet over BLE advertising if BLE Bridge is in BROADCASTER mode.
     * Reuses a single hardware AdvertisingSet across bursts to prevent OEM BtGatt advertiser slot leaks.
     */
    fun broadcastReading(
        context: Context,
        reading: GlucoseReading,
        rateOfChange: Double,
        iob: Double,
        settings: BleBridgeSettings,
        burstDurationMs: Long = BURST_5MIN_MS,
        isRu: Boolean = true,
        cob: Double = reading.cob ?: 0.0,
        onStatus: ((Boolean, String) -> Unit)? = null
    ) {
        if (settings.role != BleBridgeRole.BROADCASTER) {
            dispatchStatus(onStatus, false, if (isRu) "Роль «Вещатель» не включена" else "Broadcaster role is not enabled")
            return
        }

        if (!hasAdvertisePermission(context)) {
            Log.w(TAG, "Cannot advertise: BLUETOOTH_ADVERTISE permission not granted")
            dispatchStatus(onStatus, false, if (isRu) "Требуется разрешение на поиск устройств поблизости" else "Nearby devices permission required")
            return
        }

        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bm?.adapter
        if (adapter == null || !adapter.isEnabled) {
            Log.d(TAG, "Bluetooth adapter is disabled, skipping BLE broadcast")
            dispatchStatus(onStatus, false, if (isRu) "Bluetooth выключен на смартфоне" else "Bluetooth is disabled on device")
            return
        }

        val advertiser = adapter.bluetoothLeAdvertiser
        if (advertiser == null) {
            Log.w(TAG, "Device does not support BLE Peripheral advertising")
            dispatchStatus(onStatus, false, if (isRu) "Устройство не поддерживает режим вещания Bluetooth" else "Device does not support Bluetooth broadcasting")
            return
        }

        appContext = context.applicationContext
        lastReadingCache = reading
        lastRateCache = rateOfChange
        lastSettingsCache = settings

        val battery = if (settings.transmitBattery) getBatteryLevel(context) else -1
        val payload = BlePacketCodec.encodePacket(
            timestampMs = reading.timestamp,
            valueMmol = reading.valueMmol,
            trendArrow = reading.trendArrow ?: "→",
            rateOfChangeMmolPerMin = rateOfChange,
            iob = iob,
            batteryPercent = battery,
            pin = settings.familyPin,
            cob = cob
        )

        val durationTenMs = computeAdvertisingSetDurationTenMs(burstDurationMs)
        val durationSec = (burstDurationMs / 1000L).toInt()
        val advertiseData = AdvertiseData.Builder()
            .addManufacturerData(BlePacketCodec.MANUFACTURER_ID, payload)
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .build()

        val preferLongRange = settings.useLongRange && isLongRangeSupported(adapter)

        scope.launch {
            mutex.withLock {
                try {
                    // Hold WakeLock ONLY until the BT controller confirms advertising start (~50-150ms),
                    // then release immediately so CPU enters deep sleep while controller runs the timed burst.
                    acquireShortStartWakeLock(context)

                    // Fast path: reuse existing AdvertisingSet (zero new BtGatt slot registrations).
                    val reused = tryReuseAdvertisingSet(
                        advertiser = advertiser,
                        advertiseData = advertiseData,
                        durationTenMs = durationTenMs,
                        useLongRange = preferLongRange
                    )

                    var startedLongRange = preferLongRange
                    var startStatus = if (reused) AdvertisingSetCallback.ADVERTISE_SUCCESS else -1

                    if (!reused) {
                        stopAdvertisingAndAwait(cancelHeartbeat = false)

                        startStatus = startAdvertisingSetAndAwait(
                            advertiser = advertiser,
                            advertiseData = advertiseData,
                            durationTenMs = durationTenMs,
                            useLongRange = preferLongRange
                        )

                        // If Long Range failed (unsupported / internal error), fall back to Legacy 1M AdvertisingSet.
                        if (preferLongRange && startStatus != AdvertisingSetCallback.ADVERTISE_SUCCESS &&
                            startStatus != AdvertisingSetCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS
                        ) {
                            Log.w(TAG, "BLE Long Range advertising set failed with status=$startStatus. Falling back to Legacy 1M...")
                            stopAdvertisingAndAwait(cancelHeartbeat = false)
                            startedLongRange = false
                            startStatus = startAdvertisingSetAndAwait(
                                advertiser = advertiser,
                                advertiseData = advertiseData,
                                durationTenMs = durationTenMs,
                                useLongRange = false
                            )
                        }

                        // If controller reports TOO_MANY_ADVERTISERS, reclaim our own alarm ACK slot (if active) and retry once.
                        if (startStatus == AdvertisingSetCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS) {
                            Log.w(TAG, "BLE broadcast hit TOO_MANY_ADVERTISERS; reclaiming local slots and retrying once...")
                            stopAlarmAckAndAwait()
                            stopAdvertisingAndAwait(cancelHeartbeat = false)
                            delay(RETRY_AFTER_TOO_MANY_MS)
                            startStatus = startAdvertisingSetAndAwait(
                                advertiser = advertiser,
                                advertiseData = advertiseData,
                                durationTenMs = durationTenMs,
                                useLongRange = startedLongRange
                            )
                        }
                    }

                    releaseStartWakeLock()

                    if (startStatus == AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                        val modeLabel = if (startedLongRange) "Long Range" else "Legacy 1M"
                        val reuseLabel = if (reused) "reused" else "new"
                        Log.i(TAG, "BLE $modeLabel ($reuseLabel) broadcast started (${durationSec}s hw timeout) for reading ts=${reading.timestamp}")
                        _isBroadcasting.value = true
                        _broadcastEndTargetMs.value = System.currentTimeMillis() + burstDurationMs
                        val msg = if (startedLongRange) {
                            if (isRu) "Long Range запущен ($durationSec сек)" else "Long Range started ($durationSec s)"
                        } else {
                            if (isRu) "Передача запущена ($durationSec сек)" else "Broadcast started ($durationSec s)"
                        }
                        dispatchStatus(onStatus, true, msg)

                        // Lightweight UI state cleanup without destroying the reusable AdvertisingSet.
                        cleanupBurstJob?.cancel()
                        cleanupBurstJob = launch {
                            delay(burstDurationMs + 500L)
                            mutex.withLock {
                                if (_isBroadcasting.value && System.currentTimeMillis() >= _broadcastEndTargetMs.value) {
                                    _isBroadcasting.value = false
                                    _broadcastEndTargetMs.value = 0L
                                    Log.d(TAG, "BLE broadcast UI state cleared after ${burstDurationMs}ms burst (slot retained for reuse)")
                                }
                            }
                        }

                        // Reset 5-minute fallback heartbeat without a 500ms polling ticker
                        scheduleHeartbeat(300_000L)
                    } else {
                        Log.w(TAG, "BLE broadcast start failed with code: $startStatus")
                        _isBroadcasting.value = false
                        _broadcastEndTargetMs.value = 0L
                        dispatchStatus(onStatus, false, formatAdvertiseError(startStatus, isRu))
                    }
                } catch (e: SecurityException) {
                    Log.w(TAG, "SecurityException starting BLE advertising: ${e.message}")
                    stopAdvertisingAndAwait(cancelHeartbeat = false)
                    dispatchStatus(onStatus, false, if (isRu) "Ошибка безопасности: нет Bluetooth-доступа" else "Security error: Bluetooth access denied")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start BLE advertising: ${e.message}")
                    stopAdvertisingAndAwait(cancelHeartbeat = false)
                    dispatchStatus(onStatus, false, if (isRu) "Сбой запуска: ${e.message}" else "Launch error: ${e.message}")
                }
            }
        }
    }

    /**
     * Updates payload and re-enables the already-registered AdvertisingSet with a new hardware duration.
     * Returns true on success; returns false if no compatible set exists or if the set became stale
     * (e.g. after Bluetooth toggle), so the caller can recreate it cleanly.
     */
    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun tryReuseAdvertisingSet(
        advertiser: BluetoothLeAdvertiser,
        advertiseData: AdvertiseData,
        durationTenMs: Int,
        useLongRange: Boolean
    ): Boolean {
        val existingSet = activeAdvertisingSet ?: return false
        if (currentAdvertiser !== advertiser || activeSetIsLongRange != useLongRange) {
            return false
        }

        return try {
            // If currently transmitting, disable briefly before swapping payload and resetting hw timer.
            if (_isBroadcasting.value) {
                val disableDeferred = CompletableDeferred<Int>()
                pendingEnableDeferred = disableDeferred
                existingSet.enableAdvertising(false, 0, 0)
                withTimeoutOrNull(STOP_AWAIT_TIMEOUT_MS) { disableDeferred.await() }
                pendingEnableDeferred = null
            }

            val dataDeferred = CompletableDeferred<Int>()
            pendingDataSetDeferred = dataDeferred
            existingSet.setAdvertisingData(advertiseData)
            val dataStatus = withTimeoutOrNull(DATA_UPDATE_AWAIT_TIMEOUT_MS) { dataDeferred.await() }
            pendingDataSetDeferred = null
            if (dataStatus != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                Log.w(TAG, "Reusing AdvertisingSet failed on setAdvertisingData (status=$dataStatus); will recreate")
                return false
            }

            val enableDeferred = CompletableDeferred<Int>()
            pendingEnableDeferred = enableDeferred
            existingSet.enableAdvertising(true, durationTenMs, 0)
            val enableStatus = withTimeoutOrNull(START_AWAIT_TIMEOUT_MS) { enableDeferred.await() }
            pendingEnableDeferred = null
            if (enableStatus != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                Log.w(TAG, "Reusing AdvertisingSet failed on enableAdvertising (status=$enableStatus); will recreate")
                return false
            }

            true
        } catch (e: Exception) {
            Log.w(TAG, "Exception reusing AdvertisingSet (${e.message}); will recreate")
            pendingDataSetDeferred = null
            pendingEnableDeferred = null
            false
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun startAdvertisingSetAndAwait(
        advertiser: BluetoothLeAdvertiser,
        advertiseData: AdvertiseData,
        durationTenMs: Int,
        useLongRange: Boolean
    ): Int {
        val parameters = if (useLongRange) {
            AdvertisingSetParameters.Builder()
                .setLegacyMode(false)
                .setConnectable(false)
                .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
                .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
                .setPrimaryPhy(BluetoothDevice.PHY_LE_CODED)
                .setSecondaryPhy(BluetoothDevice.PHY_LE_CODED)
                .build()
        } else {
            AdvertisingSetParameters.Builder()
                .setLegacyMode(true)
                .setConnectable(false)
                .setScannable(false)
                .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
                .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
                .build()
        }

        val startDeferred = CompletableDeferred<Pair<AdvertisingSet?, Int>>()
        val setCallback = object : AdvertisingSetCallback() {
            override fun onAdvertisingSetStarted(advertisingSet: AdvertisingSet?, txPower: Int, status: Int) {
                startDeferred.complete(advertisingSet to status)
            }

            override fun onAdvertisingSetStopped(advertisingSet: AdvertisingSet?) {
                pendingStopDeferred?.complete(Unit)
            }

            override fun onAdvertisingDataSet(advertisingSet: AdvertisingSet?, status: Int) {
                pendingDataSetDeferred?.complete(status)
            }

            override fun onAdvertisingEnabled(advertisingSet: AdvertisingSet?, enable: Boolean, status: Int) {
                val waitingEnable = pendingEnableDeferred
                if (waitingEnable != null && !waitingEnable.isCompleted) {
                    waitingEnable.complete(status)
                    return
                }
                if (!enable) {
                    Log.d(TAG, "BLE hardware burst timer completed (slot retained for reuse)")
                    val completedCallback = this
                    scope.launch {
                        mutex.withLock {
                            if (activeSetCallback === completedCallback) {
                                _isBroadcasting.value = false
                                _broadcastEndTargetMs.value = 0L
                            }
                        }
                    }
                }
            }
        }

        activeSetCallback = setCallback
        currentAdvertiser = advertiser
        activeSetIsLongRange = useLongRange

        try {
            advertiser.startAdvertisingSet(parameters, advertiseData, null, null, null, durationTenMs, 0, setCallback)
        } catch (e: Exception) {
            Log.w(TAG, "Exception starting AdvertisingSet: ${e.message}")
            activeSetCallback = null
            activeAdvertisingSet = null
            activeSetIsLongRange = null
            currentAdvertiser = null
            return AdvertisingSetCallback.ADVERTISE_FAILED_INTERNAL_ERROR
        }

        val result = withTimeoutOrNull(START_AWAIT_TIMEOUT_MS) { startDeferred.await() }
        if (result == null) {
            Log.w(TAG, "Timed out waiting for onAdvertisingSetStarted; cleaning up slot")
            try {
                advertiser.stopAdvertisingSet(setCallback)
            } catch (_: Exception) {}
            activeSetCallback = null
            activeAdvertisingSet = null
            activeSetIsLongRange = null
            currentAdvertiser = null
            return AdvertisingSetCallback.ADVERTISE_FAILED_INTERNAL_ERROR
        }

        val (startedSet, status) = result
        if (status == AdvertisingSetCallback.ADVERTISE_SUCCESS && startedSet != null) {
            activeAdvertisingSet = startedSet
            return AdvertisingSetCallback.ADVERTISE_SUCCESS
        }

        // Start failed: Android already released the wrapper; clear local state without calling stopAdvertisingSet.
        activeSetCallback = null
        activeAdvertisingSet = null
        activeSetIsLongRange = null
        currentAdvertiser = null
        return status
    }

    private fun scheduleHeartbeat(delayMs: Long) {
        _nextHeartbeatTargetMs.value = System.currentTimeMillis() + delayMs
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            delay(delayMs)
            if (!_isBroadcasting.value) {
                triggerFallbackHeartbeat()
            }
        }
    }

    private suspend fun triggerFallbackHeartbeat() {
        val ctx = appContext ?: return
        val cachedSettings = lastSettingsCache
        if (cachedSettings?.role != BleBridgeRole.BROADCASTER) return

        var reading = lastReadingCache
        if (reading == null) {
            val app = ctx as? TirupApplication
            val recent = app?.database?.glucoseReadingDao()?.getRecentReadingsSync(1)?.firstOrNull()?.toDomain()
            reading = recent
        }

        // Schedule next trigger AFTER suspend work completes so we never cancel our own coroutine
        scheduleHeartbeat(300_000L)

        val twoHoursMs = 2 * 60 * 60 * 1000L
        if (reading != null && (System.currentTimeMillis() - reading.timestamp) <= twoHoursMs) {
            Log.i(TAG, "Triggering 5-minute fallback BLE heartbeat broadcast (15s burst)")
            broadcastReading(
                context = ctx,
                reading = reading,
                rateOfChange = lastRateCache,
                iob = reading.iob ?: 0.0,
                settings = cachedSettings,
                burstDurationMs = HEARTBEAT_BURST_MS
            )
        }
    }

    /**
     * Sends a manual test ping burst (30 seconds) for link diagnostics.
     */
    fun broadcastTestPing(
        context: Context,
        reading: GlucoseReading?,
        settings: BleBridgeSettings,
        isRu: Boolean = true,
        onStatus: (Boolean, String) -> Unit
    ) {
        val targetReading = reading ?: GlucoseReading(
            timestamp = System.currentTimeMillis(),
            valueMmol = 6.0,
            trendArrow = "→",
            iob = null,
            cob = null
        )
        broadcastReading(
            context = context,
            reading = targetReading,
            rateOfChange = 0.0,
            iob = targetReading.iob ?: 0.0,
            settings = settings,
            burstDurationMs = TEST_PING_BURST_MS,
            isRu = isRu,
            onStatus = onStatus
        )
    }

    /**
     * Sends a 10-second test ping burst specifically for open-field range testing.
     */
    fun broadcastRangeTestPing(
        context: Context,
        reading: GlucoseReading?,
        settings: BleBridgeSettings,
        durationSec: Int = 10,
        isRu: Boolean = true,
        onStatus: (Boolean, String) -> Unit
    ) {
        val targetReading = reading ?: GlucoseReading(
            timestamp = 0L,
            valueMmol = 0.0,
            trendArrow = "",
            iob = null,
            cob = null
        )
        broadcastReading(
            context = context,
            reading = targetReading,
            rateOfChange = 0.0,
            iob = targetReading.iob ?: 0.0,
            settings = settings,
            burstDurationMs = durationSec * 1000L,
            isRu = isRu,
            onStatus = onStatus
        )
    }

    /**
     * Broadcasts a compact 14-byte Alarm ACK control packet over BLE Legacy 1M PHY so BOTH
     * Legacy and Extended (PHY_LE_ALL_SUPPORTED) scanners catch it reliably on Master and Followers.
     * Works regardless of BleBridgeRole (BROADCASTER or OBSERVER) and uses a dedicated hardware-timed slot
     * so it never disrupts glucose telemetry heartbeats.
     */
    @android.annotation.SuppressLint("MissingPermission")
    fun broadcastAlarmAck(
        context: Context,
        payload: ByteArray,
        burstDurationMs: Long = ALARM_ACK_BURST_MS
    ) {
        if (!hasAdvertisePermission(context)) {
            Log.d(TAG, "Cannot broadcast alarm ACK: BLUETOOTH_ADVERTISE permission not granted")
            return
        }
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bm?.adapter
        if (adapter == null || !adapter.isEnabled) return
        val advertiser = adapter.bluetoothLeAdvertiser ?: return

        val timeoutMs = computeLegacyTimeoutMs(burstDurationMs)
        val advertiseSettings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .setTimeout(timeoutMs)
            .build()

        val advertiseData = AdvertiseData.Builder()
            .addManufacturerData(BlePacketCodec.MANUFACTURER_ID, payload)
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .build()

        scope.launch {
            alarmAckMutex.withLock {
                val hadActiveAck = alarmAckCallback != null
                stopAlarmAckInternal()
                if (hadActiveAck) {
                    delay(LEGACY_STOP_SETTLE_MS)
                }

                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val ackWakeLock = try {
                    pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TIRUp:BleAlarmAckWakeLock")?.apply {
                        setReferenceCounted(false)
                        acquire(WAKE_LOCK_START_TIMEOUT_MS)
                    }
                } catch (_: Exception) { null }

                val cb = object : AdvertiseCallback() {
                    override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                        try { if (ackWakeLock?.isHeld == true) ackWakeLock.release() } catch (_: Exception) {}
                        Log.i(TAG, "BLE alarm ACK broadcast started (${timeoutMs}ms hardware timeout)")
                    }

                    override fun onStartFailure(errorCode: Int) {
                        try { if (ackWakeLock?.isHeld == true) ackWakeLock.release() } catch (_: Exception) {}
                        Log.w(TAG, "BLE alarm ACK broadcast failed with code=$errorCode")
                        val failedCb = this
                        scope.launch {
                            alarmAckMutex.withLock {
                                if (alarmAckCallback === failedCb) {
                                    alarmAckCallback = null
                                    alarmAckAdvertiser = null
                                    alarmAckCleanupJob?.cancel()
                                    alarmAckCleanupJob = null
                                }
                            }
                        }
                    }
                }

                try {
                    alarmAckAdvertiser = advertiser
                    alarmAckCallback = cb
                    advertiser.startAdvertising(advertiseSettings, advertiseData, cb)
                    alarmAckCleanupJob = launch {
                        delay(burstDurationMs + 300L)
                        alarmAckMutex.withLock {
                            if (alarmAckCallback === cb) {
                                stopAlarmAckInternal()
                            }
                        }
                    }
                } catch (e: Exception) {
                    try { if (ackWakeLock?.isHeld == true) ackWakeLock.release() } catch (_: Exception) {}
                    Log.w(TAG, "Failed to start BLE alarm ACK broadcast: ${e.message}")
                    stopAlarmAckInternal()
                }
            }
        }
    }

    private suspend fun stopAlarmAckAndAwait() {
        alarmAckMutex.withLock {
            val hadActiveAck = alarmAckCallback != null
            stopAlarmAckInternal()
            if (hadActiveAck) {
                delay(LEGACY_STOP_SETTLE_MS)
            }
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun stopAlarmAckInternal() {
        try {
            alarmAckCallback?.let { cb -> alarmAckAdvertiser?.stopAdvertising(cb) }
        } catch (_: Exception) {}
        alarmAckCallback = null
        alarmAckAdvertiser = null
        alarmAckCleanupJob?.cancel()
        alarmAckCleanupJob = null
    }

    fun stopAdvertising() {
        scope.launch {
            mutex.withLock {
                stopAdvertisingAndAwait(cancelHeartbeat = true)
            }
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun stopAdvertisingAndAwait(cancelHeartbeat: Boolean = true) {
        var stoppedSomething = false

        val legacyCb = activeCallback
        if (legacyCb != null) {
            try {
                currentAdvertiser?.stopAdvertising(legacyCb)
                stoppedSomething = true
            } catch (_: SecurityException) {
            } catch (_: Exception) {}
            activeCallback = null
        }

        val setCb = activeSetCallback
        if (setCb != null) {
            val stopDeferred = CompletableDeferred<Unit>()
            pendingStopDeferred = stopDeferred
            try {
                currentAdvertiser?.stopAdvertisingSet(setCb)
                stoppedSomething = true
                withTimeoutOrNull(STOP_AWAIT_TIMEOUT_MS) { stopDeferred.await() }
            } catch (_: SecurityException) {
            } catch (_: Exception) {}
            pendingStopDeferred = null
            activeSetCallback = null
        }

        pendingDataSetDeferred = null
        pendingEnableDeferred = null
        activeAdvertisingSet = null
        activeSetIsLongRange = null
        currentAdvertiser = null
        _isBroadcasting.value = false
        _broadcastEndTargetMs.value = 0L
        cleanupBurstJob?.cancel()
        cleanupBurstJob = null
        if (cancelHeartbeat) {
            heartbeatJob?.cancel()
            heartbeatJob = null
            _nextHeartbeatTargetMs.value = 0L
            lastSettingsCache = null
        }
        releaseStartWakeLock()

        if (stoppedSomething) {
            delay(POST_STOP_SETTLE_MS)
        }
    }

    fun isBluetoothEnabled(context: Context): Boolean {
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return false
        return bm.adapter?.isEnabled == true
    }

    fun isLongRangeSupported(context: Context): Boolean {
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return false
        val adapter = bm.adapter ?: return false
        return isLongRangeSupported(adapter)
    }

    fun isLongRangeSupported(adapter: BluetoothAdapter): Boolean {
        return try {
            adapter.isLeCodedPhySupported && adapter.isLeExtendedAdvertisingSupported
        } catch (_: Exception) {
            false
        }
    }

    fun hasAdvertisePermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED
        } else {
            true // Prior to Android 12, BLUETOOTH / BLUETOOTH_ADMIN in manifest suffice
        }
    }

    private fun getBatteryLevel(context: Context): Int {
        return try {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        } catch (_: Exception) {
            -1
        }
    }
}
