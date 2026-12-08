package com.tirup.app

import android.app.Application
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import com.tirup.app.data.importer.StreamingGlucoseImporter
import com.tirup.app.data.local.AppDatabase
import com.tirup.app.data.receiver.DexdripBroadcastReceiver
import com.tirup.app.data.repository.GlucoseRepositoryImpl
import com.tirup.app.data.repository.SettingsRepositoryImpl
import com.tirup.app.domain.repository.GlucoseRepository
import com.tirup.app.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class TirupApplication : Application() {

    lateinit var database: AppDatabase
        private set

    lateinit var glucoseRepository: GlucoseRepository
        private set

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var streamingImporter: StreamingGlucoseImporter
        private set

    private val dynamicReceiver = DexdripBroadcastReceiver()

    override fun onCreate() {
        super.onCreate()
        instance = this
        initCursorWindowSize()

        database = AppDatabase.getInstance(this)
        glucoseRepository = GlucoseRepositoryImpl(database)
        settingsRepository = SettingsRepositoryImpl(this)
        streamingImporter = StreamingGlucoseImporter(this, database)

        registerDynamicReceivers()
        registerScreenOnWidgetRefresh()

        com.tirup.app.data.alert.GlucoseAlertManager.initChannels(this)
        com.tirup.app.data.alert.AlarmSyncManager.remoteAckHandler = { ctx, packet, transport ->
            com.tirup.app.data.alert.GlucoseAlertManager.applyRemoteAlarmAck(ctx, packet, transport)
        }
        // Purge any legacy TIRUP_ACK technical notes previously stored in Room
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try { database.treatmentDao().deleteTechnicalAckNotes() } catch (_: Exception) {}
        }
        com.tirup.app.data.backup.AutoBackupManager.scheduleNextDailyBackup(this)
        com.tirup.app.data.worker.WeeklyDigestWorker.schedule(this)
        com.tirup.app.data.worker.DeviceStatusReminderWorker.schedule(this)
        com.tirup.app.data.worker.Hba1cReminderWorker.schedule(this)
        com.tirup.app.data.worker.YearEndDigestWorker.schedule(this)
        com.tirup.app.data.ble.BleObserverManager.syncWithSettings(this, settingsRepository, glucoseRepository)
        com.tirup.app.data.network.XdripLanManager.syncWithSettings(this, settingsRepository, glucoseRepository, database)
        com.tirup.app.data.network.NightscoutStatusManager.syncWithSettings(this, settingsRepository, glucoseRepository)
        com.tirup.app.presentation.aod.AodScreenOffManager.init(this)

        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            glucoseRepository.ensureDailySummariesUpToDate()
            com.tirup.app.data.backup.AutoBackupManager.maybeTriggerAutoBackup(this@TirupApplication, database, settingsRepository)
            try {
                val settings = settingsRepository.getSettings().first()
                val historicalBest = glucoseRepository.getHistoricalBestStreak()
                var updatedSettings = settings
                if (historicalBest > updatedSettings.bestStreakDays) {
                    updatedSettings = updatedSettings.copy(bestStreakDays = historicalBest)
                }
                if (!updatedSettings.isWeeklyDigestEnabled) {
                    updatedSettings = updatedSettings.copy(isWeeklyDigestEnabled = true)
                }
                if (updatedSettings != settings) {
                    settingsRepository.updateSettings(updatedSettings)
                }
                if (updatedSettings.isFloatingBubbleEnabled && android.provider.Settings.canDrawOverlays(this@TirupApplication)) {
                    com.tirup.app.presentation.overlay.FloatingBubbleService.start(this@TirupApplication)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun registerDynamicReceivers() {
        val filter = IntentFilter().apply {
            addAction("com.eveningoutpost.dexdrip.BgEstimate")
            addAction("com.eveningoutpost.dexdrip.BgEstimate.NEW_DATA")
            addAction("com.eveningoutpost.dexdrip.ACTION_NEW_BG_ESTIMATE")
            addAction("com.eveningoutpost.dexdrip.ACTION_NEW_BG")
            addAction("com.eveningoutpost.dexdrip.watch.wearintegration.BROADCAST_SERVICE_SENDER")
            addAction("info.nightscout.androidaps.status")
            addAction("glucodata.Minute")
            addAction("de.michelinside.glucodatahandler.GLUCODATA")
            addAction("de.michelinside.glucodatahandler.MINUTE")
            addAction("info.nightscout.android.NEW_SGV")
            addAction("info.nightscout.android.EXTRA_DATA")
            addAction("com.juggluco.action.NEW_GLUCOSE")
            addAction("com.dexcom.g6.ACTION_NEW_BG")
            addAction("com.dexcom.cgm.ACTION_NEW_BG")
        }

        try {
            ContextCompat.registerReceiver(
                this,
                dynamicReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private val screenOnReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (context == null) return
            if (intent?.action == android.content.Intent.ACTION_SCREEN_ON ||
                intent?.action == android.content.Intent.ACTION_USER_PRESENT
            ) {
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    com.tirup.app.presentation.widget.TirupWidgetUpdater.flushPendingScreenOffUpdate(context.applicationContext)
                }
            }
        }
    }

    private fun registerScreenOnWidgetRefresh() {
        try {
            val filter = IntentFilter().apply {
                addAction(android.content.Intent.ACTION_SCREEN_ON)
                addAction(android.content.Intent.ACTION_USER_PRESENT)
            }
            ContextCompat.registerReceiver(
                this,
                screenOnReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (e: Exception) {
            android.util.Log.w("TirupApplication", "Failed to register screen-on widget receiver: ${e.message}")
        }
    }

    private fun initCursorWindowSize() {
        try {
            val field = android.database.CursorWindow::class.java.getDeclaredField("sCursorWindowSize")
            field.isAccessible = true
            field.set(null, 50 * 1024 * 1024) // 50 MB safety window
        } catch (e: Throwable) {
            android.util.Log.w("TirupApplication", "Could not adjust CursorWindow size: ${e.message}")
        }
    }

    companion object {
        lateinit var instance: TirupApplication
            private set
    }
}
