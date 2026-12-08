package com.tirup.app.presentation.aod

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.BatteryManager
import android.os.Build
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import com.tirup.app.R
import com.tirup.app.domain.model.AodDisplayMode
import com.tirup.app.domain.model.GlucoseUnit
import com.tirup.app.presentation.theme.ColorHigh
import com.tirup.app.presentation.theme.ColorLow
import com.tirup.app.presentation.theme.ColorTarget
import com.tirup.app.presentation.theme.ColorTight
import com.tirup.app.presentation.theme.ColorVeryHigh
import com.tirup.app.presentation.theme.ColorVeryLow
import com.tirup.app.presentation.theme.getGlucoseColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlin.random.Random

@Composable
fun AodScreen(
    settingsFlow: kotlinx.coroutines.flow.Flow<com.tirup.app.domain.model.UserSettings>,
    latestReadingFlow: kotlinx.coroutines.flow.Flow<com.tirup.app.domain.model.GlucoseReading?>,
    recentReadingsFlow: kotlinx.coroutines.flow.Flow<List<com.tirup.app.domain.model.GlucoseReading>>,
    onSetWindowBrightness: (Float) -> Unit,
    onSaveBrightness: (Float) -> Unit = {},
    onUpdateAodSettings: (com.tirup.app.domain.model.AodSettings) -> Unit = {},
    onExit: () -> Unit
) {
    val context = LocalContext.current
    val settings by settingsFlow.collectAsState(initial = com.tirup.app.domain.model.UserSettings())
    val reading by latestReadingFlow.collectAsState(initial = null)
    val recentReadings by recentReadingsFlow.collectAsState(initial = emptyList())
    val aod = settings.aodSettings
    val unit = settings.unit
    val ranges = settings.targetRanges
    val isRu = settings.language.equals("RU", ignoreCase = true)
    var showQuickSettings by remember { mutableStateOf(false) }

    // Battery monitoring for AoD top bar
    var batteryPct by remember { mutableIntStateOf(100) }
    var isCharging by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                intent?.let {
                    val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    val status = it.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                    if (level >= 0 && scale > 0) {
                        batteryPct = (level * 100 / scale.toFloat()).roundToInt()
                    }
                    isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                            status == BatteryManager.BATTERY_STATUS_FULL
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val stickyIntent = context.registerReceiver(receiver, filter)
        stickyIntent?.let {
            val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val status = it.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            if (level >= 0 && scale > 0) {
                batteryPct = (level * 100 / scale.toFloat()).roundToInt()
            }
            isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
        }
        onDispose {
            try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
        }
    }

    val sorted = remember(recentReadings) { recentReadings.sortedBy { it.timestamp } }
    val delta5Min = remember(reading, sorted) {
        if (reading == null || sorted.size < 2) null
        else {
            val targetTime = reading!!.timestamp - 5 * 60_000L
            val candidate = sorted
                .filter { it.timestamp in (targetTime - 120_000L)..(targetTime + 120_000L) && it.timestamp != reading!!.timestamp }
                .minByOrNull { kotlin.math.abs(it.timestamp - targetTime) }
            val reference = candidate ?: sorted.filter { it.timestamp < reading!!.timestamp }.maxByOrNull { it.timestamp }
            if (reference != null) {
                reading!!.valueMmol - reference.valueMmol
            } else null
        }
    }

    // Flashlight state (Double-tap initiates 5s smooth increase; Single tap pauses/resumes)
    var isFlashlightActive by rememberSaveable { mutableStateOf(false) }
    var isFlashlightPaused by rememberSaveable { mutableStateOf(false) }
    var flashlightProgress by rememberSaveable { mutableFloatStateOf(0f) }

    // Rear camera hardware torch state
    val cameraManager = remember(context) {
        context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    }
    val cameraId = remember(cameraManager) {
        try {
            cameraManager?.cameraIdList?.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: cameraManager?.cameraIdList?.firstOrNull()
        } catch (_: Exception) {
            null
        }
    }

    var isRearTorchActive by rememberSaveable { mutableStateOf(false) }
    var rearTorchBrightness by rememberSaveable { mutableFloatStateOf(0.30f) }
    var isTorchBrightnessOverlayVisible by remember { mutableStateOf(false) }
    var torchBrightnessOverlayTrigger by remember { mutableLongStateOf(0L) }

    val maxTorchStrength = remember(cameraManager, cameraId) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && cameraId != null && cameraManager != null) {
            try {
                val chars = cameraManager.getCameraCharacteristics(cameraId)
                chars.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
            } catch (_: Exception) {
                1
            }
        } else {
            1
        }
    }

    fun applyTorchBrightness(brightness: Float) {
        try {
            if (cameraId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && maxTorchStrength > 1) {
                    val level = (brightness * maxTorchStrength).roundToInt().coerceIn(1, maxTorchStrength)
                    cameraManager?.turnOnTorchWithStrengthLevel(cameraId, level)
                } else {
                    cameraManager?.setTorchMode(cameraId, true)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun toggleRearTorch(enable: Boolean) {
        try {
            if (cameraId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                if (enable) {
                    applyTorchBrightness(rearTorchBrightness)
                } else {
                    cameraManager?.setTorchMode(cameraId, false)
                }
                isRearTorchActive = enable
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            try {
                if (isRearTorchActive && cameraId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    cameraManager?.setTorchMode(cameraId, false)
                }
            } catch (_: Exception) {}
        }
    }

    // Screen flashlight countdown (100 seconds auto-close, reset on any tap)
    var flashlightCountdownSec by rememberSaveable { mutableIntStateOf(100) }
    // Rear hardware torch countdown (100 seconds auto-off safety timer, reset on brightness drag)
    var rearTorchCountdownSec by rememberSaveable { mutableIntStateOf(100) }
    // Rear torch button visible for 3 seconds on tap during screen flashlight
    var isRearTorchButtonVisible by remember { mutableStateOf(false) }
    var rearTorchButtonCountdown by remember { mutableIntStateOf(3) }

    LaunchedEffect(isFlashlightActive, isFlashlightPaused) {
        if (isFlashlightActive && !isFlashlightPaused) {
            val stepDelay = 50L
            val stepIncrement = 50f / 5_000f
            while (isFlashlightActive && !isFlashlightPaused && flashlightProgress < 1.0f) {
                delay(stepDelay)
                flashlightProgress = (flashlightProgress + stepIncrement).coerceAtMost(1.0f)
            }
        }
    }

    LaunchedEffect(isFlashlightActive, isRearTorchActive) {
        if (isFlashlightActive && !isRearTorchActive) {
            flashlightCountdownSec = 100
            while (isFlashlightActive && !isRearTorchActive && flashlightCountdownSec > 0) {
                delay(1000L)
                flashlightCountdownSec--
            }
            if (flashlightCountdownSec <= 0 && isFlashlightActive) {
                isFlashlightActive = false
                isFlashlightPaused = false
                flashlightProgress = 0f
                isRearTorchButtonVisible = false
            }
        }
    }

    LaunchedEffect(isRearTorchActive) {
        if (isRearTorchActive) {
            rearTorchCountdownSec = 100
            while (isRearTorchActive && rearTorchCountdownSec > 0) {
                delay(1000L)
                rearTorchCountdownSec--
            }
            if (rearTorchCountdownSec <= 0 && isRearTorchActive) {
                toggleRearTorch(false)
                isFlashlightActive = false
                isFlashlightPaused = false
                flashlightProgress = 0f
                isRearTorchButtonVisible = false
            }
        }
    }

    LaunchedEffect(isRearTorchButtonVisible, rearTorchButtonCountdown) {
        if (isRearTorchButtonVisible && rearTorchButtonCountdown > 0) {
            delay(1000L)
            rearTorchButtonCountdown--
            if (rearTorchButtonCountdown <= 0) {
                isRearTorchButtonVisible = false
            }
        }
    }

    LaunchedEffect(torchBrightnessOverlayTrigger) {
        if (torchBrightnessOverlayTrigger > 0L) {
            delay(1200L)
            isTorchBrightnessOverlayVisible = false
        }
    }

    // Brightness adjustment state & HUD
    var currentBrightness by remember { mutableFloatStateOf(aod.customBrightness.coerceIn(0.005f, 1.0f)) }
    var isBrightnessOverlayVisible by remember { mutableStateOf(false) }
    var brightnessOverlayTrigger by remember { mutableLongStateOf(0L) }

    LaunchedEffect(aod.customBrightness) {
        if (!isBrightnessOverlayVisible) {
            currentBrightness = aod.customBrightness.coerceIn(0.005f, 1.0f)
        }
    }

    LaunchedEffect(brightnessOverlayTrigger) {
        if (brightnessOverlayTrigger > 0L) {
            delay(1500L)
            isBrightnessOverlayVisible = false
        }
    }

    // Pulse awake timer state for PULSE_ON_UPDATE mode
    var isAwake by remember { mutableStateOf(aod.displayMode == AodDisplayMode.ALWAYS_ON) }
    var lastAwakeTriggerTimestamp by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Anti-Burn-In pixel jitter offsets (-28dp .. +28dp)
    var jitterOffsetX by remember { mutableIntStateOf(0) }
    var jitterOffsetY by remember { mutableIntStateOf(0) }

    fun shiftAntiBurnIn() {
        jitterOffsetX = Random.nextInt(-28, 29)
        jitterOffsetY = Random.nextInt(-36, 37)
    }

    // Auto-hide bottom hint after 10 seconds of inactivity to protect AMOLED display
    var isHintVisible by remember { mutableStateOf(true) }
    LaunchedEffect(lastAwakeTriggerTimestamp) {
        isHintVisible = true
        delay(10_000L)
        isHintVisible = false
    }

    // React to new incoming glucose readings: wake screen and jitter position
    LaunchedEffect(reading?.timestamp) {
        if (reading != null) {
            shiftAntiBurnIn()
            lastAwakeTriggerTimestamp = System.currentTimeMillis()
            isAwake = true
        }
    }

    // Pulse timer countdown: screen sleeps after pulseDurationSeconds in PULSE_ON_UPDATE mode
    LaunchedEffect(lastAwakeTriggerTimestamp, aod.displayMode, isFlashlightActive, isRearTorchActive, showQuickSettings) {
        if (showQuickSettings) {
            isAwake = true
            onSetWindowBrightness(currentBrightness.coerceAtLeast(0.15f))
        } else if (aod.displayMode == AodDisplayMode.PULSE_ON_UPDATE && !isFlashlightActive && !isRearTorchActive) {
            val durationMs = aod.pulseDurationSeconds.coerceAtLeast(3) * 1000L
            delay(durationMs)
            isAwake = false
            onSetWindowBrightness(0.001f) // Ultra-dim sleeping window
        } else if (aod.displayMode == AodDisplayMode.ALWAYS_ON && !isFlashlightActive && !isRearTorchActive) {
            isAwake = true
            onSetWindowBrightness(currentBrightness)
        }
    }

    // Periodic Anti-Burn-In repositioning every 60 seconds
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            shiftAntiBurnIn()
        }
    }

    // Sync window brightness with flashlight progression, rear torch, or AoD brightness
    LaunchedEffect(flashlightProgress, isFlashlightActive, isRearTorchActive, rearTorchBrightness, currentBrightness, isAwake, aod.displayMode) {
        if (isRearTorchActive) {
            onSetWindowBrightness(rearTorchBrightness.coerceIn(0.01f, 1.0f))
        } else if (isFlashlightActive) {
            val b = 0.05f + (0.95f * flashlightProgress)
            onSetWindowBrightness(b)
        } else {
            if (isAwake || aod.displayMode == AodDisplayMode.ALWAYS_ON) {
                onSetWindowBrightness(currentBrightness)
            } else {
                onSetWindowBrightness(0.001f)
            }
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            // Gesture detector: tap to wake / pause flashlight / toggle rear torch
            .pointerInput(aod.displayMode, isFlashlightActive, isRearTorchActive) {
                detectTapGestures(
                    onTap = {
                        if (isRearTorchActive) {
                            toggleRearTorch(false)
                        } else if (isFlashlightActive) {
                            // Single tap during flashlight: reset 100s timer & reveal rear torch button for 3s
                            flashlightCountdownSec = 100
                            isRearTorchButtonVisible = true
                            rearTorchButtonCountdown = 3
                            isFlashlightPaused = !isFlashlightPaused
                        } else {
                            // Single tap wakes screen in PULSE_ON_UPDATE
                            lastAwakeTriggerTimestamp = System.currentTimeMillis()
                            isAwake = true
                            onSetWindowBrightness(currentBrightness)
                        }
                    },
                    onDoubleTap = {
                        if (isRearTorchActive) {
                            toggleRearTorch(false)
                        } else if (!isFlashlightActive) {
                            isFlashlightActive = true
                            isFlashlightPaused = false
                            flashlightProgress = 0.05f
                            flashlightCountdownSec = 100
                            isRearTorchButtonVisible = false
                        } else {
                            isFlashlightActive = false
                            isFlashlightPaused = false
                            flashlightProgress = 0f
                            isRearTorchButtonVisible = false
                        }
                    }
                )
            }
            // Vertical drag for brightness, horizontal swipe for exit
            .pointerInput(isFlashlightActive, isRearTorchActive) {
                var totalDragX = 0f
                var totalDragY = 0f
                var isVerticalDrag = false
                detectDragGestures(
                    onDragStart = {
                        totalDragX = 0f
                        totalDragY = 0f
                        isVerticalDrag = false
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        totalDragX += dragAmount.x
                        totalDragY += dragAmount.y

                        if (isRearTorchActive) {
                            rearTorchBrightness = (rearTorchBrightness - (dragAmount.y / 350f)).coerceIn(0.01f, 1.0f)
                            applyTorchBrightness(rearTorchBrightness)
                            rearTorchCountdownSec = 100
                            isTorchBrightnessOverlayVisible = true
                            torchBrightnessOverlayTrigger = System.currentTimeMillis()
                        } else if (!isFlashlightActive) {
                            if (isVerticalDrag || (abs(totalDragY) > 8f && abs(totalDragY) > abs(totalDragX) * 1.1f)) {
                                isVerticalDrag = true
                                currentBrightness = (currentBrightness - (dragAmount.y / 450f)).coerceIn(0.005f, 1.0f)
                                onSetWindowBrightness(currentBrightness)
                                isBrightnessOverlayVisible = true
                                brightnessOverlayTrigger = System.currentTimeMillis()
                            }
                        }
                    },
                    onDragEnd = {
                        if (isRearTorchActive) {
                            torchBrightnessOverlayTrigger = System.currentTimeMillis()
                        } else if (abs(totalDragX) > 80f && abs(totalDragX) > abs(totalDragY) * 1.5f) {
                            if (isRearTorchActive) toggleRearTorch(false)
                            onExit()
                        } else if (isVerticalDrag) {
                            onSaveBrightness(currentBrightness)
                            brightnessOverlayTrigger = System.currentTimeMillis()
                        }
                    },
                    onDragCancel = {
                        if (isRearTorchActive) {
                            torchBrightnessOverlayTrigger = System.currentTimeMillis()
                        } else if (isVerticalDrag) {
                            onSaveBrightness(currentBrightness)
                            brightnessOverlayTrigger = System.currentTimeMillis()
                        }
                    }
                )
            }
    ) {
        val isLandscape = maxWidth > maxHeight
        val topPadding = if (isLandscape) 14.dp else 36.dp
        val bottomPadding = if (isLandscape) 6.dp else 28.dp
        val glucoseFontSize = if (isLandscape) (maxHeight.value * 0.52f).coerceIn(170f, 220f).sp else 140.sp
        val arrowFontSize = glucoseFontSize

        // -------------------------------------------------------------
        // 1. Flashlight Overlay: Smooth warm white ramp with interactive slider & pause
        // -------------------------------------------------------------
        if ((isFlashlightActive || flashlightProgress > 0.001f) && !isRearTorchActive) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFFFFBEB).copy(alpha = flashlightProgress))
            ) {
                val overlayTextColor = if (flashlightProgress < 0.45f) Color(0xFFF8FAFC) else Color(0xFF1E293B)
                val pct = (flashlightProgress * 100).roundToInt()

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(bottom = bottomPadding + 16.dp, start = 20.dp, end = 20.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isFlashlightPaused) {
                                stringResource(R.string.aod_flashlight_paused_with_timer, pct, flashlightCountdownSec)
                            } else {
                                stringResource(R.string.aod_flashlight_ramping_with_timer, pct, flashlightCountdownSec)
                            },
                            color = overlayTextColor,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        IconButton(
                            onClick = {
                                isFlashlightActive = false
                                isFlashlightPaused = false
                                flashlightProgress = 0f
                                isRearTorchButtonVisible = false
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Off",
                                tint = overlayTextColor
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    androidx.compose.material3.Slider(
                        value = flashlightProgress,
                        onValueChange = { newValue ->
                            flashlightProgress = newValue
                            isFlashlightPaused = true
                            onSetWindowBrightness(0.05f + 0.95f * newValue)
                        },
                        valueRange = 0.05f..1.0f,
                        colors = androidx.compose.material3.SliderDefaults.colors(
                            thumbColor = Color(0xFFF59E0B),
                            activeTrackColor = Color(0xFFF59E0B),
                            inactiveTrackColor = overlayTextColor.copy(alpha = 0.25f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Rear Hardware Torch Quick-Switch Button (Visible for 3s after tap at fingerprint area)
                AnimatedVisibility(
                    visible = isRearTorchButtonVisible,
                    enter = fadeIn(tween(150)),
                    exit = fadeOut(tween(250)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = if (isLandscape) 64.dp else 100.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xEE0F172A),
                        border = BorderStroke(2.dp, Color(0xFFF59E0B)),
                        shadowElevation = 8.dp,
                        modifier = Modifier
                            .size(72.dp)
                            .clickable {
                                isFlashlightActive = false
                                isFlashlightPaused = false
                                flashlightProgress = 0f
                                isRearTorchButtonVisible = false
                                rearTorchBrightness = 0.30f
                                toggleRearTorch(true)
                            }
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FlashlightOn,
                                    contentDescription = stringResource(R.string.aod_rear_torch),
                                    tint = Color(0xFFF59E0B),
                                    modifier = Modifier.size(30.dp)
                                )
                                Text(
                                    text = "${rearTorchButtonCountdown}s",
                                    color = Color(0xFFFCD34D),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // 1b. Rear Hardware Torch Active Mode (Black screen with illuminated icon at 30%, drag 1-100%)
        // -------------------------------------------------------------
        if (isRearTorchActive) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                // Torch brightness HUD
                AnimatedVisibility(
                    visible = isTorchBrightnessOverlayVisible,
                    enter = fadeIn(tween(150)),
                    exit = fadeOut(tween(300)),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = if (isLandscape) 36.dp else 68.dp)
                ) {
                    Surface(
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                        color = Color(0xEE1E293B),
                        border = BorderStroke(1.dp, Color(0xFF475569)),
                        modifier = Modifier.padding(horizontal = 16.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(text = "🔦", fontSize = 18.sp)
                            Text(
                                text = stringResource(R.string.aod_torch_brightness_hud, (rearTorchBrightness * 100).roundToInt()),
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                // Rear torch illuminated icon in fingerprint scanner area (bottom center) with 100s burning-down ring
                val torchRingProgress by animateFloatAsState(
                    targetValue = (rearTorchCountdownSec / 100f).coerceIn(0f, 1f),
                    animationSpec = tween(durationMillis = 950, easing = LinearEasing),
                    label = "rear_torch_ring"
                )
                val ringAlpha = rearTorchBrightness.coerceIn(0.3f, 1.0f)

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = if (isLandscape) 20.dp else 72.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier.size(82.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
                            val strokePx = 3.dp.toPx()
                            val inset = strokePx / 2f
                            val arcSize = androidx.compose.ui.geometry.Size(size.width - strokePx, size.height - strokePx)
                            val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
                            // Dim background track ring
                            drawArc(
                                color = Color(0xFF334155).copy(alpha = ringAlpha * 0.45f),
                                startAngle = 0f,
                                sweepAngle = 360f,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(width = strokePx)
                            )
                            // Burning-down yellow countdown arc
                            if (torchRingProgress > 0.001f) {
                                drawArc(
                                    color = Color(0xFFF59E0B).copy(alpha = ringAlpha),
                                    startAngle = -90f,
                                    sweepAngle = 360f * torchRingProgress,
                                    useCenter = false,
                                    topLeft = topLeft,
                                    size = arcSize,
                                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                                        width = strokePx,
                                        cap = androidx.compose.ui.graphics.StrokeCap.Round
                                    )
                                )
                            }
                        }

                        Surface(
                            shape = CircleShape,
                            color = Color(0xFF1E293B).copy(alpha = rearTorchBrightness.coerceIn(0.15f, 0.95f)),
                            modifier = Modifier
                                .size(72.dp)
                                .clickable {
                                    toggleRearTorch(false)
                                }
                        ) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FlashlightOn,
                                    contentDescription = stringResource(R.string.aod_rear_torch),
                                    tint = Color(0xFFF59E0B).copy(alpha = ringAlpha),
                                    modifier = Modifier.size(36.dp)
                                )
                            }
                        }
                    }
                    Text(
                        text = "▲▼ 1–100% • ${rearTorchCountdownSec}${if (isRu) "с" else "s"}",
                        color = Color(0xFF888888).copy(alpha = rearTorchBrightness.coerceIn(0.2f, 0.8f)),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // -------------------------------------------------------------
        // 2. Brightness HUD overlay during vertical drag (Placed at TopCenter above glucose)
        // -------------------------------------------------------------
        AnimatedVisibility(
            visible = isBrightnessOverlayVisible && !isFlashlightActive && !isRearTorchActive,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(300)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = if (isLandscape) 36.dp else 68.dp)
        ) {
            Surface(
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                color = Color(0xEE1E293B),
                border = BorderStroke(1.dp, Color(0xFF475569)),
                modifier = Modifier.padding(horizontal = 16.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(text = "🔆", fontSize = 18.sp)
                    Text(
                        text = stringResource(R.string.aod_brightness_hud, (currentBrightness * 100).roundToInt()),
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // -------------------------------------------------------------
        // 3. AOD Glucose Display Content (Visible when isAwake or ALWAYS_ON)
        // -------------------------------------------------------------
        AnimatedVisibility(
            visible = (isAwake || aod.displayMode == AodDisplayMode.ALWAYS_ON) && !isFlashlightActive && !isRearTorchActive,
            enter = fadeIn(tween(400)),
            exit = fadeOut(tween(400)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {

                // Top Bar: Exit button, Current Clock & Battery with Anti-Burn-In Jitter
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .offset { IntOffset((jitterOffsetX / 2).dp.roundToPx(), (jitterOffsetY / 2).dp.roundToPx()) }
                        .padding(top = topPadding, start = 24.dp, end = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
                    val currentTimeStr = timeFormat.format(Date())

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = currentTimeStr,
                            color = Color(0xFF888888),
                            fontSize = if (isLandscape) 22.sp else 16.sp,
                            fontWeight = FontWeight.Medium
                        )

                        // Battery badge:
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            val batteryColor = when {
                                batteryPct <= 15 -> ColorVeryLow
                                batteryPct <= 25 -> ColorHigh
                                else -> Color(0xFF888888)
                            }
                            Text(
                                text = if (isCharging) "⚡" else "🔋",
                                fontSize = if (isLandscape) 16.sp else 13.sp
                            )
                            Text(
                                text = "$batteryPct%",
                                color = batteryColor,
                                fontSize = if (isLandscape) 16.sp else 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        IconButton(
                            onClick = { showQuickSettings = true },
                            modifier = Modifier.size(if (isLandscape) 40.dp else 36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = if (isRu) "Настройки ночника" else "Nightstand settings",
                                tint = Color(0xFF666666)
                            )
                        }

                        IconButton(
                            onClick = {
                                if (isRearTorchActive) toggleRearTorch(false)
                                onExit()
                            },
                            modifier = Modifier.size(if (isLandscape) 40.dp else 36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Exit AOD",
                                tint = Color(0xFF666666)
                            )
                        }
                    }
                }

                // Center Jitter Area (Anti-Burn-In) with Huge Glucose & Trend
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset { IntOffset(jitterOffsetX.dp.roundToPx(), jitterOffsetY.dp.roundToPx()) }
                        .padding(horizontal = if (isLandscape) 8.dp else 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    val r = reading
                    val glucoseValMmol = r?.valueMmol ?: 0.0

                    val isStale = (r != null && r.timestamp > 0L && (System.currentTimeMillis() - r.timestamp) > 20 * 60_000L)
                    // Color mapping: 6-tier clinical palette
                    val glucoseColor = if (r == null || glucoseValMmol <= 0.0) {
                        Color(0xFF666666)
                    } else if (isStale) {
                        Color(0xFF888888)
                    } else {
                        getGlucoseColor(glucoseValMmol, ranges)
                    }

                    val glucoseText = if (r != null && r.valueMmol > 0.0) {
                        if (unit == GlucoseUnit.MMOL_L) String.format(Locale.US, "%.1f", r.valueMmol)
                        else String.format(Locale.US, "%.0f", r.getValue(GlucoseUnit.MG_DL))
                    } else "--"

                    val arrow = if (r != null && r.valueMmol > 0.0) (r.trendArrow ?: "") else ""

                    // Giant Glucose Number (dominating width/height in landscape)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = glucoseText,
                            fontSize = glucoseFontSize,
                            fontWeight = FontWeight.Black,
                            fontFamily = FontFamily.SansSerif,
                            color = glucoseColor,
                            letterSpacing = (-2).sp,
                            textAlign = TextAlign.Center,
                            style = TextStyle(
                                platformStyle = @Suppress("DEPRECATION") PlatformTextStyle(includeFontPadding = false)
                            )
                        )

                        if (arrow.isNotBlank()) {
                            Text(
                                text = arrow,
                                fontSize = arrowFontSize,
                                fontWeight = FontWeight.Bold,
                                color = glucoseColor.copy(alpha = 0.9f),
                                modifier = Modifier.padding(start = if (isLandscape) 8.dp else 4.dp, bottom = if (isLandscape) 2.dp else 4.dp),
                                style = TextStyle(
                                    platformStyle = @Suppress("DEPRECATION") PlatformTextStyle(includeFontPadding = false)
                                )
                            )
                        }
                    }

                    // Reading Delta & Timestamp Age (Fully Localized, Ultra-Compact for AoD)
                    val ageStr = if (r != null && r.timestamp > 0L) {
                        val ageMins = ((System.currentTimeMillis() - r.timestamp) / 60000L).coerceAtLeast(0L)
                        val minSuffix = if (Locale.getDefault().language.equals("ru", ignoreCase = true)) "мин" else "min"
                        "$ageMins $minSuffix"
                    } else {
                        stringResource(R.string.aod_no_data)
                    }

                    val deltaStr = if (r != null && delta5Min != null && abs(delta5Min) >= 0.1) {
                        val sign = if (delta5Min > 0) "+" else ""
                        if (unit == GlucoseUnit.MMOL_L) "$sign${String.format(Locale.US, "%.1f", delta5Min)}"
                        else "$sign${(delta5Min * 18.0182).toInt()}"
                    } else ""

                    val iobStr = if (r != null && r.iob != null && r.iob > 0.01) {
                        String.format(Locale.US, "💧 %.2f U", r.iob)
                    } else ""

                    val baseParts = listOf(deltaStr, ageStr).filter { it.isNotBlank() }.joinToString(" • ")

                    val annotatedSubline = remember(baseParts, iobStr) {
                        buildAnnotatedString {
                            if (baseParts.isNotBlank()) {
                                append(baseParts)
                            }
                            if (iobStr.isNotBlank()) {
                                if (baseParts.isNotBlank()) {
                                    append(" • ")
                                }
                                withStyle(SpanStyle(color = Color(0xFF38BDF8), fontWeight = FontWeight.SemiBold)) {
                                    append(iobStr)
                                }
                            }
                        }
                    }

                    Text(
                        text = annotatedSubline,
                        color = Color(0xFF888888),
                        fontSize = if (isLandscape) 46.sp else 24.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = if (isLandscape) (-0.5).sp else 0.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        style = TextStyle(
                            platformStyle = @Suppress("DEPRECATION") PlatformTextStyle(includeFontPadding = false)
                        ),
                        modifier = Modifier.offset(y = if (isLandscape) (-22).dp else (-14).dp)
                    )
                }

                // Bottom Hint: Auto-fades out after 10s to prevent burn-in; increased brightness (+35%)
                AnimatedVisibility(
                    visible = isHintVisible,
                    enter = fadeIn(tween(400)),
                    exit = fadeOut(tween(600)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = bottomPadding)
                ) {
                    Text(
                        text = stringResource(R.string.aod_gesture_hint),
                        color = Color(0xFF888888),
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }

            if (showQuickSettings) {
                AodQuickSettingsDialog(
                    aod = aod,
                    currentBrightness = currentBrightness,
                    isRu = isRu,
                    onBrightnessChange = { newVal ->
                        currentBrightness = newVal
                        onSetWindowBrightness(newVal)
                    },
                    onBrightnessChangeFinished = {
                        onSaveBrightness(currentBrightness)
                    },
                    onUpdateAod = onUpdateAodSettings,
                    onDismiss = {
                        showQuickSettings = false
                        lastAwakeTriggerTimestamp = System.currentTimeMillis()
                    }
                )
            }
        }
    }
}

@Composable
private fun AodQuickSettingsDialog(
    aod: com.tirup.app.domain.model.AodSettings,
    currentBrightness: Float,
    isRu: Boolean,
    onBrightnessChange: (Float) -> Unit,
    onBrightnessChangeFinished: () -> Unit,
    onUpdateAod: (com.tirup.app.domain.model.AodSettings) -> Unit,
    onDismiss: () -> Unit
) {
    val accentBlue = Color(0xFF38BDF8)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF111827),
        titleContentColor = Color.White,
        textContentColor = Color(0xFFE2E8F0),
        shape = RoundedCornerShape(20.dp),
        title = {
            Text(
                text = if (isRu) "Настройки ночника (AOD)" else "Nightstand (AOD) Settings",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. Display Mode
                Text(
                    text = if (isRu) "Режим экрана" else "Display mode",
                    fontSize = 12.sp,
                    color = Color(0xFF94A3B8),
                    fontWeight = FontWeight.SemiBold
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AodDisplayMode.entries.forEach { mode ->
                        val selected = aod.displayMode == mode
                        FilterChip(
                            selected = selected,
                            onClick = { onUpdateAod(aod.copy(displayMode = mode)) },
                            label = {
                                Text(
                                    text = if (isRu) mode.labelRu else mode.labelEn,
                                    fontSize = 12.sp
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = accentBlue.copy(alpha = 0.22f),
                                selectedLabelColor = accentBlue,
                                labelColor = Color(0xFFCBD5E1)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // 2. Pulse duration (only for PULSE_ON_UPDATE)
                if (aod.displayMode == AodDisplayMode.PULSE_ON_UPDATE) {
                    Text(
                        text = if (isRu) "Длительность пробуждения" else "Wake pulse duration",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8),
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(5, 10, 15, 30).forEach { sec ->
                            val selected = aod.pulseDurationSeconds == sec
                            FilterChip(
                                selected = selected,
                                onClick = { onUpdateAod(aod.copy(pulseDurationSeconds = sec)) },
                                label = { Text(if (isRu) "${sec}с" else "${sec}s", fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = accentBlue.copy(alpha = 0.22f),
                                    selectedLabelColor = accentBlue,
                                    labelColor = Color(0xFFCBD5E1)
                                ),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // 3. Brightness slider
                val pct = (currentBrightness * 100f).roundToInt().coerceIn(1, 100)
                Text(
                    text = if (isRu) "Яркость экрана: $pct%" else "Screen brightness: $pct%",
                    fontSize = 12.sp,
                    color = Color(0xFF94A3B8),
                    fontWeight = FontWeight.SemiBold
                )
                Slider(
                    value = currentBrightness.coerceIn(0.01f, 1.0f),
                    onValueChange = onBrightnessChange,
                    onValueChangeFinished = onBrightnessChangeFinished,
                    valueRange = 0.01f..1.0f,
                    colors = SliderDefaults.colors(
                        thumbColor = accentBlue,
                        activeTrackColor = accentBlue,
                        inactiveTrackColor = Color(0xFF334155)
                    )
                )

                // 4. Auto-launch on charger
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isRu) "Автозапуск на зарядке" else "Auto-start on charger",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White
                        )
                        Text(
                            text = String.format(
                                Locale.US,
                                "%02d:%02d – %02d:%02d",
                                aod.autoChargeStartHour,
                                aod.autoChargeStartMinute,
                                aod.autoChargeEndHour,
                                aod.autoChargeEndMinute
                            ),
                            fontSize = 11.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                    Switch(
                        checked = aod.autoChargeEnabled,
                        onCheckedChange = { onUpdateAod(aod.copy(autoChargeEnabled = it)) },
                        colors = SwitchDefaults.colors(checkedTrackColor = accentBlue)
                    )
                }

                // 5. Launch on screen off
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isRu) "Запуск при выключении экрана" else "Launch when screen turns off",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = aod.launchOnScreenOff,
                        onCheckedChange = { onUpdateAod(aod.copy(launchOnScreenOff = it)) },
                        colors = SwitchDefaults.colors(checkedTrackColor = accentBlue)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = if (isRu) "Готово" else "Done",
                    color = accentBlue,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    )
}
