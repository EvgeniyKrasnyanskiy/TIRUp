package com.tirup.app.data.alert

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.graphics.drawable.IconCompat
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StrikethroughSpan
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.text.HtmlCompat
import com.tirup.app.R
import com.tirup.app.data.receiver.AlertActionReceiver
import com.tirup.app.domain.calculator.DetectedPattern
import com.tirup.app.domain.calculator.GlucoseTrendPredictor
import com.tirup.app.domain.calculator.PatternSeverity
import com.tirup.app.domain.calculator.PredictedEvent
import com.tirup.app.domain.calculator.TargetCompensatorCalculator
import com.tirup.app.domain.model.AlertSettings
import com.tirup.app.domain.model.GlucoseReading
import com.tirup.app.domain.model.GlucoseUnit
import com.tirup.app.domain.model.PatientProfile
import com.tirup.app.domain.model.TargetMode
import com.tirup.app.domain.model.UserSettings
import com.tirup.app.domain.model.formatDeviceRemainingTime
import com.tirup.app.presentation.MainActivity
import com.tirup.app.presentation.alert.PatientCriticalHypoActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

enum class AlertTier {
    PREDICTIVE,  // Tier 1: Soft / Упреждающий за 15 мин
    MAIN,        // Tier 2: Confirmed 5 points / Основной (тройной сигнал)
    CRITICAL,    // Tier 3: Prolonged / Критический «кричащий» (сирена 12 сек)
    SIGNAL_LOSS, // Tier 4: Signal Loss / Потеря связи (>20 мин)
    RAPID_CHANGE // Speed Alerts: Резкое падение / Резкий рост
}

data class ActiveAlertBanner(
    val tier: AlertTier,
    val title: String,
    val message: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class AlertLogEntry(
    val id: Long = System.currentTimeMillis(),
    val timestamp: Long = System.currentTimeMillis(),
    val tier: AlertTier,
    val title: String,
    val text: String,
    val titleEn: String = "",
    val textEn: String = "",
    val isTest: Boolean = false
) {
    fun localizedTitle(isRu: Boolean): String {
        if (!isRu && titleEn.isNotBlank()) return titleEn
        if (isRu && hasCyrillicChars(title)) return title
        if (!isRu && !hasCyrillicChars(title)) return title
        return translateAlertTitle(title, isRu)
    }

    fun localizedText(isRu: Boolean): String {
        if (!isRu && textEn.isNotBlank()) return textEn
        if (isRu && hasCyrillicChars(text)) return text
        if (!isRu && !hasCyrillicChars(text)) return text
        return translateAlertText(text, isRu)
    }

    companion object {
        private fun hasCyrillicChars(str: String): Boolean {
            return str.any { it in '\u0400'..'\u04FF' }
        }

        fun translateAlertTitle(title: String, toRu: Boolean): String {
            return if (toRu) {
                title
                    .replace("🔔 Test Alert", "🔔 Тест оповещения")
                    .replace("⚡ PREDICTIVE: IMMINENT HYPO", "⚡ УПРЕЖДЕНИЕ: СКОРАЯ ГИПОГЛИКЕМИЯ")
                    .replace("🚨 EXTREMELY LOW GLUCOSE!", "🚨 ЭКСТРЕМАЛЬНО НИЗКИЙ САХАР!")
                    .replace("🚨 PROLONGED HYPO", "🚨 ЗАТЯЖНАЯ ГИПОГЛИКЕМИЯ")
                    .replace("🚨 EXTREMELY HIGH GLUCOSE!", "🚨 ЭКСТРЕМАЛЬНО ВЫСОКИЙ САХАР!")
                    .replace("🚨 PROLONGED HYPER", "🚨 ЗАТЯЖНАЯ ГИПЕРГЛИКЕМИЯ")
                    .replace("🔔 Glucose Below Target!", "🔔 Сахар ниже нормы!")
                    .replace("🔔 Glucose Above Target!", "🔔 Сахар выше нормы!")
                    .replace("⚡ Predicted Low", "⚡ Прогноз гипогликемии")
                    .replace("⚡ Predicted High", "⚡ Прогноз гипергликемии")
                    .replace("🔻 Low Glucose", "🔻 Низкий сахар")
                    .replace("🔺 High Glucose", "🔺 Высокий сахар")
                    .replace("Predict: LOW ~ at", "Прогноз: ГИПО ~ в")
                    .replace("Predict: HIGH ~ at", "Прогноз: ГИПЕР ~ в")
                    .replace("📡 Sensor Signal Lost", "📡 Потеря связи с сенсором")
                    .replace("🔋 Critical battery:", "🔋 Критический разряд:")
                    .replace("🔋 Very low battery:", "🔋 Сильный разряд батареи:")
                    .replace("🔋 Low battery:", "🔋 Низкий заряд батареи:")
                    .replace(" min", " мин")
                    .replace(" MIN", " МИН")
            } else {
                title
                    .replace("🔔 Тест оповещения", "🔔 Test Alert")
                    .replace("⚡ УПРЕЖДЕНИЕ: СКОРАЯ ГИПОГЛИКЕМИЯ", "⚡ PREDICTIVE: IMMINENT HYPO")
                    .replace("🚨 ЭКСТРЕМАЛЬНО НИЗКИЙ САХАР!", "🚨 EXTREMELY LOW GLUCOSE!")
                    .replace("🚨 ЗАТЯЖНАЯ ГИПОГЛИКЕМИЯ", "🚨 PROLONGED HYPO")
                    .replace("🚨 ЭКСТРЕМАЛЬНО ВЫСОКИЙ САХАР!", "🚨 EXTREMELY HIGH GLUCOSE!")
                    .replace("🚨 ЗАТЯЖНАЯ ГИПЕРГЛИКЕМИЯ", "🚨 PROLONGED HYPER")
                    .replace("🔔 Сахар ниже нормы!", "🔔 Glucose Below Target!")
                    .replace("🔔 Сахар выше нормы!", "🔔 Glucose Above Target!")
                    .replace("⚡ Прогноз гипогликемии", "⚡ Predicted Low")
                    .replace("⚡ Прогноз гипергликемии", "⚡ Predicted High")
                    .replace("🔻 Низкий сахар", "🔻 Low Glucose")
                    .replace("🔺 Высокий сахар", "🔺 High Glucose")
                    .replace("Прогноз: ГИПО ~ в", "Predict: LOW ~ at")
                    .replace("Прогноз: ГИПЕР ~ в", "Predict: HIGH ~ at")
                    .replace("📡 Потеря связи с сенсором", "📡 Sensor Signal Lost")
                    .replace("🔋 Критический разряд:", "🔋 Critical battery:")
                    .replace("🔋 Сильный разряд батареи:", "🔋 Very low battery:")
                    .replace("🔋 Низкий заряд батареи:", "🔋 Low battery:")
                    .replace(" мин", " min")
                    .replace(" МИН", " MIN")
            }
        }

        fun translateAlertText(text: String, toRu: Boolean): String {
            return if (toRu) {
                text
                    .replace("Current glucose:", "Текущий сахар:")
                    .replace("Take fast-acting carbs now!", "Срочно примите быстрые углеводы!")
                    .replace("Check ketones and take correction bolus!", "Проверьте кетоны и сделайте коррекцию!")
                    .replace("Check insulin delivery and ketones.", "Проверьте помпу/подколку и кетоны.")
                    .replace("Testing sound and vibration for", "Проверка громкости и вибрации для уровня")
                    .replace("Glucose dropping rapidly:", "Сахар стремительно падает:")
                    .replace("Take carbs now!", "Примите углеводы!")
                    .replace("Glucose:", "Глюкоза:")
                    .replace("Glucose", "Сахар")
                    .replace("below threshold", "ниже порога")
                    .replace("below", "ниже")
                    .replace("above threshold", "выше порога")
                    .replace("above", "выше")
                    .replace("threshold", "порога")
                    .replace("dropping at", "падает со скоростью")
                    .replace("rising at", "растёт со скоростью")
                    .replace("Expected", "Ожидается")
                    .replace(" at ", " в ")
                    .replace("rate:", "скорость:")
                    .replace("mmol/L/min.", "ммоль/л/мин.")
                    .replace("mmol/L/min", "ммоль/л/мин")
                    .replace("mmol/min", "ммоль/мин")
                    .replace("mmol/L", "ммоль/л")
                    .replace("No CGM readings for", "Нет данных от сенсора более")
                    .replace("Check Bluetooth and transmitter.", "Проверьте Bluetooth и трансмиттер.")
                    .replace("Only ", "Осталось ")
                    .replace(" remaining. Connect charger to keep glucose monitoring active.", "%. Подключите зарядное устройство, чтобы не прерывать мониторинг глюкозы.")
                    .replace(" min.", " мин.")
                    .replace(" min", " мин")
            } else {
                text
                    .replace("Текущий сахар:", "Current glucose:")
                    .replace("Срочно примите быстрые углеводы!", "Take fast-acting carbs now!")
                    .replace("Проверьте кетоны и сделайте коррекцию!", "Check ketones and take correction bolus!")
                    .replace("Проверьте помпу/подколку и кетоны.", "Check insulin delivery and ketones.")
                    .replace("Проверка громкости и вибрации для уровня", "Testing sound and vibration for")
                    .replace("Сахар стремительно падает:", "Glucose dropping rapidly:")
                    .replace("Примите углеводы!", "Take carbs now!")
                    .replace("Глюкоза:", "Glucose:")
                    .replace("Сахар", "Glucose")
                    .replace("ниже порога", "below threshold")
                    .replace("выше порога", "above threshold")
                    .replace("порога", "threshold")
                    .replace("падает со скоростью", "dropping at")
                    .replace("растёт со скоростью", "rising at")
                    .replace("Ожидается", "Expected")
                    .replace(" в ", " at ")
                    .replace("скорость:", "rate:")
                    .replace("ммоль/л/мин.", "mmol/L/min.")
                    .replace("ммоль/л/мин", "mmol/L/min")
                    .replace("ммоль/мин", "mmol/min")
                    .replace("ммоль/л", "mmol/L")
                    .replace("Нет данных от сенсора более", "No CGM readings for")
                    .replace("Проверьте Bluetooth и трансмиттер.", "Check Bluetooth and transmitter.")
                    .replace("Осталось ", "Only ")
                    .replace("%. Подключите зарядное устройство, чтобы не прерывать мониторинг глюкозы.", "% remaining. Connect charger to keep glucose monitoring active.")
                    .replace(" мин.", " min.")
                    .replace(" мин", " min")
            }
        }
    }
}

object GlucoseAlertManager {

    private const val TAG = "GlucoseAlertManager"

    private val _activeAlertBanner = kotlinx.coroutines.flow.MutableStateFlow<ActiveAlertBanner?>(null)
    val activeAlertBanner: kotlinx.coroutines.flow.StateFlow<ActiveAlertBanner?> = _activeAlertBanner

    private val _dailyAlertLogs = kotlinx.coroutines.flow.MutableStateFlow<List<AlertLogEntry>>(emptyList())
    val dailyAlertLogs: kotlinx.coroutines.flow.StateFlow<List<AlertLogEntry>> = _dailyAlertLogs

    fun logAlert(
        tier: AlertTier,
        title: String,
        text: String,
        titleEn: String = "",
        textEn: String = "",
        isTest: Boolean = false
    ) {
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val todayStart = calendar.timeInMillis
        val newEntry = AlertLogEntry(
            id = System.currentTimeMillis() + (0..999).random(),
            timestamp = System.currentTimeMillis(),
            tier = tier,
            title = title,
            text = text,
            titleEn = titleEn,
            textEn = textEn,
            isTest = isTest
        )
        val current = _dailyAlertLogs.value.filter { it.timestamp >= todayStart }
        _dailyAlertLogs.value = listOf(newEntry) + current
    }

    fun clearDailyAlertLogs() {
        _dailyAlertLogs.value = emptyList()
    }

    fun clearActiveAlertBanner() {
        _activeAlertBanner.value = null
    }

    // Notification Channel Groups
    const val GROUP_ALERTS = "group_tirup_alerts"
    const val GROUP_STATUS = "group_tirup_status"
    const val GROUP_REMINDERS = "group_tirup_reminders"

    const val CHANNEL_PREDICTIVE = "tirup_alert_predictive_v3"
    const val CHANNEL_MAIN = "tirup_alert_main_v2"
    const val CHANNEL_CRITICAL = "tirup_alert_critical_v2"
    const val CHANNEL_SIGNAL_LOSS = "tirup_alert_signal_loss_v3"
    const val CHANNEL_RAPID_CHANGE = "tirup_alert_rapid_change_v1"
    const val CHANNEL_PATTERNS = "tirup_patterns_v1"
    const val CHANNEL_COMPENSATOR = "tirup_compensator_v1"
    const val CHANNEL_LOCKSCREEN = "tirup_lockscreen_status_v1"
    const val CHANNEL_WEEKLY_DIGEST = "tirup_weekly_digest_v1"
    const val CHANNEL_DEVICE_REMINDER = "tirup_device_reminder_v1"
    const val CHANNEL_HBA1C_REMINDER = "tirup_hba1c_reminder_v1"
    const val CHANNEL_YEAR_END_DIGEST = "tirup_year_end_v1"

    const val NOTIFICATION_ID_LOCKSCREEN = 1000
    const val NOTIFICATION_ID_PREDICTIVE = 1001
    const val NOTIFICATION_ID_MAIN = 1002
    const val NOTIFICATION_ID_CRITICAL = 1003
    const val NOTIFICATION_ID_SIGNAL_LOSS = 1004
    const val NOTIFICATION_ID_LAST_CHANCE = 1005
    const val NOTIFICATION_ID_LOW_BATTERY = 1006
    const val NOTIFICATION_ID_RAPID_CHANGE = 1007
    const val NOTIFICATION_ID_WEEKLY_DIGEST = 6000
    const val NOTIFICATION_ID_SENSOR_REMINDER = 9201
    const val NOTIFICATION_ID_PUMP_REMINDER = 9202
    const val NOTIFICATION_ID_LANCET_REMINDER = 9203
    const val NOTIFICATION_ID_HBA1C_REMINDER = 9204
    const val NOTIFICATION_ID_YEAR_END_DIGEST = 9205

    const val EXTRA_GOTO_WEEKLY_DIGEST = "com.tirup.app.GOTO_WEEKLY_DIGEST"
    const val EXTRA_GOTO_HBA1C = "com.tirup.app.GOTO_HBA1C"
    const val EXTRA_GOTO_YEAR_END = "com.tirup.app.GOTO_YEAR_END"
    const val EXTRA_YEAR = "com.tirup.app.EXTRA_YEAR"

    // Timestamps for Smart Snooze / Anti-spam (Atomic for complete thread-safety)
    private val lastHypoAlertTimestamp = AtomicLong(0L)
    private val lastBatteryAlertThreshold = AtomicInteger(100)
    private val lastHyperAlertTimestamp = AtomicLong(0L)
    private val lastPredictiveAlertTimestamp = AtomicLong(0L)
    private val lastRapidChangeAlertTimestamp = AtomicLong(0L)
    private val lastSignalLossAlertTimestamp = AtomicLong(0L)
    private val signalLossAlertCount = AtomicInteger(0)

    // Adaptive Snooze tracking
    private val userAcknowledgedHypoTimestamp = AtomicLong(0L)
    private val userAcknowledgedHyperTimestamp = AtomicLong(0L)

    // Universal explicit snooze-until timestamps (local + remote synced across Master & Followers)
    private val snoozedHypoUntilMs = AtomicLong(0L)
    private val snoozedHyperUntilMs = AtomicLong(0L)
    private val snoozedPredictiveUntilMs = AtomicLong(0L)
    private val snoozedRapidChangeUntilMs = AtomicLong(0L)
    private val snoozedSignalLossUntilMs = AtomicLong(0L)
    private val snoozedLowBatteryUntilMs = AtomicLong(0L)

    private val activeAlertScopeMask = AtomicInteger(0)
    private val isCriticalHypoAlarmActive = java.util.concurrent.atomic.AtomicBoolean(false)

    private val _criticalAlarmActiveFlow = kotlinx.coroutines.flow.MutableStateFlow(false)
    val criticalAlarmActiveFlow: kotlinx.coroutines.flow.StateFlow<Boolean> = _criticalAlarmActiveFlow

    @Volatile
    var isCriticalAlarmActive: Boolean = false
        private set

    @Volatile
    private var appContext: Context? = null

    private var flashJob: Job? = null
    private var emergencySmsJob: Job? = null
    private var rescueWakeLock: android.os.PowerManager.WakeLock? = null

    @Volatile
    private var initializedChannelsLocale: String? = null
    private val channelInitLock = Any()

    fun initChannels(context: Context, force: Boolean = false) {
        appContext = context.applicationContext
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val localeTag = context.resources.configuration.locales[0].language
        if (!force && initializedChannelsLocale == localeTag) return

        synchronized(channelInitLock) {
            if (!force && initializedChannelsLocale == localeTag) return

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

            // Delete old v1/v2 channels that had system sound attached, didn't bypass DND, or need title refresh
            listOf(
                "channel_caregiver_sos_v1",
                "tirup_alert_predictive",
                "tirup_alert_predictive_v2",
                "tirup_alert_main",
                "tirup_alert_critical",
                "tirup_alert_signal_loss_v2"
            ).forEach { id ->
                try { nm.deleteNotificationChannel(id) } catch (_: Exception) {}
            }

            // Register Notification Channel Groups for clean categorized layout in Android settings
            val isRu = localeTag.startsWith("ru")
        nm.createNotificationChannelGroup(
            NotificationChannelGroup(
                GROUP_ALERTS,
                if (isRu) "1. 🚨 Тревоги и экстренный SOS" else "1. 🚨 Alarms & Emergency SOS"
            )
        )
        nm.createNotificationChannelGroup(
            NotificationChannelGroup(
                GROUP_STATUS,
                if (isRu) "3. 📊 Мониторинг и статус" else "3. 📊 Monitoring & Status"
            )
        )
        nm.createNotificationChannelGroup(
            NotificationChannelGroup(
                GROUP_REMINDERS,
                if (isRu) "2. 🔔 Напоминания и отчеты" else "2. 🔔 Reminders & Reports"
            )
        )

        // Initialize Caregiver / Follower SOS channel
        CaregiverSosAlarmManager.initChannel(nm, isRu)

        // Tier 1: Predictive (Soft) - sound handled purely by MedicalSoundPlayer, high importance for heads-up visibility
        val predictiveChannel = NotificationChannel(
            CHANNEL_PREDICTIVE,
            if (isRu) "Предиктивные тревоги (за 15 мин)" else "Predictive Alerts (15 min)",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            group = GROUP_ALERTS
            description = if (isRu) "Мягкие упреждающие сигналы о скором выходе за целевой диапазон"
            else "Early predictive alerts before leaving the target glucose range"
            setSound(null, null)
            enableVibration(false)
        }

        // Tier 2: Main (Confirmed 5 points) - sound handled purely by MedicalSoundPlayer
        val mainChannel = NotificationChannel(
            CHANNEL_MAIN,
            if (isRu) "Основные тревоги (5 точек)" else "Main Glucose Alerts (5 points)",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            group = GROUP_ALERTS
            description = if (isRu) "Уверенные сигналы при подтверждённом выходе сахара за целевой диапазон"
            else "Confirmed alerts when glucose exits the target range across consecutive points"
            setSound(null, null)
            enableVibration(false)
        }

        // Tier 3: Critical (Prolonged or extreme) - sound handled purely by MedicalSoundPlayer on USAGE_ALARM
        val criticalChannel = NotificationChannel(
            CHANNEL_CRITICAL,
            if (isRu) "Критические тревоги («кричащие»)" else "Critical Alarms (Urgent)",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            group = GROUP_ALERTS
            description = if (isRu) "Громкие настойчивые тревоги при затяжной гипо/гипергликемии или экстремальных значениях"
            else "Loud alarms for prolonged hypo/hyperglycemia or extreme glucose thresholds"
            setSound(null, null)
            enableVibration(false)
            setBypassDnd(true)
        }

        // Tier 4: Signal Loss (No readings >20 min) - Critical Alarm, bypass DND
        val signalLossChannel = NotificationChannel(
            CHANNEL_SIGNAL_LOSS,
            if (isRu) "Потеря сигнала сенсора (>20 мин)" else "Sensor Signal Loss (>20 min)",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            group = GROUP_ALERTS
            description = if (isRu) "Оповещения при отсутствии свежих данных от трансмиттера/сенсора (пробуждение и настойчивые повторы)"
            else "Alerts when no CGM readings are received (screen wakeup and scheduled retries)"
            setSound(null, null)
            enableVibration(false)
            setBypassDnd(true)
        }

        // Speed Alerts: Rapid Change (Falling / Rising Fast)
        val rapidChangeChannel = NotificationChannel(
            CHANNEL_RAPID_CHANGE,
            if (isRu) "Скоростные тревоги (резкое изменение)" else "Rapid Change Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            group = GROUP_ALERTS
            description = if (isRu) "Сигналы при резком падении или быстром росте сахара"
            else "Alerts for rapid fall or rise in glucose"
            setSound(null, null)
            enableVibration(false)
        }

        // Tier 5: Daily Compensator (Last Chance TIR)
        val compensatorChannel = NotificationChannel(
            CHANNEL_COMPENSATOR,
            if (isRu) "Компенсатор цели (Суточный TIR)" else "Target Compensator (Daily TIR)",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            group = GROUP_ALERTS
            description = if (isRu) "Мотивирующие уведомления о критическом запасе времени для достижения суточного TIR"
            else "Motivational notifications when daily target time buffer is running low"
            setSound(null, null)
            enableVibration(false)
        }

        // Lockscreen / Ongoing Glucose Status
        val lockscreenChannel = NotificationChannel(
            CHANNEL_LOCKSCREEN,
            if (isRu) "Текущий сахар (экран блокировки / шторка)" else "Current Glucose (Lockscreen / Status)",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            group = GROUP_STATUS
            description = if (isRu) "Постоянный статус сахара, тренда и TIR на экране блокировки и в панели уведомлений"
            else "Persistent notification of glucose, trend arrow, and TIR in shade and lockscreen"
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }

        // Weekly Sunday Digest
        val weeklyDigestChannel = NotificationChannel(
            CHANNEL_WEEKLY_DIGEST,
            if (isRu) "Воскресный дайджест" else "Weekly Sunday Digest",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            group = GROUP_STATUS
            description = if (isRu) "Еженедельная аналитическая сводка прогресса TIR, вариабельности и стабильности"
            else "Weekly analytical summary of TIR progress, variability, and clinical insights"
            setSound(null, null)
            enableVibration(false)
        }

        nm.createNotificationChannel(predictiveChannel)
        nm.createNotificationChannel(mainChannel)
        nm.createNotificationChannel(criticalChannel)
        nm.createNotificationChannel(signalLossChannel)
        nm.createNotificationChannel(rapidChangeChannel)
        nm.createNotificationChannel(compensatorChannel)
        nm.createNotificationChannel(lockscreenChannel)
        nm.createNotificationChannel(weeklyDigestChannel)

        NotificationChannel(
            CHANNEL_DEVICE_REMINDER,
            if (isRu) "Напоминания об устройствах" else "Device & Supplies Reminders",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            group = GROUP_REMINDERS
            description = if (isRu) "Напоминания о замене сенсора CGM и инфузионного набора"
            else "Reminders for CGM sensor, infusion set, and lancet changes"
            enableLights(true)
            lightColor = Color.CYAN
        }.also { nm.createNotificationChannel(it) }

        NotificationChannel(
            CHANNEL_HBA1C_REMINDER,
            if (isRu) "Напоминания об анализах (HbA1c)" else "HbA1c Milestone Reminder",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            group = GROUP_REMINDERS
            description = if (isRu) "Ежеквартальные напоминания о сдаче HbA1c и корреляция с GMI сенсора"
            else "Quarterly reminders for venous HbA1c lab tests and sensor GMI correlation"
            enableLights(true)
            lightColor = Color.RED
        }.also { nm.createNotificationChannel(it) }

        NotificationChannel(
            CHANNEL_YEAR_END_DIGEST,
            if (isRu) "Итоги года" else "Year-End Digest (Dec 31)",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            group = GROUP_REMINDERS
            description = if (isRu) "Праздничный годовой отчёт и статистика компенсации диабета 31 декабря"
            else "Annual summary and diabetes management milestones on December 31"
            enableLights(true)
            lightColor = Color.parseColor("#10B981")
        }.also { nm.createNotificationChannel(it) }

            initializedChannelsLocale = localeTag
        }
    }

    /**
     * Posts a notification for the Sunday Weekly Digest.
     */
    fun showDeviceReminderNotification(
        context: Context,
        deviceType: Int, // 0 = Sensor, 1 = Pump, 2 = Lancet
        millisRemaining: Long,
        isRu: Boolean
    ) {
        val notifId = when (deviceType) {
            0 -> NOTIFICATION_ID_SENSOR_REMINDER
            1 -> NOTIFICATION_ID_PUMP_REMINDER
            else -> NOTIFICATION_ID_LANCET_REMINDER
        }

        val isExpired = millisRemaining <= 0L
        val expiredHours = if (isExpired) (-millisRemaining / 3600_000L).toInt().coerceAtLeast(1) else 0

        val timeStr = if (isExpired) {
            if (isRu) "$expiredHours ч назад" else "$expiredHours h ago"
        } else {
            formatDeviceRemainingTime(
                millisRemaining = millisRemaining,
                installedAt = 1L,
                isRu = isRu,
                isCompact = false
            ).removePrefix(if (isRu) "Осталось: " else "Remaining: ")
        }

        val title: String
        val text: String
        when (deviceType) {
            0 -> {
                if (isExpired) {
                    title = if (isRu) "⚠️ Срок сенсора CGM истёк" else "⚠️ CGM Sensor Expired"
                    text = if (isRu) "Срок службы сенсора истёк $timeStr. Установите новый сенсор." else "Sensor expired $timeStr. Install a new one."
                } else {
                    title = if (isRu) "📡 Скоро замена сенсора CGM" else "📡 CGM Sensor Expiring Soon"
                    text = if (isRu) "Осталось $timeStr. Заранее подготовьте новый сенсор (1–2 дня на прогрев)." else "$timeStr remaining. Prepare a new sensor early (1–2 days warm-up)."
                }
            }
            1 -> {
                if (isExpired) {
                    title = if (isRu) "⚠️ Срок инфузионного набора истёк" else "⚠️ Infusion Set Expired"
                    text = if (isRu) "Срок службы набора истёк $timeStr. Смените набор немедленно." else "Infusion set expired $timeStr. Change it immediately."
                } else {
                    title = if (isRu) "💉 Скоро замена инфузионного набора" else "💉 Infusion Set Expiring Soon"
                    text = if (isRu) "Осталось $timeStr до замены инфузионного набора помпы." else "$timeStr until infusion set change."
                }
            }
            else -> {
                if (isExpired) {
                    title = if (isRu) "⚠️ Срок ланцета истёк" else "⚠️ Lancet Expired"
                    text = if (isRu) "Срок использования ланцета истёк $timeStr. Установите новый ланцет." else "Lancet expired $timeStr. Replace lancet."
                } else {
                    title = if (isRu) "📍 Скоро замена ланцета" else "📍 Lancet Expiring Soon"
                    text = if (isRu) "Осталось $timeStr до замены ланцета прокалывателя." else "$timeStr until lancet change."
                }
            }
        }

        val intent = Intent(context, com.tirup.app.presentation.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context, notifId, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_DEVICE_REMINDER)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(notifId, notification)
        } catch (e: Exception) {
            Log.e(TAG, "showDeviceReminderNotification error", e)
        }
    }

    fun cancelDeviceReminderNotification(context: Context, deviceType: Int) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val notifId = when (deviceType) {
            0 -> NOTIFICATION_ID_SENSOR_REMINDER
            1 -> NOTIFICATION_ID_PUMP_REMINDER
            else -> NOTIFICATION_ID_LANCET_REMINDER
        }
        notificationManager?.cancel(notifId)
    }

    fun showWeeklyDigestNotification(
        context: Context,
        digest: com.tirup.app.domain.model.WeeklyDigest,
        isRu: Boolean
    ) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        initChannels(context)

        val appIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_GOTO_WEEKLY_DIGEST, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_WEEKLY_DIGEST,
            appIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val digestCategory = if (isRu) "Недельный дайджест" else "Weekly Digest"
        val title = digestCategory
        val shortText = digest.headline
        val bigText = buildString {
            append(digest.headline).append("\n\n")
            if (isRu) append("Сводка за неделю:\n") else append("Weekly summary:\n")
            digest.keyInsights.forEach { insight ->
                append("• ").append(insight).append("\n")
            }
            if (digest.recommendation.isNotBlank()) {
                append("\n💡 ").append(digest.recommendation)
            }
        }.trim()

        val builder = NotificationCompat.Builder(context, CHANNEL_WEEKLY_DIGEST)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setColor(Color.parseColor("#38BDF8"))
            .setSubText(digestCategory)
            .setContentTitle(title)
            .setContentText(shortText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        nm.notify(NOTIFICATION_ID_WEEKLY_DIGEST, builder.build())
    }

    fun cancelWeeklyDigestNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(NOTIFICATION_ID_WEEKLY_DIGEST)
    }

    fun showHba1cReminderNotification(
        context: Context,
        elapsedDays: Int,
        gmi: Double?,
        meanMmol: Double?,
        isRepeat: Boolean,
        isRu: Boolean
    ) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        initChannels(context)

        val appIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_GOTO_HBA1C, true)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_HBA1C_REMINDER,
            appIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val skipIntent = Intent(context, AlertActionReceiver::class.java).apply {
            action = AlertActionReceiver.ACTION_SKIP_HBA1C_QUARTER
        }
        val skipPendingIntent = PendingIntent.getBroadcast(
            context,
            NOTIFICATION_ID_HBA1C_REMINDER,
            skipIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (!isRepeat) {
            if (isRu) "🩺 Квартальный рубеж: контроль HbA1c" else "🩺 Quarterly Milestone: HbA1c Checkup"
        } else {
            if (isRu) "🩺 Повторное напоминание: контроль HbA1c" else "🩺 Reminder: HbA1c Checkup"
        }

        val shortText = if (gmi != null) {
            if (isRu) "Прошло $elapsedDays дн. Сенсорный GMI: ${String.format(Locale.US, "%.1f%%", gmi)}"
            else "$elapsedDays days passed. Sensor GMI: ${String.format(Locale.US, "%.1f%%", gmi)}"
        } else {
            if (isRu) "Прошло $elapsedDays дн. Рекомендуется сдать кровь на HbA1c"
            else "$elapsedDays days passed. HbA1c blood test recommended"
        }

        val bigText = buildString {
            if (isRu) {
                append("Прошло $elapsedDays дней с момента предыдущего анализа (или начала мониторинга).\n\n")
                if (gmi != null && meanMmol != null) {
                    append("📊 Сенсорный GMI за 90 дней: ${String.format(Locale.US, "%.1f%%", gmi)} (ср. ${String.format(Locale.US, "%.1f", meanMmol)} ммоль/л).\n\n")
                }
                append("Лабораторный анализ крови остаётся золотым стандартом для оценки гликирования и верификации сенсора.\n")
                append("Если вы сдавали анализ — внесите результат в Журнал. Если сейчас сдавать не планируете — нажмите «Пропустить».")
            } else {
                append("$elapsedDays days have passed since your last lab test (or start of monitoring).\n\n")
                if (gmi != null && meanMmol != null) {
                    append("📊 90-day Sensor GMI: ${String.format(Locale.US, "%.1f%%", gmi)} (avg ${String.format(Locale.US, "%.1f", meanMmol)} mmol/L).\n\n")
                }
                append("Lab blood test remains the gold standard for clinical glycemic assessment.\n")
                append("Tap to record your results or tap 'Skip' to postpone for 90 days.")
            }
        }

        val openActionTitle = if (isRu) "Журнал HbA1c" else "Open Journal"
        val skipActionTitle = if (isRu) "Пропустить" else "Skip"

        val builder = NotificationCompat.Builder(context, CHANNEL_HBA1C_REMINDER)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setColor(Color.parseColor("#EF4444"))
            .setSubText(if (isRu) "Контроль HbA1c" else "HbA1c Milestone")
            .setContentTitle(title)
            .setContentText(shortText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setContentIntent(contentPendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .addAction(0, openActionTitle, contentPendingIntent)
            .addAction(0, skipActionTitle, skipPendingIntent)

        nm.notify(NOTIFICATION_ID_HBA1C_REMINDER, builder.build())
    }

    fun cancelHba1cReminderNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(NOTIFICATION_ID_HBA1C_REMINDER)
    }

    fun showYearEndDigestNotification(
        context: Context,
        year: Int,
        tirPercent: Double,
        meanMmol: Double,
        gmi: Double,
        isRu: Boolean
    ) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        initChannels(context)

        val appIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_GOTO_YEAR_END, true)
            putExtra(EXTRA_YEAR, year)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_YEAR_END_DIGEST,
            appIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (isRu) "🎄 Итоги $year года с TIRUp!" else "🎄 Your $year Year with TIRUp!"
        val shortText = if (isRu) {
            "TIR за год: ${String.format(Locale.US, "%.1f%%", tirPercent)} • Ср. сахар: ${String.format(Locale.US, "%.1f", meanMmol)} ммоль/л"
        } else {
            "Yearly TIR: ${String.format(Locale.US, "%.1f%%", tirPercent)} • Avg: ${String.format(Locale.US, "%.1f", meanMmol)} mmol/L"
        }

        val bigText = buildString {
            if (isRu) {
                append("Поздравляем с наступающим Новым годом!\n\n")
                append("🎯 Время в целевом диапазоне (TIR): ${String.format(Locale.US, "%.1f%%", tirPercent)}\n")
                append("🩸 Средний сахар: ${String.format(Locale.US, "%.1f", meanMmol)} ммоль/л (GMI: ${String.format(Locale.US, "%.1f%%", gmi)})\n\n")
                append("Нажмите, чтобы открыть подробный годовой отчёт, лучшие месяцы и скачать праздничную открытку!")
            } else {
                append("Happy New Year from TIRUp!\n\n")
                append("🎯 Time in Range (TIR): ${String.format(Locale.US, "%.1f%%", tirPercent)}\n")
                append("🩸 Average Glucose: ${String.format(Locale.US, "%.1f", meanMmol)} mmol/L (GMI: ${String.format(Locale.US, "%.1f%%", gmi)})\n\n")
                append("Tap to view full annual report, best streaks and export holiday summary!")
            }
        }

        val actionTitle = if (isRu) "Открыть итоги года" else "Open Year Report"

        val builder = NotificationCompat.Builder(context, CHANNEL_YEAR_END_DIGEST)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setColor(Color.parseColor("#10B981"))
            .setSubText(if (isRu) "Итоги года" else "Year-End Digest")
            .setContentTitle(title)
            .setContentText(shortText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setContentIntent(contentPendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .addAction(0, actionTitle, contentPendingIntent)

        nm.notify(NOTIFICATION_ID_YEAR_END_DIGEST, builder.build())
    }

    fun cancelYearEndDigestNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(NOTIFICATION_ID_YEAR_END_DIGEST)
    }

    /**
     * Dismisses the screaming critical alarm immediately (stops siren, vibration, torch, cancels notification).
     * If [fromUser] is true, records user reaction for adaptive snooze.
     */
    /**
     * Dismisses the screaming critical alarm immediately (stops siren, vibration, torch, cancels notification).
     * If [fromUser] is true, records user reaction for adaptive snooze.
     */
    fun resolveScopeMask(tier: AlertTier, notificationId: Int, title: String): Int {
        if (notificationId == NOTIFICATION_ID_LOW_BATTERY) return AlarmSyncScope.LOW_BATTERY
        return when (tier) {
            AlertTier.SIGNAL_LOSS -> AlarmSyncScope.SIGNAL_LOSS
            AlertTier.PREDICTIVE -> AlarmSyncScope.PREDICTIVE
            AlertTier.RAPID_CHANGE -> AlarmSyncScope.RAPID_CHANGE
            AlertTier.CRITICAL, AlertTier.MAIN -> {
                val isLow = title.contains("гипо", true) ||
                    title.contains("низк", true) ||
                    title.contains("low", true) ||
                    title.contains("hypo", true)
                if (isLow) AlarmSyncScope.HYPO else AlarmSyncScope.HYPER
            }
        }
    }

    @Synchronized
    fun dismissCriticalAlarm(context: Context, fromUser: Boolean) {
        val wasActive = isCriticalAlarmActive || _activeAlertBanner.value != null || MedicalSoundPlayer.isPlaying.value
        val wasCritHypo = isCriticalHypoAlarmActive.get()
        val prevScope = activeAlertScopeMask.get().takeIf { it != 0 } ?: AlarmSyncScope.ALL
        if (!isCriticalAlarmActive && !fromUser) return
        Log.i(TAG, "dismissCriticalAlarm fromUser=$fromUser wasActive=$wasActive")

        cancelEmergencySmsTimer(context)
        isCriticalAlarmActive = false
        isCriticalHypoAlarmActive.set(false)
        _criticalAlarmActiveFlow.value = false
        activeAlertScopeMask.set(0)
        MedicalSoundPlayer.stopAll()

        try {
            flashJob?.cancel()
            flashJob = null
            turnOffFlashlight(context)
        } catch (_: Exception) {}

        try {
            val vibrator = getVibrator(context)
            vibrator?.cancel()
        } catch (_: Exception) {}

        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(NOTIFICATION_ID_CRITICAL)
        } catch (_: Exception) {}

        try {
            if (rescueWakeLock?.isHeld == true) {
                try { rescueWakeLock?.release() } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        rescueWakeLock = null

        if (fromUser) {
            val now = System.currentTimeMillis()
            userAcknowledgedHypoTimestamp.set(now)
            userAcknowledgedHyperTimestamp.set(now)
            _activeAlertBanner.value = null
            if (wasActive) {
                AlarmSyncManager.onLocalAlarmDismissed(
                    context = context,
                    scopeMask = prevScope,
                    snoozeMinutes = 0,
                    isCriticalHypo = wasCritHypo
                )
            }
        } else {
            AlarmSyncManager.stopActiveAlarmListeners()
        }
    }

    /**
     * Universal alarm acknowledgment & snooze entry point for all tiers (local or remote synced).
     * Silences sound, vibration, flashlight, clears notifications & active banner, applies category snooze,
     * and propagates to Master/Followers over BLE, Wi-Fi LAN UDP, and Nightscout when triggered locally.
     */
    @Synchronized
    fun acknowledgeAndSnoozeAlert(
        context: Context,
        scopeMask: Int = AlarmSyncScope.ALL,
        snoozeMinutes: Int = 0,
        fromUser: Boolean = true,
        fromRemote: Boolean = false
    ) {
        val effectiveMask = if (scopeMask == 0) AlarmSyncScope.ALL else scopeMask
        val wasCritHypo = isCriticalHypoAlarmActive.get()
        val affectsHypo = (effectiveMask and AlarmSyncScope.HYPO) != 0
        val affectsCriticalTier = (effectiveMask and (AlarmSyncScope.HYPO or AlarmSyncScope.HYPER)) != 0
        Log.i(TAG, "acknowledgeAndSnoozeAlert scope=$effectiveMask snoozeMin=$snoozeMinutes fromUser=$fromUser fromRemote=$fromRemote")

        if (affectsHypo) {
            cancelEmergencySmsTimer(context)
            isCriticalHypoAlarmActive.set(false)
        }
        if (affectsCriticalTier) {
            isCriticalAlarmActive = false
            _criticalAlarmActiveFlow.value = false
        }
        val remainingMask = activeAlertScopeMask.get() and effectiveMask.inv()
        activeAlertScopeMask.set(remainingMask)
        if (affectsCriticalTier || !isCriticalAlarmActive) {
            MedicalSoundPlayer.stopAll()
        }

        try {
            flashJob?.cancel()
            flashJob = null
            turnOffFlashlight(context)
        } catch (_: Exception) {}

        try {
            val vibrator = getVibrator(context)
            vibrator?.cancel()
        } catch (_: Exception) {}

        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if ((effectiveMask and (AlarmSyncScope.HYPO or AlarmSyncScope.HYPER)) != 0) {
                nm?.cancel(NOTIFICATION_ID_CRITICAL)
                nm?.cancel(NOTIFICATION_ID_MAIN)
            }
            if ((effectiveMask and AlarmSyncScope.PREDICTIVE) != 0) {
                nm?.cancel(NOTIFICATION_ID_PREDICTIVE)
            }
            if ((effectiveMask and AlarmSyncScope.RAPID_CHANGE) != 0) {
                nm?.cancel(NOTIFICATION_ID_RAPID_CHANGE)
            }
            if ((effectiveMask and AlarmSyncScope.SIGNAL_LOSS) != 0) {
                nm?.cancel(NOTIFICATION_ID_SIGNAL_LOSS)
            }
            if ((effectiveMask and AlarmSyncScope.LOW_BATTERY) != 0) {
                nm?.cancel(NOTIFICATION_ID_LOW_BATTERY)
            }
        } catch (_: Exception) {}

        try {
            if (rescueWakeLock?.isHeld == true) {
                try { rescueWakeLock?.release() } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        rescueWakeLock = null

        val now = System.currentTimeMillis()
        val explicitDurationMs = if (snoozeMinutes > 0) snoozeMinutes * 60_000L else 0L

        if ((effectiveMask and AlarmSyncScope.HYPO) != 0) {
            userAcknowledgedHypoTimestamp.set(now)
            lastHypoAlertTimestamp.set(now)
            if (explicitDurationMs > 0L) snoozedHypoUntilMs.set(now + explicitDurationMs)
        }
        if ((effectiveMask and AlarmSyncScope.HYPER) != 0) {
            userAcknowledgedHyperTimestamp.set(now)
            lastHyperAlertTimestamp.set(now)
            if (explicitDurationMs > 0L) snoozedHyperUntilMs.set(now + explicitDurationMs)
        }
        if ((effectiveMask and AlarmSyncScope.PREDICTIVE) != 0) {
            lastPredictiveAlertTimestamp.set(now)
            if (explicitDurationMs > 0L) snoozedPredictiveUntilMs.set(now + explicitDurationMs)
        }
        if ((effectiveMask and AlarmSyncScope.RAPID_CHANGE) != 0) {
            lastRapidChangeAlertTimestamp.set(now)
            if (explicitDurationMs > 0L) snoozedRapidChangeUntilMs.set(now + explicitDurationMs)
        }
        if ((effectiveMask and AlarmSyncScope.SIGNAL_LOSS) != 0) {
            lastSignalLossAlertTimestamp.set(now)
            if (explicitDurationMs > 0L) snoozedSignalLossUntilMs.set(now + explicitDurationMs)
        }
        if ((effectiveMask and AlarmSyncScope.LOW_BATTERY) != 0) {
            snoozedLowBatteryUntilMs.set(now + maxOf(explicitDurationMs, 30 * 60_000L))
        }

        _activeAlertBanner.value = null

        if (fromUser && !fromRemote) {
            AlarmSyncManager.onLocalAlarmDismissed(
                context = context,
                scopeMask = effectiveMask,
                snoozeMinutes = snoozeMinutes,
                isCriticalHypo = wasCritHypo
            )
        } else if (!isCriticalAlarmActive) {
            AlarmSyncManager.stopActiveAlarmListeners()
        }
    }

    /**
     * Applies an authenticated remote ACK received from Master or another Follower,
     * honoring the optional Master Critical Hypo clinical safety guardrail.
     * Returns true if applied, false if ignored or blocked by Master safety protection.
     */
    fun applyRemoteAlarmAck(
        context: Context,
        packet: AlarmAckPacket,
        transport: AlarmSyncTransport
    ): Boolean {
        val app = context.applicationContext as? com.tirup.app.TirupApplication
        val settings = try {
            kotlinx.coroutines.runBlocking {
                app?.settingsRepository?.getSettings()?.firstOrNull()
            }
        } catch (_: Exception) {
            null
        } ?: return false

        val alerts = settings.alertSettings
        if (!alerts.isAlarmSyncEnabled) return false

        val ble = settings.bleBridgeSettings
        val isDeviceMaster = ble.role == com.tirup.app.domain.model.BleBridgeRole.BROADCASTER ||
            (ble.role != com.tirup.app.domain.model.BleBridgeRole.OBSERVER && !alerts.isCaregiverRole)

        val affectsHypo = (packet.scopeMask and AlarmSyncScope.HYPO) != 0
        if (affectsHypo && AlarmSyncProtocol.shouldProtectMasterCriticalHypo(
                isDeviceMaster = isDeviceMaster,
                isLocalCriticalHypoActive = isCriticalHypoAlarmActive.get(),
                allowRemoteCriticalHypoDismissal = alerts.allowRemoteCriticalHypoDismissal
            )
        ) {
            Log.w(
                TAG,
                "Blocked remote critical hypo dismissal on Master via $transport (safety protection enabled; patient must confirm locally)"
            )
            return false
        }

        acknowledgeAndSnoozeAlert(
            context = context,
            scopeMask = packet.scopeMask,
            snoozeMinutes = packet.snoozeMinutes,
            fromUser = true,
            fromRemote = true
        )
        return true
    }

    /**
     * Instantly silences audio and flashlight on hardware button press.
     * IMPORTANT: Does NOT cancel the emergency SMS timer! If the user is unconscious
     * and reflexively pressed a button, the SMS countdown must continue to alert
     * the trusted contact. Only dismissCriticalAlarm(fromUser=true) cancels SMS.
     */
    fun silenceCurrentSoundOnly() {
        Log.i(TAG, "silenceCurrentSoundOnly (audio only, SMS timer preserved)")
        MedicalSoundPlayer.stopAll()
        try {
            flashJob?.cancel()
            flashJob = null
        } catch (_: Exception) {}
    }

    /**
     * Cancels any pending emergency SMS countdown when the user acknowledges or silences an alarm.
     */
    fun cancelEmergencySmsTimer(context: Context? = null) {
        val ctx = context?.applicationContext ?: appContext
        if (ctx != null) {
            val intent = Intent(ctx, AlertActionReceiver::class.java).apply {
                action = AlertActionReceiver.ACTION_TRIGGER_EMERGENCY_SMS
            }
            val pendingIntent = PendingIntent.getBroadcast(
                ctx,
                AlertActionReceiver.REQUEST_CODE_EMERGENCY_SMS,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pendingIntent != null) {
                val alarmManager = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                alarmManager?.cancel(pendingIntent)
                pendingIntent.cancel()
                Log.i(TAG, "Emergency SMS AlarmManager timer cancelled")
            }
        }
        if (emergencySmsJob != null) {
            Log.i(TAG, "Canceling emergency SMS coroutine countdown")
            emergencySmsJob?.cancel()
            emergencySmsJob = null
        }
    }

    /**
     * Schedules an emergency SMS to trusted contact if the critical hypo alarm remains unacknowledged for the set delay.
     * Uses AlarmManager.setExactAndAllowWhileIdle for survivability across Doze and process kills.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun scheduleEmergencySmsIfEnabled(
        context: Context,
        glucoseValue: Double,
        trendArrow: String,
        alerts: AlertSettings,
        patientProfile: PatientProfile,
        isRu: Boolean,
        unit: GlucoseUnit
    ) {
        if (!alerts.isEmergencySmsEnabled || (alerts.emergencyContactPhone.isBlank() && alerts.secondaryEmergencyContactPhone.isBlank())) {
            return
        }

        val appContext = context.applicationContext
        this.appContext = appContext

        val delayMinutes = alerts.emergencySmsDelayMinutes.coerceAtLeast(1)
        val delayMillis = delayMinutes * 60_000L
        val contactPhones = listOf(alerts.emergencyContactPhone, alerts.secondaryEmergencyContactPhone).filter { it.isNotBlank() }.joinToString()
        Log.i(TAG, "Starting Emergency SMS countdown: $delayMinutes min until alert is sent to $contactPhones")

        val intent = Intent(appContext, AlertActionReceiver::class.java).apply {
            action = AlertActionReceiver.ACTION_TRIGGER_EMERGENCY_SMS
            putExtra(AlertActionReceiver.EXTRA_SCHEDULED_GLUCOSE, glucoseValue)
            putExtra(AlertActionReceiver.EXTRA_SCHEDULED_TREND, trendArrow)
            putExtra(AlertActionReceiver.EXTRA_DELAY_MINUTES, delayMinutes)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            appContext,
            AlertActionReceiver.REQUEST_CODE_EMERGENCY_SMS,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val triggerAt = System.currentTimeMillis() + delayMillis

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager?.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            } else {
                alarmManager?.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            }
            Log.i(TAG, "Scheduled exact emergency SMS alarm for +$delayMinutes min via AlarmManager")
        } catch (e: Exception) {
            Log.w(TAG, "Could not set exact alarm, falling back to set(): ${e.message}")
            try {
                alarmManager?.set(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            } catch (e2: Exception) {
                Log.e(TAG, "Failed scheduling emergency SMS alarm: ${e2.message}")
            }
        }
    }

    /**
     * Checks if user is currently interacting with the phone (screen ON and device UNLOCKED).
     */
    fun isPhoneInActiveUse(context: Context): Boolean {
        return try {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val isScreenOn = pm?.isInteractive == true
            val isUnlocked = km?.isDeviceLocked == false
            isScreenOn && isUnlocked
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Test trigger directly from SettingsScreen buttons.
     */
    fun sendTestAlert(
        context: Context,
        tier: AlertTier,
        isRu: Boolean,
        volumePercent: Int = 80,
        primaryPhone: String = "",
        primaryName: String = ""
    ) {
        initChannels(context)

        val channelId = when (tier) {
            AlertTier.PREDICTIVE -> CHANNEL_PREDICTIVE
            AlertTier.MAIN -> CHANNEL_MAIN
            AlertTier.CRITICAL -> CHANNEL_CRITICAL
            AlertTier.SIGNAL_LOSS -> CHANNEL_SIGNAL_LOSS
            AlertTier.RAPID_CHANGE -> CHANNEL_RAPID_CHANGE
        }
        val notificationId = when (tier) {
            AlertTier.PREDICTIVE -> NOTIFICATION_ID_PREDICTIVE
            AlertTier.MAIN -> NOTIFICATION_ID_MAIN
            AlertTier.CRITICAL -> NOTIFICATION_ID_CRITICAL
            AlertTier.SIGNAL_LOSS -> NOTIFICATION_ID_SIGNAL_LOSS
            AlertTier.RAPID_CHANGE -> NOTIFICATION_ID_RAPID_CHANGE
        }

        val title = when (tier) {
            AlertTier.PREDICTIVE -> if (isRu) "🔔 Тест: Предиктивная тревога" else "🔔 Test: Predictive Alert"
            AlertTier.MAIN -> if (isRu) "⚠️ Тест: Основная тревога (Низкий)" else "⚠️ Test: Main Alert (Low)"
            AlertTier.CRITICAL -> if (isRu) "🚨 Тест: Критическая сирена" else "🚨 Test: Critical Alarm"
            AlertTier.SIGNAL_LOSS -> if (isRu) "📡 Тест: Потеря сигнала" else "📡 Test: Signal Loss"
            AlertTier.RAPID_CHANGE -> if (isRu) "⚡ Тест: Скоростная тревога" else "⚡ Test: Rapid Change Alert"
        }
        val text = when (tier) {
            AlertTier.PREDICTIVE -> if (isRu) "Мягкий сигнал прогноза падения/роста." else "Soft warning before crossing range."
            AlertTier.MAIN -> if (isRu) "Сигнал при подтверждённом выходе за границы диапазона." else "Alert tone on confirmed out-of-range."
            AlertTier.CRITICAL -> if (isRu) "Экстренная сирена. Нажмите «ОК» в уведомлении для отключения звука." else "Emergency siren. Tap 'Dismiss' to silence."
            AlertTier.SIGNAL_LOSS -> if (isRu) "Сигнал при отсутствии данных более 20 минут." else "Alert tone on missing data for >20 minutes."
            AlertTier.RAPID_CHANGE -> if (isRu) "Сигнал при резком падении или быстром росте сахара." else "Alert tone on rapid fall or rise."
        }

        sendNotification(
            context = context,
            channelId = channelId,
            notificationId = notificationId,
            title = title,
            text = text,
            tier = tier,
            vibrate = true,
            flash = tier == AlertTier.CRITICAL,
            volumePercent = volumePercent,
            glucoseDisplay = "2.8",
            trendArrow = "⇊",
            primaryContactPhone = primaryPhone,
            primaryContactName = primaryName
        )
    }

    /**
     * Launches the full-screen Patient Rescue screen directly (used in System Testing with 5s delay).
     */
    fun launchPatientRescueScreen(
        context: Context,
        glucoseDisplay: String = "2.8",
        trendArrow: String = "⇊",
        isTest: Boolean = true,
        primaryPhone: String = "",
        primaryName: String = ""
    ) {
        val appContext = context.applicationContext
        isCriticalAlarmActive = true

        // 1. Force screen on via WakeLock with ACQUIRE_CAUSES_WAKEUP
        try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            if (rescueWakeLock?.isHeld == true) {
                try { rescueWakeLock?.release() } catch (_: Exception) {}
            }
            @Suppress("DEPRECATION")
            rescueWakeLock = pm?.newWakeLock(
                android.os.PowerManager.PARTIAL_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "TIRUp:PatientRescueWakeLock"
            )?.apply {
                setReferenceCounted(false)
                acquire(55_000L) // 55s max hold (covers 50s Super-Hypo siren)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire rescueWakeLock: ${e.message}")
        }

        val title = if (isTest) "🚨 ТЕСТ: Экран спасения" else "🚨 ЭКСТРЕМАЛЬНО НИЗКИЙ САХАР!"
        val text = "Сахар: $glucoseDisplay ($trendArrow). Срочно примите быстрые углеводы!"

        sendNotification(
            context = appContext,
            channelId = CHANNEL_CRITICAL,
            notificationId = NOTIFICATION_ID_CRITICAL,
            title = title,
            text = text,
            tier = AlertTier.CRITICAL,
            vibrate = true,
            flash = true,
            volumePercent = 100,
            glucoseDisplay = glucoseDisplay,
            trendArrow = trendArrow,
            primaryContactPhone = primaryPhone,
            primaryContactName = primaryName,
            criticalToneType = MedicalSoundPlayer.CriticalToneType.EXTRA_HYPO
        )
    }

    /**
     * Posts a notification to the Android shade when a significant clinical pattern is discovered.
     * Guaranteed rate-limited to at most 1 notification per day per pattern ID.
     */
    fun notifyPatternIfNew(context: Context, pattern: DetectedPattern, isRu: Boolean) {
        if (pattern.severity != PatternSeverity.ALERT && pattern.severity != PatternSeverity.WARNING) return

        val prefs = context.getSharedPreferences("tirup_patterns_notif", Context.MODE_PRIVATE)
        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val key = "last_notif_${pattern.id}"
        val lastDate = prefs.getString(key, null)
        if (lastDate == todayStr) {
            return // Already notified today
        }

        prefs.edit().putString(key, todayStr).apply()

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_PATTERNS,
                "Клинические паттерны",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Уведомления об обнаруженных трендах и скрытых закономерностях гликемии"
            }
            nm.createNotificationChannel(channel)
        }

        val appIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_GOTO_FOCUS, true)
        }
        val notifId = 5000 + kotlin.math.abs(pattern.id.hashCode() % 100)
        val pendingIntent = PendingIntent.getActivity(
            context,
            pattern.id.hashCode(),
            appIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (isRu) "🔍 Паттерн: ${pattern.titleRu}" else "🔍 Pattern: ${pattern.titleEn}"
        val text = if (isRu) pattern.descriptionRu else pattern.descriptionEn
        val titleSpanned = HtmlCompat.fromHtml("<font color='#38BDF8'><b>$title</b></font>", HtmlCompat.FROM_HTML_MODE_LEGACY)

        val dismissIntent = Intent(context, AlertActionReceiver::class.java).apply {
            action = AlertActionReceiver.ACTION_DISMISS_CRITICAL
            putExtra("notification_id", notifId)
        }
        val dismissPendingIntent = PendingIntent.getBroadcast(
            context,
            pattern.id.hashCode() + 2000,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val patternColor = Color.parseColor("#38BDF8")
        val notification = NotificationCompat.Builder(context, CHANNEL_PATTERNS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setColor(patternColor)
            .setContentTitle(titleSpanned)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .addAction(0, if (isRu) "ОК" else "OK", dismissPendingIntent)
            .build()

        nm.notify(5000 + kotlin.math.abs(pattern.id.hashCode() % 100), notification)
    }

    /**
     * Inspects daily readings against daily TIR/TING target and triggers a motivational "Last Chance" alert
     * when the error margin before failing the daily target drops below the critical threshold (e.g. <= 60 min).
     * Rate-limited to strictly at most once per calendar day in the evening (after 16:00).
     */
    fun checkLastChanceAlert(
        context: Context,
        todayReadings: List<GlucoseReading>,
        latestReading: GlucoseReading,
        settings: UserSettings
    ) {
        val alerts = settings.alertSettings
        val now = System.currentTimeMillis()
        if (!alerts.isAlertsMasterEnabled || !alerts.isLastChanceAlertEnabled || now < alerts.alertsMuteUntilTimestamp) return

        val calendar = Calendar.getInstance()
        val currentHour = calendar.get(Calendar.HOUR_OF_DAY)
        // Only evaluate in late afternoon / evening (16:00 to 23:59)
        if (currentHour < 16) return

        val prefs = context.getSharedPreferences("tirup_compensator_alerts", Context.MODE_PRIVATE)
        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(calendar.time)
        val lastSentDate = prefs.getString("last_chance_date", null)
        if (lastSentDate == todayStr) {
            return // Already alerted today
        }

        val targetPercent = if (settings.targetMode == TargetMode.TIR) {
            settings.targetRanges.tirGoalPercent.toDouble()
        } else {
            settings.targetRanges.tingGoalPercent.toDouble()
        }

        val compensator = TargetCompensatorCalculator.calculateDailyCompensator(
            targetMode = settings.targetMode,
            targetPercent = targetPercent,
            latestReading = latestReading,
            recentReadings = todayReadings,
            targetRanges = settings.targetRanges,
            language = settings.language
        )

        // If currently in range, no need to alert
        if (compensator.isCurrentlyInRange) return

        // If target already achieved, no need to alert
        if (compensator.neededMinutesToday <= 0) return

        // If already mathematically impossible (unrealistic), it's too late for a "last chance"
        if (compensator.neededMinutesToday > compensator.remainingMinutesToday) return

        // Calculate slack: remaining minutes of allowed error
        val slackMinutes = compensator.remainingMinutesToday - compensator.neededMinutesToday
        val bufferThreshold = alerts.lastChanceBufferMinutes.coerceAtLeast(15)

        if (slackMinutes <= bufferThreshold) {
            // Record as sent today to prevent spam
            prefs.edit().putString("last_chance_date", todayStr).apply()

            val isRu = settings.language.equals("RU", ignoreCase = true)
            val remainStr = TargetCompensatorCalculator.formatHoursMins(compensator.remainingMinutesToday, isRu)
            val needStr = TargetCompensatorCalculator.formatHoursMins(compensator.neededMinutesToday, isRu)
            val slackStr = TargetCompensatorCalculator.formatHoursMins(slackMinutes, isRu)
            val targetName = settings.targetMode.name
            val targetGoalInt = targetPercent.toInt()

            val title = if (isRu) {
                "⏳ Последний шанс спасти цель $targetName (≥$targetGoalInt%)!"
            } else {
                "⏳ Last Chance to reach daily $targetName (≥$targetGoalInt%)!"
            }

            val isMmol = settings.unit == com.tirup.app.domain.model.GlucoseUnit.MMOL_L
            val glucoseStr = if (isMmol) {
                String.format(Locale.US, "%.1f ммоль/л", latestReading.valueMmol)
            } else {
                "${(latestReading.valueMmol * 18.0182).roundToInt()} mg/dL"
            }

            val text = if (isRu) {
                "Сахар $glucoseStr вне нормы. До полуночи $remainStr, из них $needStr нужно провести в диапазоне. Запас времени — всего $slackStr! Примите меры для возврата в целевой диапазон."
            } else {
                "Glucose $glucoseStr is out of range. $remainStr left today, $needStr must be in range. Remaining time buffer is only $slackStr! Take steps to return to target range."
            }

            sendNotification(
                context = context,
                channelId = CHANNEL_COMPENSATOR,
                notificationId = NOTIFICATION_ID_LAST_CHANCE,
                title = title,
                text = text,
                tier = AlertTier.MAIN,
                vibrate = true,
                flash = false
            )
        }
    }

    /**
     * Checks device battery level and fires alert on critical thresholds (<15%, <10%, <5%).
     * Uses hysteresis (fires once per threshold downwards; resets when plugged in or recharged >20%).
     */
    fun checkDeviceBattery(context: Context, settings: UserSettings) {
        val alerts = settings.alertSettings
        if (!alerts.isLowBatteryAlertEnabled) return

        val now = System.currentTimeMillis()
        if (alerts.alertsMuteUntilTimestamp > now || now < snoozedLowBatteryUntilMs.get()) return

        try {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val batteryStatus = context.registerReceiver(null, filter) ?: return
            val level = batteryStatus.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = batteryStatus.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val status = batteryStatus.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL

            if (level < 0 || scale <= 0) return
            val batteryPct = (level * 100 / scale.toFloat()).roundToInt()

            // If phone is connected to charger or battery increased above 20%, reset hysteresis
            if (isCharging || batteryPct > 20) {
                lastBatteryAlertThreshold.set(100)
                return
            }

            val targetThreshold = when {
                batteryPct <= 5 -> 5
                batteryPct <= 10 -> 10
                batteryPct <= 15 -> 15
                else -> 100
            }

            if (targetThreshold < lastBatteryAlertThreshold.get()) {
                lastBatteryAlertThreshold.set(targetThreshold)

                val isRu = settings.language.equals("RU", ignoreCase = true)
                val tier = when (targetThreshold) {
                    5 -> AlertTier.CRITICAL
                    10 -> AlertTier.MAIN
                    else -> AlertTier.PREDICTIVE
                }

                val titleRu = when (targetThreshold) {
                    5 -> "🔋 Критический разряд: $batteryPct%"
                    10 -> "🔋 Сильный разряд батареи: $batteryPct%"
                    else -> "🔋 Низкий заряд батареи: $batteryPct%"
                }
                val titleEn = when (targetThreshold) {
                    5 -> "🔋 Critical battery: $batteryPct%"
                    10 -> "🔋 Very low battery: $batteryPct%"
                    else -> "🔋 Low battery: $batteryPct%"
                }

                val bodyRu = "Осталось $batteryPct%. Подключите зарядное устройство, чтобы не прерывать мониторинг глюкозы."
                val bodyEn = "Only $batteryPct% remaining. Connect charger to keep glucose monitoring active."

                val title = if (isRu) titleRu else titleEn
                val body = if (isRu) bodyRu else bodyEn

                val channelId = if (targetThreshold <= 5) CHANNEL_CRITICAL else CHANNEL_MAIN
                val volume = getEffectiveAlertVolume(settings)
                val vibrate = when (tier) {
                    AlertTier.CRITICAL -> alerts.isCriticalVibrate
                    AlertTier.MAIN -> alerts.isMainVibrate
                    else -> alerts.isPredictiveVibrate
                }
                val flash = when (tier) {
                    AlertTier.CRITICAL -> alerts.isCriticalFlash
                    AlertTier.MAIN -> alerts.isMainFlash
                    else -> alerts.isPredictiveFlash
                }

                sendNotification(
                    context = context,
                    channelId = channelId,
                    notificationId = NOTIFICATION_ID_LOW_BATTERY,
                    title = title,
                    text = body,
                    tier = tier,
                    vibrate = vibrate,
                    flash = flash,
                    volumePercent = volume,
                    titleEn = titleEn,
                    textEn = bodyEn,
                    isRu = isRu
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking device battery: ${e.message}", e)
        }
    }

    /**
     * Inspects recent readings against settings and triggers the appropriate alert tier.
     * Uses Smart Adaptive Snooze for Hypo and Hyper, and Exponential Backoff for Signal Loss.
     */
    /**
     * Inspects recent readings against settings and triggers the appropriate alert tier.
     * Uses Smart Adaptive Snooze for Hypo and Hyper, and Exponential Backoff for Signal Loss.
     */
    @Synchronized
    fun checkAndAlert(
        context: Context,
        recentReadings: List<GlucoseReading>,
        settings: UserSettings
    ) {
        if (recentReadings.isEmpty()) return

        // Check device battery level for low battery warning (<15%, <10%, <5%)
        checkDeviceBattery(context, settings)

        val alerts = settings.alertSettings
        val now = System.currentTimeMillis()
        val isHypoProtectionActive = alerts.isCriticalEnabled &&
                (!alerts.isCriticalHypoPermanentDisabled && now >= alerts.criticalHypoPauseUntilTimestamp)

        val isMasterActive = alerts.isAlertsMasterEnabled && now >= alerts.alertsMuteUntilTimestamp
        // If master is disabled (or on pause) and hypo protection is also inactive/paused, return early
        if (!isMasterActive && !isHypoProtectionActive) return

        initChannels(context)

        val targetRanges = settings.targetRanges
        val sorted = recentReadings.sortedBy { it.timestamp }
        val latest = sorted.last()
        val isRu = settings.language.equals("RU", ignoreCase = true)

        // Safety Guard (Issue #1): Auto-dismiss locally if phone is actively used ONLY if NOT in severe hypo.
        // Do NOT broadcast remote ACK to caregivers (fromUser = false) since user did not explicitly acknowledge.
        if (isCriticalAlarmActive && isPhoneInActiveUse(context) && latest.valueMmol >= alerts.criticalLowThresholdMmol) {
            dismissCriticalAlarm(context, fromUser = false)
        }

        val tirLow = targetRanges.tirLowMmol
        val tirHigh = if (settings.targetMode.name == "TING") targetRanges.tingHighMmol else targetRanges.tirHighMmol

        // ----------------------------------------------------
        // TIER 3: CRITICAL HYPO (Highest priority - evaluates BEFORE signal loss)
        // ----------------------------------------------------
        if (evaluateCriticalHypo(context, latest, sorted, alerts, settings, isHypoProtectionActive, tirLow, now, isRu)) {
            return
        }

        // ----------------------------------------------------
        // TIER 4: SIGNAL LOSS CHECK (Day / Night Schedule)
        // ----------------------------------------------------
        val isSignalLost = checkSignalLoss(context, latest.timestamp, alerts, settings)
        if (isSignalLost) {
            return
        }

        // Auto-dismiss stale out-of-range & predictive notifications when back in normal range
        val isInNormalRange = latest.valueMmol in tirLow..tirHigh
        if (isInNormalRange) {
            cancelEmergencySmsTimer(context)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(NOTIFICATION_ID_MAIN)
            nm?.cancel(NOTIFICATION_ID_PREDICTIVE)
            nm?.cancel(NOTIFICATION_ID_RAPID_CHANGE)
            _activeAlertBanner.value = null
        }

        // Auto-dismiss predictive notification if older than 30 minutes
        val lastPredictive = lastPredictiveAlertTimestamp.get()
        if (lastPredictive > 0L && (now - lastPredictive) > 30 * 60000L) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(NOTIFICATION_ID_PREDICTIVE)
            if (_activeAlertBanner.value?.tier == AlertTier.PREDICTIVE) {
                _activeAlertBanner.value = null
            }
        }

        // If master alerts switch is disabled or currently on pause, skip remaining tiers
        if (!isMasterActive) return

        // ----------------------------------------------------
        // TIER 3: CRITICAL HYPER
        // ----------------------------------------------------
        if (evaluateCriticalHyper(context, latest, sorted, alerts, settings, tirHigh, now, isRu)) {
            return
        }

        val effectiveVolume = getEffectiveAlertVolume(settings)

        // ----------------------------------------------------
        // SPEED ALERTS: RAPID CHANGE (FALLING / RISING FAST)
        // ----------------------------------------------------
        if (evaluateRapidChangeAlert(context, latest, sorted, alerts, settings, now, isRu, effectiveVolume)) {
            return
        }

        // ----------------------------------------------------
        // TIER 2: MAIN (CONFIRMED OUT OF RANGE)
        // ----------------------------------------------------
        if (evaluateMainAlert(context, latest, sorted, alerts, settings, targetRanges, now, isRu, effectiveVolume)) {
            return
        }

        // ----------------------------------------------------
        // TIER 1: PREDICTIVE (15-MIN FORECAST)
        // ----------------------------------------------------
        evaluatePredictiveAlert(context, latest, sorted, alerts, settings, targetRanges, now, isRu, effectiveVolume)
    }

    private fun evaluateCriticalHypo(
        context: Context,
        latest: GlucoseReading,
        sorted: List<GlucoseReading>,
        alerts: AlertSettings,
        settings: UserSettings,
        isHypoProtectionActive: Boolean,
        tirLow: Double,
        now: Long,
        isRu: Boolean
    ): Boolean {
        if (!isHypoProtectionActive) return false

        val isExtremeLow = latest.valueMmol < alerts.criticalLowThresholdMmol
        val isProlongedLow = checkProlongedOutOfRange(sorted, isLow = true, threshold = tirLow, minutes = alerts.criticalHypoMinutes)

        if (!isExtremeLow && !isProlongedLow) return false

        val ackTimestamp = userAcknowledgedHypoTimestamp.get()
        val timeSinceAck = now - ackTimestamp
        val isUnderSnooze = (ackTimestamp > 0 && timeSinceAck < alerts.snoozeHypoMinutes * 60000L) ||
            (now < snoozedHypoUntilMs.get())

        // Safety override: if under snooze, break early only if plummeting (drop rate <= -0.3 mmol/L)
        // or if critically low (< 2.8) AND continuing to drop / stagnant.
        // If glucose is rising after carbs, respect the clinical snooze.
        val delta = if (sorted.size >= 2) latest.valueMmol - sorted[sorted.size - 2].valueMmol else 0.0
        val isDroppingDangerously = (delta <= -0.3) || (latest.valueMmol < 2.8 && delta <= 0.0)

        val cooldownElapsed = now - lastHypoAlertTimestamp.get() >= 5 * 60000L
        val shouldTriggerHypo = if (isUnderSnooze) {
            isDroppingDangerously && cooldownElapsed // break snooze early if plummeting, respecting 5m cooldown
        } else if (ackTimestamp > 0) {
            true // 15-min snooze expired!
        } else {
            // No reaction from user yet: repeat every 5 minutes!
            cooldownElapsed
        }

        if (shouldTriggerHypo) {
            lastHypoAlertTimestamp.set(now)
            userAcknowledgedHypoTimestamp.set(0L) // reset so repeats in 5m if no reaction
            snoozedHypoUntilMs.set(0L) // clear explicit snooze when broken early or expired

            val title = if (isExtremeLow) {
                if (isRu) "🚨 ЭКСТРЕМАЛЬНО НИЗКИЙ САХАР!" else "🚨 EXTREMELY LOW GLUCOSE!"
            } else {
                if (isRu) "🚨 ЗАТЯЖНАЯ ГИПОГЛИКЕМИЯ (${alerts.criticalHypoMinutes}+ мин)!" else "🚨 PROLONGED HYPO (${alerts.criticalHypoMinutes}+ min)!"
            }
            val iobText = if (latest.iob != null && latest.iob > 0.0) {
                String.format(Locale.US, if (isRu) " (IoB: %.1f Ед)" else " (IoB: %.1f U)", latest.iob)
            } else ""
            val bgDisp = formatBgWithUnit(latest.valueMmol, settings.unit, isRu)
            val text = if (isRu) {
                "Текущий сахар: $bgDisp$iobText. Срочно примите быстрые углеводы!"
            } else {
                "Current glucose: $bgDisp$iobText. Take fast-acting carbs now!"
            }
            val toneType = if (isExtremeLow) MedicalSoundPlayer.CriticalToneType.EXTRA_HYPO else MedicalSoundPlayer.CriticalToneType.STANDARD
            sendNotification(
                context = context,
                channelId = CHANNEL_CRITICAL,
                notificationId = NOTIFICATION_ID_CRITICAL,
                title = title,
                text = text,
                tier = AlertTier.CRITICAL,
                vibrate = alerts.isCriticalVibrate,
                flash = alerts.isCriticalFlash,
                volumePercent = 100,
                glucoseDisplay = formatBgValue(latest.valueMmol, settings.unit),
                trendArrow = latest.trendArrow ?: "→",
                primaryContactPhone = alerts.emergencyContactPhone,
                primaryContactName = alerts.emergencyContactName,
                criticalToneType = toneType
            )
            scheduleEmergencySmsIfEnabled(context, latest.valueMmol, latest.trendArrow ?: "→", alerts, settings.patientProfile, isRu, settings.unit)
            return true
        }
        return false
    }

    private fun evaluateCriticalHyper(
        context: Context,
        latest: GlucoseReading,
        sorted: List<GlucoseReading>,
        alerts: AlertSettings,
        settings: UserSettings,
        tirHigh: Double,
        now: Long,
        isRu: Boolean
    ): Boolean {
        if (!alerts.isCriticalEnabled) return false

        val isExtremeHigh = latest.valueMmol > alerts.criticalHighThresholdMmol
        val isProlongedHigh = checkProlongedOutOfRange(sorted, isLow = false, threshold = tirHigh, minutes = alerts.criticalHyperMinutes)

        if (!isExtremeHigh && !isProlongedHigh) return false

        val ackTimestamp = userAcknowledgedHyperTimestamp.get()
        val timeSinceAck = now - ackTimestamp
        val isUnderInitialSnooze = (ackTimestamp > 0 && timeSinceAck < 30 * 60000L) ||
            (now < snoozedHyperUntilMs.get())
        val isBetween30And45 = ackTimestamp > 0 && timeSinceAck in (30 * 60000L)..(45 * 60000L)

        // Check trend & active bolus: is glucose falling or is there active bolus IoB >= threshold?
        val requiredIob = if (isExtremeHigh) 0.5 else 0.2
        val hasActiveBolus = latest.iob != null && latest.iob >= requiredIob
        val isFalling = sorted.size >= 3 && (latest.valueMmol - sorted[sorted.size - 3].valueMmol) <= -0.5

        val shouldTriggerHyper = when {
            isUnderInitialSnooze -> false // give insulin 30 min minimum
            (isBetween30And45 || (hasActiveBolus && timeSinceAck < 60 * 60000L)) && (isFalling || hasActiveBolus) -> false // active bolus working, extend snooze
            ackTimestamp > 0 && timeSinceAck >= (if (hasActiveBolus) 60 * 60000L else 45 * 60000L) -> true // insulin expired or not falling!
            else -> now - lastHyperAlertTimestamp.get() >= 15 * 60000L // no reaction yet: repeat every 15 min
        }

        if (shouldTriggerHyper) {
            lastHyperAlertTimestamp.set(now)
            userAcknowledgedHyperTimestamp.set(0L)

            val title = if (isExtremeHigh) {
                if (isRu) "⚠️ ЭКСТРЕМАЛЬНО ВЫСОКИЙ САХАР!" else "⚠️ EXTREMELY HIGH GLUCOSE!"
            } else {
                if (isRu) "⚠️ ЗАТЯЖНАЯ ГИПЕРГЛИКЕМИЯ (${alerts.criticalHyperMinutes}+ мин)!" else "⚠️ PROLONGED HIGH (${alerts.criticalHyperMinutes}+ min)!"
            }
            val iobText = if (latest.iob != null && latest.iob > 0.0) {
                String.format(Locale.US, if (isRu) " (IoB: %.1f Ед)" else " (IoB: %.1f U)", latest.iob)
            } else ""
            val bgDisp = formatBgWithUnit(latest.valueMmol, settings.unit, isRu)
            val text = if (isRu) {
                "Текущий сахар: $bgDisp$iobText. Проверьте помпу/подколку и кетоны."
            } else {
                "Current glucose: $bgDisp$iobText. Check insulin delivery and ketones."
            }
            val toneType = if (isExtremeHigh) MedicalSoundPlayer.CriticalToneType.EXTRA_HYPER else MedicalSoundPlayer.CriticalToneType.STANDARD
            sendNotification(
                context = context,
                channelId = CHANNEL_CRITICAL,
                notificationId = NOTIFICATION_ID_CRITICAL,
                title = title,
                text = text,
                tier = AlertTier.CRITICAL,
                vibrate = alerts.isCriticalVibrate,
                flash = alerts.isCriticalFlash,
                volumePercent = 100,
                glucoseDisplay = formatBgValue(latest.valueMmol, settings.unit),
                trendArrow = "↑",
                primaryContactPhone = alerts.emergencyContactPhone,
                primaryContactName = alerts.emergencyContactName,
                criticalToneType = toneType
            )
            return true
        }
        return false
    }

    private fun evaluateMainAlert(
        context: Context,
        latest: GlucoseReading,
        sorted: List<GlucoseReading>,
        alerts: AlertSettings,
        settings: UserSettings,
        targetRanges: com.tirup.app.domain.model.TargetRanges,
        now: Long,
        isRu: Boolean,
        effectiveVolume: Int = alerts.alertVolumePercent
    ): Boolean {
        val mainLow = alerts.mainLowThresholdMmol
        val mainHigh = alerts.mainHighThresholdMmol
        if (!alerts.isMainEnabled || sorted.size < 2) return false

        val is5MinCadence = (sorted.last().timestamp - sorted[sorted.size - 2].timestamp >= 3 * 60_000L)
        val adaptivePoints = if (is5MinCadence) minOf(alerts.mainConsecutivePoints, 3) else alerts.mainConsecutivePoints
        val lastPoints = sorted.takeLast(adaptivePoints)

        val isLowConfirmed = if (is5MinCadence) {
            sorted.size >= adaptivePoints && lastPoints.all { it.valueMmol < mainLow }
        } else {
            val lowPoints = sorted.takeLastWhile { it.valueMmol < mainLow }
            lowPoints.size >= 2 && (latest.timestamp - lowPoints.first().timestamp >= 15 * 60_000L)
        }

        val isHighConfirmed = if (is5MinCadence) {
            sorted.size >= adaptivePoints && lastPoints.all { it.valueMmol > mainHigh }
        } else {
            val highPoints = sorted.takeLastWhile { it.valueMmol > mainHigh }
            highPoints.size >= 2 && (latest.timestamp - highPoints.first().timestamp >= 15 * 60_000L)
        }

        if (isLowConfirmed && now >= snoozedHypoUntilMs.get() && now - lastHypoAlertTimestamp.get() >= alerts.snoozeHypoMinutes * 60000L) {
            lastHypoAlertTimestamp.set(now)
            val title = if (isRu) "🔻 Низкий сахар" else "🔻 Low Glucose"
            val bgDisp = formatBgWithUnit(latest.valueMmol, settings.unit, isRu)
            val threshDisp = formatBgValue(mainLow, settings.unit)
            val text = if (isRu) {
                "Глюкоза: $bgDisp ниже порога $threshDisp."
            } else {
                "Glucose: $bgDisp below threshold $threshDisp."
            }
            sendNotification(context, CHANNEL_MAIN, NOTIFICATION_ID_MAIN, title, text, AlertTier.MAIN, alerts.isMainVibrate, alerts.isMainFlash, effectiveVolume)
            return true
        } else if (isHighConfirmed) {
            val isExtremeHigh = latest.valueMmol > targetRanges.veryHighThresholdMmol
            val requiredIob = if (isExtremeHigh) 0.5 else 0.2
            val hasActiveBolus = latest.iob != null && latest.iob >= requiredIob
            val hyperRepeatInterval = if (hasActiveBolus) 60 * 60000L else alerts.snoozeHyperMinutes * 60000L

            val prev = if (sorted.size >= 2) sorted[sorted.size - 2] else null
            val isFalling = (prev != null && latest.valueMmol < prev.valueMmol) ||
                    latest.trendArrow in listOf("↘", "↓", "⇊")

            if (hasActiveBolus && isFalling) {
                Log.i(TAG, "Suppressed High Glucose alert: glucose is falling (${latest.valueMmol} mmol/L) with active IoB (${latest.iob} U)")
                val bgVal = formatBgValue(latest.valueMmol, settings.unit)
                _activeAlertBanner.value = ActiveAlertBanner(
                    tier = AlertTier.MAIN,
                    title = if (isRu) "🔺 Сахар высокий, но снижается"
                            else "🔺 High but dropping",
                    message = String.format(
                        Locale.US,
                        if (isRu) "Глюкоза %s %s. Активный болюс (%.1f Ед) снижает сахар. Сигнал без звука."
                        else "Glucose %s %s. Active bolus (%.1f U) is lowering glucose. Alert muted.",
                        bgVal,
                        latest.trendArrow ?: "↘",
                        latest.iob
                    )
                )
                return true
            }

            if (now >= snoozedHyperUntilMs.get() && now - lastHyperAlertTimestamp.get() >= hyperRepeatInterval) {
                lastHyperAlertTimestamp.set(now)
                val title = if (isRu) "🔺 Высокий сахар" else "🔺 High Glucose"
                val bgDisp = formatBgWithUnit(latest.valueMmol, settings.unit, isRu)
                val threshDisp = formatBgValue(mainHigh, settings.unit)
                val text = if (isRu) {
                    "Глюкоза: $bgDisp выше порога $threshDisp."
                } else {
                    "Glucose: $bgDisp above threshold $threshDisp."
                }
                sendNotification(context, CHANNEL_MAIN, NOTIFICATION_ID_MAIN, title, text, AlertTier.MAIN, alerts.isMainVibrate, alerts.isMainFlash, effectiveVolume)
                return true
            }
        }
        return false
    }

    private fun evaluatePredictiveAlert(
        context: Context,
        latest: GlucoseReading,
        sorted: List<GlucoseReading>,
        alerts: AlertSettings,
        settings: UserSettings,
        targetRanges: com.tirup.app.domain.model.TargetRanges,
        now: Long,
        isRu: Boolean,
        effectiveVolume: Int = alerts.alertVolumePercent
    ): Boolean {
        if (!alerts.isPredictiveEnabled || sorted.size < 5) return false

        val prediction = GlucoseTrendPredictor.predictTrend(
            readings = sorted,
            targetRanges = targetRanges,
            minutesAhead = alerts.predictiveMinutesAhead,
            useTingForHigh = settings.targetMode.name == "TING"
        )

        val isPredictedLow = prediction.event == PredictedEvent.PREDICTED_LOW
        val hasHighIobRisk = (latest.iob != null && latest.iob >= 1.0 && latest.valueMmol <= 6.5 &&
                prediction.rateOfChangeMmolPerMin < -0.01)

        if (now < snoozedPredictiveUntilMs.get()) return false
        val lastPredictive = lastPredictiveAlertTimestamp.get()
        if ((isPredictedLow || hasHighIobRisk) && now - lastPredictive >= 20 * 60000L) {
            lastPredictiveAlertTimestamp.set(now)
            val eventTime = now + (prediction.minutesUntilCrossing ?: 15) * 60000L
            val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(eventTime))
            val title = if (isRu) "Прогноз: ГИПО ~ в $timeStr" else "Predict: LOW ~ at $timeStr"

            val arrow = when {
                prediction.rateOfChangeMmolPerMin <= -0.15 -> "⇊"
                prediction.rateOfChangeMmolPerMin <= -0.06 -> "↓"
                else -> "↘"
            }

            val iobNotice = if (latest.iob != null && latest.iob > 0.0) {
                String.format(Locale.US, if (isRu) " (IoB: %.1f Ед)" else " (IoB: %.1f U)", latest.iob)
            } else ""

            val bgDisp = formatBgWithUnit(latest.valueMmol, settings.unit, isRu)
            val rateDisp = formatRateWithUnit(kotlin.math.abs(prediction.rateOfChangeMmolPerMin), settings.unit, isRu)
            val text = if (isRu) {
                "Сахар $bgDisp $arrow$iobNotice падает со скоростью $rateDisp."
            } else {
                "Glucose $bgDisp $arrow$iobNotice dropping at $rateDisp."
            }
            sendNotification(context, CHANNEL_PREDICTIVE, NOTIFICATION_ID_PREDICTIVE, title, text, AlertTier.PREDICTIVE, alerts.isPredictiveVibrate, alerts.isPredictiveFlash, effectiveVolume)
            return true
        } else if (prediction.event == PredictedEvent.PREDICTED_HIGH && now - lastPredictive >= 30 * 60000L) {
            lastPredictiveAlertTimestamp.set(now)
            val eventTime = now + (prediction.minutesUntilCrossing ?: 15) * 60000L
            val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(eventTime))
            val title = if (isRu) "Прогноз: ГИПЕР ~ в $timeStr" else "Predict: HIGH ~ at $timeStr"

            val arrow = when {
                prediction.rateOfChangeMmolPerMin >= 0.15 -> "⇈"
                prediction.rateOfChangeMmolPerMin >= 0.06 -> "↑"
                else -> "↗"
            }

            val bgDisp = formatBgWithUnit(latest.valueMmol, settings.unit, isRu)
            val rateDisp = formatRateWithUnit(prediction.rateOfChangeMmolPerMin, settings.unit, isRu)
            val text = if (isRu) {
                "Сахар $bgDisp $arrow растёт со скоростью $rateDisp."
            } else {
                "Glucose $bgDisp $arrow rising at $rateDisp."
            }
            sendNotification(context, CHANNEL_PREDICTIVE, NOTIFICATION_ID_PREDICTIVE, title, text, AlertTier.PREDICTIVE, alerts.isPredictiveVibrate, alerts.isPredictiveFlash, effectiveVolume)
            return true
        }
        return false
    }

    private fun evaluateRapidChangeAlert(
        context: Context,
        latest: GlucoseReading,
        sorted: List<GlucoseReading>,
        alerts: AlertSettings,
        settings: UserSettings,
        now: Long,
        isRu: Boolean,
        effectiveVolume: Int = alerts.alertVolumePercent
    ): Boolean {
        if (!alerts.isRapidChangeEnabled || sorted.size < 2) return false

        if (now < snoozedRapidChangeUntilMs.get()) return false
        val lastAlert = lastRapidChangeAlertTimestamp.get()
        if (now - lastAlert < 15 * 60000L) return false

        // Calculate rate of change in mmol/L per minute.
        // If >= 4 points available, use linear regression from GlucoseTrendPredictor
        // to filter out sensor noise / compression artifacts.
        val rate = if (sorted.size >= 4) {
            val pred = GlucoseTrendPredictor.predictTrend(
                readings = sorted,
                targetRanges = com.tirup.app.domain.model.TargetRanges(),
                minutesAhead = 15
            )
            pred.rateOfChangeMmolPerMin
        } else {
            val prev = sorted[sorted.size - 2]
            val dtMin = (latest.timestamp - prev.timestamp).toDouble() / 60000.0
            if (dtMin in 0.5..15.0) {
                (latest.valueMmol - prev.valueMmol) / dtMin
            } else {
                0.0
            }
        }

        val isFallingFast = rate <= -alerts.rapidFallThresholdMmolPerMin
        val isRisingFast = rate >= alerts.rapidRiseThresholdMmolPerMin

        if (!isFallingFast && !isRisingFast) return false

        lastRapidChangeAlertTimestamp.set(now)

        val arrow = when {
            rate <= -0.15 -> "⇊"
            rate <= -0.08 -> "↓"
            rate >= 0.15 -> "⇈"
            rate >= 0.08 -> "↑"
            else -> if (isFallingFast) "↘" else "↗"
        }

        val title = if (isFallingFast) {
            if (isRu) "🔻 Резкое падение сахара $arrow" else "🔻 Rapid Glucose Drop $arrow"
        } else {
            if (isRu) "🔺 Резкий рост сахара $arrow" else "🔺 Rapid Glucose Rise $arrow"
        }

        val bgDisp = formatBgWithUnit(latest.valueMmol, settings.unit, isRu)
        val rateDisp = formatRateWithUnit(kotlin.math.abs(rate), settings.unit, isRu)
        val text = if (isRu) {
            "Сахар: $bgDisp ($arrow), скорость: $rateDisp."
        } else {
            "Glucose: $bgDisp ($arrow), rate: $rateDisp."
        }

        sendNotification(
            context = context,
            channelId = CHANNEL_RAPID_CHANGE,
            notificationId = NOTIFICATION_ID_RAPID_CHANGE,
            title = title,
            text = text,
            tier = AlertTier.RAPID_CHANGE,
            vibrate = alerts.isRapidChangeVibrate,
            flash = alerts.isRapidChangeFlash,
            volumePercent = effectiveVolume,
            glucoseDisplay = formatBgValue(latest.valueMmol, settings.unit),
            trendArrow = arrow,
            isRu = isRu
        )
        return true
    }

    private fun checkProlongedOutOfRange(
        readings: List<GlucoseReading>,
        isLow: Boolean,
        threshold: Double,
        minutes: Int
    ): Boolean {
        if (readings.isEmpty()) return false
        val latest = readings.last()
        val isLatestOutOfRange = if (isLow) latest.valueMmol < threshold else latest.valueMmol > threshold
        if (!isLatestOutOfRange) return false

        // Take continuous out-of-range readings ending at latest reading
        val outOfRangeReadings = readings.takeLastWhile {
            if (isLow) it.valueMmol < threshold else it.valueMmol > threshold
        }
        val minPoints = if (minutes >= 60) 5 else 3
        if (outOfRangeReadings.size < minPoints) return false

        // Ensure no unrealistic gaps between consecutive points (max 15 min gap allowed)
        for (i in 1 until outOfRangeReadings.size) {
            val gapMs = kotlin.math.abs(outOfRangeReadings[i].timestamp - outOfRangeReadings[i - 1].timestamp)
            if (gapMs > 15 * 60_000L) {
                return false
            }
        }

        val durationMs = latest.timestamp - outOfRangeReadings.first().timestamp
        // Allow a small grace margin of 90s for CGM sampling jitter (e.g. 5m05s vs 5m00s)
        val requiredDurationMs = (minutes * 60_000L) - 90_000L
        return durationMs >= requiredDurationMs
    }

    private fun formatBgValue(valueMmol: Double, unit: com.tirup.app.domain.model.GlucoseUnit): String {
        return if (unit == com.tirup.app.domain.model.GlucoseUnit.MG_DL) {
            kotlin.math.round(valueMmol * 18.0182).toInt().toString()
        } else {
            String.format(Locale.US, "%.1f", valueMmol)
        }
    }

    private fun formatBgWithUnit(valueMmol: Double, unit: com.tirup.app.domain.model.GlucoseUnit, isRu: Boolean): String {
        val valStr = formatBgValue(valueMmol, unit)
        val unitLabel = if (unit == com.tirup.app.domain.model.GlucoseUnit.MG_DL) {
            if (isRu) "мг/дл" else "mg/dL"
        } else {
            if (isRu) "ммоль/л" else "mmol/L"
        }
        return "$valStr $unitLabel"
    }

    private fun formatRateWithUnit(rateMmolPerMin: Double, unit: com.tirup.app.domain.model.GlucoseUnit, isRu: Boolean): String {
        return if (unit == com.tirup.app.domain.model.GlucoseUnit.MG_DL) {
            val rateMg = rateMmolPerMin * 18.0182
            val unitLabel = if (isRu) "мг/дл/мин" else "mg/dL/min"
            String.format(Locale.US, "%.1f %s", rateMg, unitLabel)
        } else {
            val unitLabel = if (isRu) "ммоль/л/мин" else "mmol/L/min"
            String.format(Locale.US, "%.2f %s", rateMmolPerMin, unitLabel)
        }
    }

    private fun formatAlertBodyWithColor(text: String): CharSequence {
        val regex = Regex("""(\d{1,3}(?:[.,]\d+)?)\s*(ммоль/л|mmol/L|мг/дл|mg/dL)""")
        val match = regex.find(text) ?: run {
            val fallbackRegex = Regex("""(\d{1,2}[.,]\d+)""")
            val fbMatch = fallbackRegex.find(text) ?: return text
            val numStr = fbMatch.groupValues[1].replace(',', '.')
            val value = numStr.toDoubleOrNull() ?: return text
            val colorHex = when {
                value < 3.9 -> "#EF4444"
                value <= 7.8 -> "#4ADE80"
                value <= 10.0 -> "#10B981"
                value <= 13.9 -> "#F59E0B"
                else -> "#EF4444"
            }
            val matchedStr = fbMatch.value
            val replacement = "<font color='$colorHex'><b>$matchedStr</b></font>"
            val htmlText = text.replaceFirst(matchedStr, replacement)
            return HtmlCompat.fromHtml(htmlText, HtmlCompat.FROM_HTML_MODE_LEGACY)
        }

        val numStr = match.groupValues[1].replace(',', '.')
        val unitStr = match.groupValues[2]
        val rawValue = numStr.toDoubleOrNull() ?: return text
        val isMgDl = unitStr.equals("mg/dL", ignoreCase = true) || unitStr.equals("мг/дл", ignoreCase = true)
        val valueMmol = if (isMgDl) rawValue / 18.0182 else rawValue

        val colorHex = when {
            valueMmol < 3.9 -> "#EF4444"
            valueMmol <= 7.8 -> "#4ADE80"
            valueMmol <= 10.0 -> "#10B981"
            valueMmol <= 13.9 -> "#F59E0B"
            else -> "#EF4444"
        }

        val matchedStr = match.value
        val replacement = "<font color='$colorHex'><b>$matchedStr</b></font>"
        val htmlText = text.replaceFirst(matchedStr, replacement)
        return HtmlCompat.fromHtml(htmlText, HtmlCompat.FROM_HTML_MODE_LEGACY)
    }

    private fun sendNotification(
        context: Context,
        channelId: String,
        notificationId: Int,
        title: String,
        text: String,
        tier: AlertTier,
        vibrate: Boolean,
        flash: Boolean,
        volumePercent: Int = 80,
        glucoseDisplay: String = "2.8",
        trendArrow: String = "⇊",
        primaryContactPhone: String = "",
        primaryContactName: String = "",
        criticalToneType: MedicalSoundPlayer.CriticalToneType = MedicalSoundPlayer.CriticalToneType.STANDARD,
        titleEn: String = "",
        textEn: String = "",
        isRu: Boolean = true
    ) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val appIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_GOTO_FOCUS, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            appIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val priority = when (tier) {
            AlertTier.CRITICAL -> NotificationCompat.PRIORITY_MAX
            AlertTier.SIGNAL_LOSS -> NotificationCompat.PRIORITY_MAX
            AlertTier.MAIN -> NotificationCompat.PRIORITY_HIGH
            AlertTier.PREDICTIVE -> NotificationCompat.PRIORITY_HIGH
            AlertTier.RAPID_CHANGE -> NotificationCompat.PRIORITY_HIGH
        }

        val alertHex = when (tier) {
            AlertTier.CRITICAL -> "#EF4444"
            AlertTier.MAIN -> if (title.contains("гипо", true) || title.contains("low", true)) "#EF4444" else "#F59E0B"
            AlertTier.PREDICTIVE -> if (title.contains("гипо", true) || title.contains("low", true)) "#F59E0B" else "#F59E0B"
            AlertTier.SIGNAL_LOSS -> "#F59E0B"
            AlertTier.RAPID_CHANGE -> if (title.contains("паден", true) || title.contains("fall", true) || title.contains("drop", true)) "#EF4444" else "#06B6D4"
        }

        val alertColor = Color.parseColor(alertHex)

        val scopeMask = resolveScopeMask(tier, notificationId, title)
        activeAlertScopeMask.set(scopeMask)
        val defaultSnoozeMin = if ((scopeMask and AlarmSyncScope.HYPO) != 0) 15 else 30

        // Add direct native OK + universal Snooze buttons right in the notification shade
        val dismissIntent = Intent(context, AlertActionReceiver::class.java).apply {
            action = AlertActionReceiver.ACTION_DISMISS_CRITICAL
            putExtra("notification_id", notificationId)
            putExtra(AlertActionReceiver.EXTRA_SCOPE_MASK, scopeMask)
        }
        val dismissPendingIntent = PendingIntent.getBroadcast(
            context,
            notificationId + 1000,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val snoozeIntent = Intent(context, AlertActionReceiver::class.java).apply {
            action = AlertActionReceiver.ACTION_SNOOZE_ALERT
            putExtra("notification_id", notificationId)
            putExtra(AlertActionReceiver.EXTRA_SCOPE_MASK, scopeMask)
            putExtra(AlertActionReceiver.EXTRA_SNOOZE_MINUTES, defaultSnoozeMin)
        }
        val snoozePendingIntent = PendingIntent.getBroadcast(
            context,
            notificationId + 2000,
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val formattedBody = formatAlertBodyWithColor(text)

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setColor(alertColor)
            .setContentTitle(title)
            .setContentText(formattedBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(formattedBody))
            .setPriority(priority)
            .setContentIntent(pendingIntent)
            .setSilent(true)
            .setSound(null)
            .setAutoCancel(true)
            .addAction(0, if (isRu) "ОК" else "OK", dismissPendingIntent)
            .addAction(
                0,
                if (isRu) "Отложить (${defaultSnoozeMin}м)" else "Snooze (${defaultSnoozeMin}m)",
                snoozePendingIntent
            )

        if (tier == AlertTier.PREDICTIVE || tier == AlertTier.RAPID_CHANGE) {
            // Unread predictive/rapid alert is only valid for 20 minutes
            builder.setTimeoutAfter(20 * 60 * 1000L)
        } else if (tier == AlertTier.MAIN) {
            // Automatically clear unread main alerts after 60 minutes
            builder.setTimeoutAfter(60 * 60 * 1000L)
        }

        if (tier == AlertTier.CRITICAL || tier == AlertTier.SIGNAL_LOSS) {
            builder.setCategory(NotificationCompat.CATEGORY_ALARM)
        }

        var isCritHypoTriggered = false
        if (tier == AlertTier.CRITICAL && notificationId != NOTIFICATION_ID_LOW_BATTERY) {
            isCriticalAlarmActive = true
            _criticalAlarmActiveFlow.value = true

            val isHypo = (title.contains("гипо", true) ||
                    title.contains("hypo", true) ||
                    title.contains("низкий", true) ||
                    title.contains("low", true) ||
                    title.contains("Тест", true) ||
                    title.contains("Test", true)) && !title.contains("батаре", true) && !title.contains("battery", true)
            if (isHypo) {
                isCritHypoTriggered = true
                isCriticalHypoAlarmActive.set(true)
                // Wake up screen and hold CPU
                try {
                    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    if (rescueWakeLock?.isHeld == true) {
                try { rescueWakeLock?.release() } catch (_: Exception) {}
            }
                    @Suppress("DEPRECATION")
                    rescueWakeLock = pm?.newWakeLock(
                        PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                        "TIRUp:PatientRescueWakeLock"
                    )?.apply {
                        setReferenceCounted(false)
                        acquire(30_000L)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to acquire rescueWakeLock: ${e.message}")
                }

                val fullScreenIntent = Intent(context, PatientCriticalHypoActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(PatientCriticalHypoActivity.EXTRA_GLUCOSE, glucoseDisplay)
                    putExtra(PatientCriticalHypoActivity.EXTRA_TREND, trendArrow)
                    putExtra(PatientCriticalHypoActivity.EXTRA_IS_TEST, title.contains("Тест", true) || title.contains("Test", true))
                    val isRuIntent = title.any { it in '\u0400'..'\u04FF' }
                    putExtra(PatientCriticalHypoActivity.EXTRA_IS_RU, isRuIntent)
                    putExtra(
                        PatientCriticalHypoActivity.EXTRA_UNIT_LABEL,
                        if (glucoseDisplay.contains(".")) (if (isRuIntent) "ммоль/л" else "mmol/L") else (if (isRuIntent) "мг/дл" else "mg/dL")
                    )
                    putExtra(PatientCriticalHypoActivity.EXTRA_PRIMARY_CONTACT_PHONE, primaryContactPhone)
                    putExtra(PatientCriticalHypoActivity.EXTRA_PRIMARY_CONTACT_NAME, primaryContactName)
                }
                val fullScreenPending = PendingIntent.getActivity(
                    context,
                    201,
                    fullScreenIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.setFullScreenIntent(fullScreenPending, true)
                builder.setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

                try {
                    context.startActivity(fullScreenIntent)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not launch PatientCriticalHypoActivity directly: ${e.message}")
                }
            }
        }

        if (vibrate) {
            triggerVibration(context, tier)
        }

        if (flash) {
            triggerFlashlight(context, tier)
        }

        if (notificationId == NOTIFICATION_ID_LAST_CHANCE) {
            MedicalSoundPlayer.playLastChanceAlertTone()
        } else if (notificationId == NOTIFICATION_ID_LOW_BATTERY) {
            val batThreshold = when (tier) {
                AlertTier.CRITICAL -> 5
                AlertTier.MAIN -> 10
                else -> 15
            }
            MedicalSoundPlayer.playBatteryAlert(batThreshold, volumePercent)
        } else if (tier == AlertTier.CRITICAL) {
            when (criticalToneType) {
                MedicalSoundPlayer.CriticalToneType.EXTRA_HYPO -> MedicalSoundPlayer.playExtraHypoSiren()
                MedicalSoundPlayer.CriticalToneType.EXTRA_HYPER -> MedicalSoundPlayer.playExtraHyperAlarm()
                MedicalSoundPlayer.CriticalToneType.STANDARD -> {
                    if (title.contains("гипо", ignoreCase = true) ||
                        title.contains("hypo", ignoreCase = true) ||
                        title.contains("low", ignoreCase = true)
                    ) {
                        MedicalSoundPlayer.playProlongedHypoAlert(volumePercent)
                    } else {
                        MedicalSoundPlayer.playProlongedHyperAlert(volumePercent)
                    }
                }
            }
        } else if (tier == AlertTier.PREDICTIVE) {
            MedicalSoundPlayer.playPredictiveAlert(volumePercent)
        } else if (tier == AlertTier.RAPID_CHANGE) {
            if (title.contains("паден", ignoreCase = true) || title.contains("fall", ignoreCase = true) || title.contains("drop", ignoreCase = true)) {
                MedicalSoundPlayer.playFallingFastAlert(volumePercent)
            } else {
                MedicalSoundPlayer.playRisingFastAlert(volumePercent)
            }
        } else if (tier == AlertTier.MAIN) {
            if (title.contains("низк", ignoreCase = true) || title.contains("low", ignoreCase = true) || title.contains("гипо", ignoreCase = true)) {
                MedicalSoundPlayer.playLowAlert(volumePercent)
            } else {
                MedicalSoundPlayer.playHighAlert(volumePercent)
            }
        } else if (tier == AlertTier.SIGNAL_LOSS) {
            MedicalSoundPlayer.playSignalLossAlert(volumePercent)
        } else {
            MedicalSoundPlayer.playSound(tier, volumePercent)
        }

        _activeAlertBanner.value = ActiveAlertBanner(
            tier = tier,
            title = title,
            message = text,
            timestamp = System.currentTimeMillis()
        )

        val isTestAlert = title.contains("Тест", ignoreCase = true) || title.contains("Test", ignoreCase = true)
        logAlert(tier = tier, title = title, text = text, titleEn = titleEn, textEn = textEn, isTest = isTestAlert)

        if (!isTestAlert) {
            AlarmSyncManager.onLocalAlarmTriggered(
                context = context,
                scopeMask = scopeMask,
                isCriticalHypo = isCritHypoTriggered
            )
        }

        try {
            nm.notify(notificationId, builder.build())
            Log.i(TAG, "Sent notification tier=$tier: $title")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send notification: ${e.message}")
        }
    }

    private fun getVibrator(context: Context): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private fun triggerVibration(context: Context, tier: AlertTier) {
        try {
            val vibrator = getVibrator(context) ?: return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val pattern = when (tier) {
                    AlertTier.PREDICTIVE -> longArrayOf(0, 150, 100, 150)
                    AlertTier.SIGNAL_LOSS -> longArrayOf(0, 250, 150, 250)
                    AlertTier.RAPID_CHANGE -> longArrayOf(0, 200, 100, 200, 100, 200)
                    // Tier 2: 3 pulses synchronized with 1.5s pauses
                    AlertTier.MAIN -> longArrayOf(0, 320, 1500, 320, 1500, 320)
                    // Tier 3: High urgency repeat pattern for ~12 seconds
                    AlertTier.CRITICAL -> longArrayOf(
                        0, 400, 200, 400, 200, 600, 350,
                        400, 200, 400, 200, 600, 350,
                        400, 200, 400, 200, 600, 350,
                        400, 200, 400, 200, 600
                    )
                }
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(300)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Vibration failed: ${e.message}")
        }
    }

    private fun triggerFlashlight(context: Context, tier: AlertTier) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return

        flashJob?.cancel()
        flashJob = CoroutineScope(Dispatchers.IO).launch {
            var activeCameraId: String? = null
            try {
                val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                    val chars = cameraManager.getCameraCharacteristics(id)
                    chars.get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } ?: return@launch
                activeCameraId = cameraId

                when (tier) {
                    AlertTier.PREDICTIVE -> {
                        cameraManager.setTorchMode(cameraId, true)
                        delay(140)
                        cameraManager.setTorchMode(cameraId, false)
                    }
                    AlertTier.RAPID_CHANGE -> {
                        for (i in 0 until 2) {
                            cameraManager.setTorchMode(cameraId, true)
                            delay(120)
                            cameraManager.setTorchMode(cameraId, false)
                            if (i < 1) delay(200)
                        }
                    }
                    AlertTier.MAIN -> {
                        // 3 pulses synchronized with 1.5s pauses
                        for (i in 0 until 3) {
                            cameraManager.setTorchMode(cameraId, true)
                            delay(160)
                            cameraManager.setTorchMode(cameraId, false)
                            if (i < 2) delay(1500)
                        }
                    }
                    AlertTier.CRITICAL -> {
                        // Strobe series for up to 12 seconds, stops if cancelled
                        for (i in 0 until 24) {
                            if (!isCriticalAlarmActive) break
                            cameraManager.setTorchMode(cameraId, true)
                            delay(160)
                            cameraManager.setTorchMode(cameraId, false)
                            delay(340)
                        }
                    }
                    AlertTier.SIGNAL_LOSS -> {
                        // Signal loss does not pulse flashlight
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Flashlight pulse failed: ${e.message}")
            } finally {
                // Guarantee torch is turned off even if coroutine was cancelled or interrupted
                withContext(NonCancellable) {
                    try {
                        activeCameraId?.let { id ->
                            cameraManager.setTorchMode(id, false)
                        }
                    } catch (ignored: Exception) {
                        Log.w(TAG, "Failed to force reset torch in finally: ${ignored.message}")
                    }
                    Unit
                }
            }
        }
    }

    private fun turnOffFlashlight(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
            val cameraId = cameraManager.cameraIdList.firstOrNull() ?: return
            cameraManager.setTorchMode(cameraId, false)
        } catch (e: Exception) {}
    }

    fun createGlucoseStatusIcon(text: String): IconCompat {
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        }

        var textSize = 54f
        paint.textSize = textSize
        val targetWidth = size * 0.92f
        val measured = paint.measureText(text)
        if (measured > targetWidth) {
            textSize *= (targetWidth / measured)
            paint.textSize = textSize
        }

        val x = size / 2f
        val y = (size / 2f) - ((paint.descent() + paint.ascent()) / 2f)
        canvas.drawText(text, x, y, paint)
        return IconCompat.createWithBitmap(bitmap)
    }

    /**
     * Publishes or refreshes an ongoing lockscreen / status-bar notification with the latest glucose,
     * trend arrow, velocity delta, TIR progress and active IoB / CoB (silent, public visibility).
     */
    fun updateLockscreenNotification(
        context: Context,
        latestReading: GlucoseReading?,
        todayReadings: List<GlucoseReading>,
        settings: UserSettings,
        streakDays: Int = 0
    ) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (!settings.isLockscreenNotificationEnabled || latestReading == null) {
            nm.cancel(NOTIFICATION_ID_LOCKSCREEN)
            return
        }

        initChannels(context)

        val isRu = settings.language.equals("RU", ignoreCase = true)
        val isMmol = settings.unit == com.tirup.app.domain.model.GlucoseUnit.MMOL_L

        val now = System.currentTimeMillis()
        val elapsedMs = (now - latestReading.timestamp).coerceAtLeast(0L)
        val elapsedMin = (elapsedMs / 60_000L).toInt()

        val signalLossThresholdMin = settings.alertSettings.signalLossMinutes.coerceIn(10, 60)
        val isSignalLost = elapsedMin >= signalLossThresholdMin
        val isStale = elapsedMin > 5

        val lastKnownGlucose = if (isMmol) {
            String.format(Locale.US, "%.1f", latestReading.valueMmol)
        } else {
            "${(latestReading.valueMmol * 18.0182).roundToInt()}"
        }

        val glucoseStr: String
        val arrow: String
        val hexColor: String
        val timeStr: String
        var deltaStr = ""

        val isExpired = isStale || isSignalLost
        val grayHex = "#94A3B8"
        val grayColor = Color.parseColor(grayHex)

        if (isSignalLost) {
            glucoseStr = if (lastKnownGlucose.isNotEmpty()) lastKnownGlucose else "--"
            arrow = ""
            hexColor = grayHex
            val lastTimeFormatted = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(latestReading.timestamp))
            timeStr = if (isRu) "Посл: $lastTimeFormatted" else "last: $lastTimeFormatted"
        } else if (isStale) {
            glucoseStr = lastKnownGlucose
            arrow = latestReading.trendArrow ?: ""
            hexColor = grayHex
            timeStr = if (isRu) "${elapsedMin}мин." else "${elapsedMin}m ago"
        } else {
            glucoseStr = lastKnownGlucose
            arrow = latestReading.trendArrow ?: ""
            timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(latestReading.timestamp))

            val v = latestReading.valueMmol
            hexColor = when {
                v < 3.9 -> "#EF4444"
                v <= 7.8 -> "#4ADE80"
                v <= 10.0 -> "#10B981"
                v <= 13.9 -> "#F59E0B"
                else -> "#EF4444"
            }

            // Delta
            val sorted = todayReadings.sortedBy { it.timestamp }
            if (sorted.size >= 2) {
                val targetTime = latestReading.timestamp - 5 * 60_000L
                val candidate = sorted
                    .filter { it.timestamp in (targetTime - 120_000L)..(targetTime + 120_000L) && it.timestamp != latestReading.timestamp }
                    .minByOrNull { kotlin.math.abs(it.timestamp - targetTime) }
                val reference = candidate ?: sorted.filter { it.timestamp < latestReading.timestamp }.maxByOrNull { it.timestamp }
                if (reference != null) {
                    val diff = latestReading.valueMmol - reference.valueMmol
                    deltaStr = if (isMmol) {
                        String.format(Locale.US, "%+.1f", diff)
                    } else {
                        val dMg = (diff * 18.0182).roundToInt()
                        "${if (dMg > 0) "+" else ""}$dMg"
                    }
                }
            }
        }

        val displayGlucose: CharSequence = if (isExpired) {
            SpannableString(glucoseStr).apply {
                setSpan(StrikethroughSpan(), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } else {
            glucoseStr
        }

        val titleHtml = if (isSignalLost) {
            val signalLostLabel = if (isRu) "📡 Потеря связи ($elapsedMin мин)" else "📡 Signal Lost ($elapsedMin min)"
            "<font color='$grayHex'><b><s>$glucoseStr</s> $signalLostLabel</b></font> &nbsp;&nbsp; <font color='#64748B'>$timeStr</font>"
        } else if (isStale) {
            val deltaHtml = if (deltaStr.isNotEmpty()) " <font color='$grayHex'>($deltaStr)</font>" else ""
            "<font color='$grayHex'><b><s>$glucoseStr</s> $arrow</b>$deltaHtml &nbsp;&nbsp; $timeStr</font>"
        } else {
            val deltaHtml = if (deltaStr.isNotEmpty()) " <font color='$hexColor'>($deltaStr)</font>" else ""
            "<font color='$hexColor'><b>$glucoseStr $arrow</b></font>$deltaHtml &nbsp;&nbsp; <font color='#94A3B8'>$timeStr</font>"
        }
        val titleSpanned = HtmlCompat.fromHtml(titleHtml, HtmlCompat.FROM_HTML_MODE_LEGACY)

        // Body with TIR, IoB and CoB
        val inRangeCount = todayReadings.count {
            if (settings.targetMode == TargetMode.TIR) {
                it.valueMmol in settings.targetRanges.tirLowMmol..settings.targetRanges.tirHighMmol
            } else {
                it.valueMmol in settings.targetRanges.tirLowMmol..settings.targetRanges.tingHighMmol
            }
        }
        val tirPercent = if (todayReadings.isNotEmpty()) (inRangeCount * 100 / todayReadings.size) else 0
        val targetName = settings.targetMode.name
        val tirColor = if (tirPercent >= 70) "#10B981" else if (tirPercent >= 50) "#F59E0B" else "#EF4444"

        val extrasList = mutableListOf<String>()
        if (isSignalLost) {
            val lastLabel = if (isRu) "Посл: $lastKnownGlucose" else "Last: $lastKnownGlucose"
            extrasList.add("<font color='$grayHex'><b><s>$lastLabel</s></b></font>")
        }
        val tirBadgeColor = if (isExpired) grayHex else tirColor
        extrasList.add("<font color='$tirBadgeColor'><b>$targetName: $tirPercent%</b></font>")

        val hasStreak = !isSignalLost && streakDays > 0
        val streakFormatted = if (hasStreak) (if (isRu) "🔥 $streakDays д." else "🔥 ${streakDays}d") else ""
        if (hasStreak) {
            val streakColor = if (isExpired) grayHex else "#F59E0B"
            extrasList.add("<font color='$streakColor'><b>$streakFormatted</b></font>")
        }

        val hasIob = !isSignalLost && latestReading.iob != null && latestReading.iob > 0.05
        val iobFormatted = if (hasIob) String.format(Locale.US, if (isRu) "💉 %.2f Ед" else "💉 %.2f U", latestReading.iob) else ""
        if (hasIob) {
            val iobColor = if (isExpired) grayHex else "#38BDF8"
            extrasList.add("<font color='$iobColor'><b>$iobFormatted</b></font>")
        }

        val hasCob = !isSignalLost && latestReading.cob != null && latestReading.cob > 0.5
        val cobFormatted = if (hasCob) String.format(Locale.US, if (isRu) "🍞 %.0f г" else "🍞 %.0f g", latestReading.cob) else ""
        if (hasCob) {
            val cobColor = if (isExpired) grayHex else "#FBBF24"
            extrasList.add("<font color='$cobColor'><b>$cobFormatted</b></font>")
        }

        val resolvedBattery = com.tirup.app.domain.model.MasterBatteryResolver.resolve(
            userSettings = settings,
            lanStatus = com.tirup.app.data.network.XdripLanManager.statusFlow.value,
            nightscoutStatus = com.tirup.app.data.network.NightscoutStatusManager.statusFlow.value
        )
        val hasMasterBattery = resolvedBattery != null && !resolvedBattery.isStale && !isExpired
        if (hasMasterBattery) {
            val bat = resolvedBattery!!.percent
            val batColor = when {
                bat <= 15 -> "#EF4444"
                bat <= 25 -> "#F59E0B"
                else -> "#10B981"
            }
            val batText = "🔋 $bat%"
            extrasList.add("<font color='$batColor'><b>$batText</b></font>")
        }

        val bodyHtml = extrasList.joinToString(" &nbsp;<font color='#64748B'>•</font>&nbsp; ")
        val bodySpanned = HtmlCompat.fromHtml(bodyHtml, HtmlCompat.FROM_HTML_MODE_LEGACY)

        val appIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_GOTO_FOCUS, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_LOCKSCREEN,
            appIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val lockViews = android.widget.RemoteViews(context.packageName, R.layout.notification_glucose_lockscreen).apply {
            setTextViewText(R.id.notif_glucose, displayGlucose)
            setTextColor(R.id.notif_glucose, if (isExpired) grayColor else Color.parseColor(hexColor))
            setTextViewText(R.id.notif_arrow, arrow)
            setTextColor(R.id.notif_arrow, if (isExpired) grayColor else Color.parseColor(hexColor))

            if (deltaStr.isNotEmpty() && !isSignalLost) {
                setViewVisibility(R.id.notif_delta, android.view.View.VISIBLE)
                setTextViewText(R.id.notif_delta, "Δ $deltaStr")
                setTextColor(R.id.notif_delta, if (isExpired) grayColor else Color.parseColor(hexColor))
            } else {
                setViewVisibility(R.id.notif_delta, android.view.View.GONE)
            }

            setTextViewText(R.id.notif_time, timeStr)
            setTextColor(R.id.notif_time, grayColor)

            if (isSignalLost) {
                val signalLostText = if (isRu) "📡 Потеря связи ($elapsedMin мин)" else "📡 Signal Lost ($elapsedMin min)"
                setTextViewText(R.id.notif_tir, signalLostText)
                setTextColor(R.id.notif_tir, grayColor)
                setViewVisibility(R.id.notif_dot_streak, android.view.View.GONE)
                setViewVisibility(R.id.notif_streak, android.view.View.GONE)
                setViewVisibility(R.id.notif_dot1, android.view.View.GONE)
                setViewVisibility(R.id.notif_iob, android.view.View.GONE)
                setViewVisibility(R.id.notif_dot2, android.view.View.GONE)
                setViewVisibility(R.id.notif_cob, android.view.View.GONE)
            } else {
                setTextViewText(R.id.notif_tir, "$targetName: $tirPercent%")
                setTextColor(R.id.notif_tir, if (isExpired) grayColor else Color.parseColor(tirColor))

                if (hasStreak) {
                    setViewVisibility(R.id.notif_dot_streak, android.view.View.VISIBLE)
                    setViewVisibility(R.id.notif_streak, android.view.View.VISIBLE)
                    setTextViewText(R.id.notif_streak, streakFormatted)
                    setTextColor(R.id.notif_streak, if (isExpired) grayColor else Color.parseColor("#F59E0B"))
                } else {
                    setViewVisibility(R.id.notif_dot_streak, android.view.View.GONE)
                    setViewVisibility(R.id.notif_streak, android.view.View.GONE)
                }

                if (hasIob) {
                    setViewVisibility(R.id.notif_dot1, android.view.View.VISIBLE)
                    setViewVisibility(R.id.notif_iob, android.view.View.VISIBLE)
                    setTextViewText(R.id.notif_iob, iobFormatted)
                    setTextColor(R.id.notif_iob, if (isExpired) grayColor else Color.parseColor("#38BDF8"))
                } else {
                    setViewVisibility(R.id.notif_dot1, android.view.View.GONE)
                    setViewVisibility(R.id.notif_iob, android.view.View.GONE)
                }

                if (hasCob) {
                    setViewVisibility(R.id.notif_cob, android.view.View.VISIBLE)
                    setTextViewText(R.id.notif_cob, cobFormatted)
                    setTextColor(R.id.notif_cob, if (isExpired) grayColor else Color.parseColor("#FBBF24"))
                    if (hasIob || hasStreak) {
                        setViewVisibility(R.id.notif_dot2, android.view.View.VISIBLE)
                    } else {
                        setViewVisibility(R.id.notif_dot1, android.view.View.VISIBLE)
                        setViewVisibility(R.id.notif_dot2, android.view.View.GONE)
                    }
                } else {
                    setViewVisibility(R.id.notif_dot2, android.view.View.GONE)
                    setViewVisibility(R.id.notif_cob, android.view.View.GONE)
                    if (!hasIob && !hasStreak) {
                        setViewVisibility(R.id.notif_dot1, android.view.View.GONE)
                    }
                }
            }

            if (hasMasterBattery) {
                val batPct = resolvedBattery!!.percent
                setViewVisibility(R.id.notif_dot3, android.view.View.VISIBLE)
                setViewVisibility(R.id.notif_battery, android.view.View.VISIBLE)
                val batText = "🔋 $batPct%"
                setTextViewText(R.id.notif_battery, batText)
                val batColor = when {
                    batPct <= 15 -> Color.parseColor("#EF4444")
                    batPct <= 25 -> Color.parseColor("#F59E0B")
                    else -> Color.parseColor("#10B981")
                }
                setTextColor(R.id.notif_battery, batColor)
            } else {
                setViewVisibility(R.id.notif_dot3, android.view.View.GONE)
                setViewVisibility(R.id.notif_battery, android.view.View.GONE)
            }
        }

        val statusIcon = if (settings.showGlucoseInStatusBar) {
            val statusText = if (isSignalLost) "--" else glucoseStr
            createGlucoseStatusIcon(statusText)
        } else {
            IconCompat.createWithResource(context, R.mipmap.ic_launcher)
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_LOCKSCREEN)
            .setSmallIcon(statusIcon)
            .setColor(if (isExpired) grayColor else Color.parseColor(hexColor))
            .setCustomContentView(lockViews)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setContentTitle(titleSpanned)
            .setContentText(bodySpanned)
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setSound(null)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(pendingIntent)
            .setShowWhen(true)
            .setWhen(latestReading.timestamp)
            .build()

        cachedLockscreenNotification = notification
        nm.notify(NOTIFICATION_ID_LOCKSCREEN, notification)
    }

    @Volatile
    private var cachedLockscreenNotification: android.app.Notification? = null

    fun getOrCreateLockscreenNotification(context: Context): android.app.Notification {
        cachedLockscreenNotification?.let { return it }
        initChannels(context)

        val appIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_GOTO_FOCUS, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_LOCKSCREEN,
            appIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val isRu = try {
            val prefs = context.getSharedPreferences("tirup_user_settings", Context.MODE_PRIVATE)
            val lang = prefs.getString("key_language", null) ?: prefs.getString("language", null)
            if (lang != null) lang.equals("RU", ignoreCase = true)
            else java.util.Locale.getDefault().language.lowercase() in listOf("ru", "be", "kk", "uk")
        } catch (_: Exception) { true }

        val fallback = NotificationCompat.Builder(context, CHANNEL_LOCKSCREEN)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("TIRUp")
            .setContentText(if (isRu) "Мониторинг глюкозы" else "Glucose monitoring")
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setSound(null)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(pendingIntent)
            .build()
        cachedLockscreenNotification = fallback
        return fallback
    }

    fun dismissLockscreenNotification(context: Context) {
        cachedLockscreenNotification = null
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(NOTIFICATION_ID_LOCKSCREEN)
    }

    /**
     * Determines whether current device time is within the user's sleep window.
     */
    fun isNightNow(settings: UserSettings): Boolean {
        val currentHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val startHour = settings.nightStartHour
        val endHour = settings.nightEndHour
        return if (startHour < endHour) {
            currentHour in startHour until endHour
        } else {
            currentHour >= startHour || currentHour < endHour
        }
    }

    /**
     * Resolves the alert volume percent according to daytime / nighttime sleep schedule.
     */
    fun getEffectiveAlertVolume(settings: UserSettings): Int {
        return if (isNightNow(settings)) {
            settings.alertSettings.nightAlertVolumePercent
        } else {
            settings.alertSettings.alertVolumePercent
        }
    }

    /**
     * Day/night schedule for Signal Loss (Tier 4):
     * Night (attempt to wake up user): 6x5m, 6x10m, 6x20m, then 30m until morning.
     * Day: 3x5m, 3x20m, then 60m until night.
     */
    fun getNextSignalLossIntervalMs(alertCount: Int, isNight: Boolean): Long {
        return if (isNight) {
            when {
                alertCount < 6 -> 5 * 60 * 1000L      // 1-6: 5 min
                alertCount < 12 -> 10 * 60 * 1000L    // 7-12: 10 min
                alertCount < 18 -> 20 * 60 * 1000L    // 13-18: 20 min
                else -> 30 * 60 * 1000L               // 19+: 30 min until morning
            }
        } else {
            when {
                alertCount < 3 -> 5 * 60 * 1000L      // 1-3: 5 min
                alertCount < 6 -> 20 * 60 * 1000L     // 4-6: 20 min
                else -> 60 * 60 * 1000L               // 7+: 60 min until night
            }
        }
    }

    fun scheduleNextStalenessCheck(context: Context, readingTimestamp: Long) {
        val now = System.currentTimeMillis()
        val stalenessExpiryMs = readingTimestamp + 5 * 60 * 1000L + 2000L
        val triggerAtMs = if (now < stalenessExpiryMs) stalenessExpiryMs else now + 60_000L
        scheduleNextSignalLossCheck(context, triggerAtMs)
    }

    fun scheduleNextSignalLossCheck(context: Context, triggerAtMs: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(context, AlertActionReceiver::class.java).apply {
            action = AlertActionReceiver.ACTION_CHECK_SIGNAL_LOSS
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            2005,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
                } else {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            } else {
                alarmManager.setExact(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            }
            Log.i(TAG, "Scheduled next signal loss check at $triggerAtMs (in ${(triggerAtMs - System.currentTimeMillis()) / 1000}s)")
        } catch (e: Exception) {
            try {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            } catch (e2: Exception) {
                Log.w(TAG, "Failed to schedule signal loss alarm: ${e2.message}")
            }
        }
    }

    fun cancelSignalLossCheck(context: Context) {
        try {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, AlertActionReceiver::class.java).apply {
                action = AlertActionReceiver.ACTION_CHECK_SIGNAL_LOSS
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                2005,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pendingIntent != null) {
                alarmManager.cancel(pendingIntent)
                pendingIntent.cancel()
            }
        } catch (_: Exception) {}
    }

    suspend fun refreshLockscreenNotificationAndWidgets(
        context: Context,
        settings: UserSettings,
        explicitLatest: GlucoseReading? = null
    ) {
        val app = context.applicationContext as? com.tirup.app.TirupApplication ?: return
        val latest = explicitLatest ?: app.glucoseRepository.getLatestReading().firstOrNull() ?: return

        if (settings.isLockscreenNotificationEnabled) {
            val calendar = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val todayEntities = app.database.glucoseReadingDao().getReadingsBetweenSync(
                calendar.timeInMillis,
                System.currentTimeMillis() + 60_000L
            )
            val todayDomain = todayEntities.map { it.toDomain() }
            val streak = try { app.glucoseRepository.getStreakDays().firstOrNull() ?: 0 } catch (_: Exception) { 0 }
            updateLockscreenNotification(
                context = context,
                latestReading = latest,
                todayReadings = todayDomain,
                settings = settings,
                streakDays = streak
            )
        }
        com.tirup.app.presentation.widget.TirupWidgetUpdater.updateAllWidgets(context)
    }

    suspend fun checkSignalLossDirectly(context: Context) {
        try {
            val app = context.applicationContext as? com.tirup.app.TirupApplication ?: return
            val settings = app.settingsRepository.getSettings().first()

            // 1. Proactively attempt to recover fresh data from available active sources before declaring staleness
            try {
                if (settings.xdripLanSettings.isEnabled && settings.xdripLanSettings.isConfigured) {
                    com.tirup.app.data.network.XdripLanManager.pollNow()
                } else {
                    com.tirup.app.data.receiver.DexdripBroadcastReceiver.syncFromLocalXdrip(context, force = true)
                }
            } catch (eSync: Exception) {
                Log.w(TAG, "Proactive sync in checkSignalLossDirectly failed: ${eSync.message}")
            }

            val latestEntity = app.database.glucoseReadingDao().getRecentReadingsSync(1).firstOrNull() ?: return
            checkSignalLoss(
                context = context,
                latestTimestamp = latestEntity.timestamp,
                alerts = settings.alertSettings,
                settings = settings
            )

            // Also check device battery level
            checkDeviceBattery(context, settings)

            // Refresh persistent notification & widgets with latest state and streak
            refreshLockscreenNotificationAndWidgets(context, settings, latestEntity.toDomain())
        } catch (e: Exception) {
            Log.e(TAG, "Error in checkSignalLossDirectly: ${e.message}", e)
        }
    }

    fun checkSignalLoss(
        context: Context,
        latestTimestamp: Long,
        alerts: com.tirup.app.domain.model.AlertSettings,
        settings: UserSettings
    ): Boolean {
        val now = System.currentTimeMillis()
        val elapsedSinceLatest = now - latestTimestamp
        val thresholdMs = alerts.signalLossMinutes * 60 * 1000L

        if (elapsedSinceLatest > thresholdMs) {
            val isMasterActive = alerts.isAlertsMasterEnabled && now >= alerts.alertsMuteUntilTimestamp
            if (alerts.isSignalLossEnabled && isMasterActive) {
                val isNight = isNightNow(settings)
                val count = signalLossAlertCount.get()
                val requiredIntervalMs = if (count == 0) {
                    0L
                } else {
                    getNextSignalLossIntervalMs(count, isNight)
                }

                if (now >= snoozedSignalLossUntilMs.get() && now - lastSignalLossAlertTimestamp.get() >= requiredIntervalMs) {
                    signalLossAlertCount.incrementAndGet()
                    lastSignalLossAlertTimestamp.set(now)
                    val elapsedMin = (elapsedSinceLatest / 60000L).toInt()
                    val isRu = settings.language.equals("RU", ignoreCase = true)
                    val title = if (isRu) "📡 Потеря связи с сенсором ($elapsedMin мин)" else "📡 Sensor Signal Lost ($elapsedMin min)"
                    val text = if (isRu) "Нет данных от сенсора более $elapsedMin мин. Проверьте Bluetooth и трансмиттер."
                    else "No CGM readings for $elapsedMin min. Check Bluetooth and transmitter."
                    sendNotification(
                        context = context,
                        channelId = CHANNEL_SIGNAL_LOSS,
                        notificationId = NOTIFICATION_ID_SIGNAL_LOSS,
                        title = title,
                        text = text,
                        tier = AlertTier.SIGNAL_LOSS,
                        vibrate = alerts.isSignalLossVibrate,
                        flash = alerts.isSignalLossFlash,
                        volumePercent = getEffectiveAlertVolume(settings)
                    )
                }

                // Schedule next check based on day/night interval
                val nextIntervalMs = getNextSignalLossIntervalMs(signalLossAlertCount.get(), isNightNow(settings))
                scheduleNextSignalLossCheck(context, now + nextIntervalMs)
            } else {
                // Keep periodic check alive every minute to update elapsed minutes in lockscreen notification & widgets
                scheduleNextSignalLossCheck(context, now + 60_000L)
            }
            return true
        } else {
            // Signal is active! Reset backoff count and dismiss notification
            if (signalLossAlertCount.get() > 0 || lastSignalLossAlertTimestamp.get() > 0L) {
                signalLossAlertCount.set(0)
                lastSignalLossAlertTimestamp.set(0L)
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.cancel(NOTIFICATION_ID_SIGNAL_LOSS)
            }
            // If fresh (<5 min), next check MUST be at staleness threshold (5 min + 2 sec)
            // so that lockscreen notification and widgets immediately turn gray/strikethrough at minute 5!
            val stalenessExpiryMs = latestTimestamp + 5 * 60 * 1000L + 2000L
            val signalLossExpiryMs = latestTimestamp + thresholdMs + 1000L
            val nextCheckMs = if (now < stalenessExpiryMs) {
                stalenessExpiryMs
            } else {
                minOf(now + 60_000L, signalLossExpiryMs)
            }
            scheduleNextSignalLossCheck(context, nextCheckMs)
            return false
        }
    }
}
