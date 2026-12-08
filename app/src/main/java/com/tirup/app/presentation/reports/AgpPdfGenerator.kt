package com.tirup.app.presentation.reports

import android.content.Context
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import com.tirup.app.domain.calculator.AGPPercentilesCalculator
import com.tirup.app.domain.model.GlucoseReading
import com.tirup.app.domain.model.GlucoseStatistics
import com.tirup.app.domain.model.GlucoseUnit
import com.tirup.app.domain.model.UserSettings
import com.tirup.app.domain.model.localizeDiabetesType
import com.tirup.app.domain.model.localizeTherapyType
import com.tirup.app.domain.model.localizeTherapyTypeCompact
import com.tirup.app.presentation.trends.TrendPeriod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AgpPdfGenerator(private val context: Context) {

    suspend fun generateAgpReport(
        readings: List<GlucoseReading>,
        statistics: GlucoseStatistics,
        userSettings: UserSettings,
        selectedPeriod: TrendPeriod = TrendPeriod.PERIOD_14D,
        customDays: Int = 14,
        verificationResult: com.tirup.app.domain.calculator.SensorVerificationResult? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        val document = PdfDocument()
        val isRu = userSettings.language.equals("RU", ignoreCase = true)
        val patient = userSettings.patientProfile

        try {
            // Standard A4 dimensions: 595 x 842 points
            val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
            val page = document.startPage(pageInfo)
            val canvas = page.canvas

            // Paints
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(15, 23, 42) // Slate 900
                textSize = 9.5f
            }
            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(15, 23, 42)
                textSize = 15f
                isFakeBoldText = true
            }
            val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(100, 116, 139) // Slate 500
                textSize = 8.5f
            }
            val headerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(248, 250, 252) // Slate 50
                style = Paint.Style.FILL
            }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(226, 232, 240) // Slate 200
                style = Paint.Style.STROKE
                strokeWidth = 1f
            }

            val margin = 32f
            val contentWidth = 595f - (2 * margin)

            // Date Range
            val minTs = readings.minOfOrNull { it.timestamp } ?: System.currentTimeMillis()
            val maxTs = readings.maxOfOrNull { it.timestamp } ?: System.currentTimeMillis()
            val dateRangeFmt = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault())
            val dateRangeStr = "${dateRangeFmt.format(Date(minTs))} — ${dateRangeFmt.format(Date(maxTs))}"

            val periodName = when (selectedPeriod) {
                TrendPeriod.PERIOD_1D -> if (isRu) "1 день" else "1 Day"
                TrendPeriod.PERIOD_7D -> if (isRu) "7 дней" else "7 Days"
                TrendPeriod.PERIOD_14D -> if (isRu) "14 дней (AGP Стандарт)" else "14 Days (Standard AGP)"
                TrendPeriod.PERIOD_30D -> if (isRu) "30 дней" else "30 Days"
                TrendPeriod.PERIOD_90D -> if (isRu) "90 дней" else "90 Days"
                TrendPeriod.PERIOD_YEAR -> if (isRu) "1 год" else "1 Year"
                TrendPeriod.PERIOD_ALL -> if (isRu) "Всё время" else "All Time"
                TrendPeriod.PERIOD_CUSTOM -> if (isRu) "$customDays дн." else com.tirup.app.domain.util.PluralUtils.formatDays(customDays, false)
            }

            // 1. Header Banner
            val headerHeight = 84f
            val headerRect = RectF(margin, 20f, 595f - margin, 20f + headerHeight)
            canvas.drawRoundRect(headerRect, 8f, 8f, headerBgPaint)
            canvas.drawRoundRect(headerRect, 8f, 8f, borderPaint)

            val headerTitle = if (isRu) "АМБУЛАТОРНЫЙ ГЛИКЕМИЧЕСКИЙ ПРОФИЛЬ (AGP)" else "AMBULATORY GLYCEMIC PROFILE (AGP) REPORT"
            canvas.drawText(headerTitle, margin + 12f, 38f, titlePaint)

            // Patient details line
            val pName = if (patient.fullName.isNotBlank()) patient.fullName else "___________________________________"
            val pAge = if (patient.fullName.isNotBlank() || patient.birthYear != 1990) com.tirup.app.domain.util.PluralUtils.formatYears(patient.calculatedAge, isRu) else "_______"
            val pWeight = if (patient.weightKg.isNotBlank()) (if (isRu) "${patient.weightKg} кг" else "${patient.weightKg} kg") else "_______"
            val pHeight = if (patient.heightCm.isNotBlank()) (if (isRu) "${patient.heightCm} см" else "${patient.heightCm} cm") else "_______"
            val pType = localizeDiabetesType(patient.diabetesType, isRu)
            val pDur = com.tirup.app.domain.util.PluralUtils.formatYears(patient.calculatedDuration, isRu)
            var pTherapy = localizeTherapyType(patient.therapyType, isRu)
            val buildPatientLine = { th: String ->
                if (isRu) {
                    "Пациент: $pName • Возраст: $pAge • Вес: $pWeight • Рост: $pHeight • $pType (стаж $pDur) • $th"
                } else {
                    "Patient: $pName • Age: $pAge • Weight: $pWeight • Height: $pHeight • $pType (duration $pDur) • $th"
                }
            }
            var patientLine = buildPatientLine(pTherapy)
            val maxHeaderLineWidth = (595f - margin) - (margin + 12f) - 12f
            if (subTextPaint.measureText(patientLine) > maxHeaderLineWidth) {
                pTherapy = localizeTherapyTypeCompact(patient.therapyType, isRu)
                patientLine = buildPatientLine(pTherapy)
            }
            canvas.drawText(patientLine, margin + 12f, 55f, subTextPaint)

            val effectiveDays = if (selectedPeriod == TrendPeriod.PERIOD_CUSTOM) customDays else selectedPeriod.days
            val displayDays = if (effectiveDays > 0) minOf(statistics.daysCount, effectiveDays) else statistics.daysCount

            val metaLine = if (isRu) {
                "Период: $periodName ($dateRangeStr) • Активное время CGM: ${String.format(Locale.US, "%.1f%%", statistics.activeTimePercent)} • Дней: $displayDays • Измерений: ${statistics.totalCount}"
            } else {
                "Period: $periodName ($dateRangeStr) • Active CGM Time: ${String.format(Locale.US, "%.1f%%", statistics.activeTimePercent)} • Days: $displayDays • Readings: ${statistics.totalCount}"
            }
            canvas.drawText(metaLine, margin + 12f, 70f, subTextPaint)

            val metaLine2 = if (verificationResult != null && verificationResult.pairedPointsCount >= 1) {
                val sign = if (verificationResult.meanBiasMmol >= 0) "+" else ""
                val isMmolMeta = userSettings.unit == GlucoseUnit.MMOL_L
                val biasStr = if (isMmolMeta) {
                    "$sign${String.format(Locale.US, "%.2f", verificationResult.meanBiasMmol)} ${if (isRu) "ммоль/л" else "mmol/L"}"
                } else {
                    "$sign${kotlin.math.round(verificationResult.meanBiasMmol * 18.0182).toInt()} ${if (isRu) "мг/дл" else "mg/dL"}"
                }
                if (isRu) {
                    "Верификация сенсора (ISO 15197): MARD ${String.format(Locale.US, "%.1f%%", verificationResult.mardPercent)} • Смещение: $biasStr • ISO 15197: ${String.format(Locale.US, "%.1f%%", verificationResult.isoPassPercent)} (${verificationResult.pairedPointsCount} пар)"
                } else {
                    "Sensor Verification (ISO 15197): MARD ${String.format(Locale.US, "%.1f%%", verificationResult.mardPercent)} • Bias: $biasStr • ISO Pass: ${String.format(Locale.US, "%.1f%%", verificationResult.isoPassPercent)} (${verificationResult.pairedPointsCount} pairs)"
                }
            } else {
                if (isRu) {
                    "Сформировано: ${SimpleDateFormat("dd MMMM yyyy HH:mm", Locale("ru")).format(Date())} • Локальное офлайн-приложение TIRUp"
                } else {
                    "Generated: ${SimpleDateFormat("dd MMM yyyy HH:mm", Locale.US).format(Date())} • TIRUp Offline App"
                }
            }
            canvas.drawText(metaLine2, margin + 12f, 84f, subTextPaint)

            // 2. Metrics & Targets Panel
            val panelTop = 110f
            val panelHeight = 208f
            val col1Width = contentWidth * 0.44f
            val col2Left = margin + col1Width + (contentWidth * 0.03f)

            // Left: Time in Ranges
            val tirBox = RectF(margin, panelTop, margin + col1Width, panelTop + panelHeight)
            canvas.drawRoundRect(tirBox, 8f, 8f, headerBgPaint)
            canvas.drawRoundRect(tirBox, 8f, 8f, borderPaint)

            val boxTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(15, 23, 42)
                textSize = 10.5f
                isFakeBoldText = true
            }

            val tirBoxTitle = if (isRu) "ВРЕМЯ В ДИАПАЗОНАХ (TIR / TING)" else "TIME IN RANGES (TIR / TING)"
            canvas.drawText(tirBoxTitle, margin + 12f, panelTop + 18f, boxTitlePaint)

            val isMmol = userSettings.unit == GlucoseUnit.MMOL_L
            val ranges = listOf(
                Pair(if (isMmol) (if (isRu) "Очень высокий (≥14.0 ммоль/л)" else "Very High (≥14.0 mmol/L)") else (if (isRu) "Очень высокий (≥250 мг/дл)" else "Very High (≥250 mg/dL)"), Pair(statistics.tarVeryHighPercent, Color.rgb(239, 68, 68))),
                Pair(if (isMmol) (if (isRu) "Высокий (10.1 - 13.9 ммоль/л)" else "High (10.1 - 13.9 mmol/L)") else (if (isRu) "Высокий (180 - 250 мг/дл)" else "High (180 - 250 mg/dL)"), Pair(statistics.tarHighPercent, Color.rgb(245, 158, 11))),
                Pair(if (isMmol) (if (isRu) "В целевом диапазоне (3.9 - 10.0)" else "Target Range (3.9 - 10.0)") else (if (isRu) "В целевом диапазоне (70 - 180)" else "Target Range (70 - 180)"), Pair(statistics.tirPercent, Color.rgb(16, 185, 129))),
                Pair(if (isMmol) (if (isRu) "В узком диапазоне (3.9 - 7.8)" else "Tight Range (3.9 - 7.8)") else (if (isRu) "В узком диапазоне (70 - 140)" else "Tight Range (70 - 140)"), Pair(statistics.tingPercent, Color.rgb(20, 184, 166))),
                Pair(if (isMmol) (if (isRu) "Низкий (3.0 - 3.8 ммоль/л)" else "Low (3.0 - 3.8 mmol/L)") else (if (isRu) "Низкий (54 - 69 мг/дл)" else "Low (54 - 69 mg/dL)"), Pair(statistics.tbrLowPercent, Color.rgb(245, 158, 11))),
                Pair(if (isMmol) (if (isRu) "Очень низкий (<3.0 ммоль/л)" else "Very Low (<3.0 mmol/L)") else (if (isRu) "Очень низкий (<54 мг/дл)" else "Very Low (<54 mg/dL)"), Pair(statistics.tbrVeryLowPercent, Color.rgb(239, 68, 68)))
            )

            var rowY = panelTop + 36f
            ranges.forEach { (label, data) ->
                val (pct, colorInt) = data
                val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = colorInt
                }
                val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(51, 65, 85)
                    textSize = 8f
                }
                val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(15, 23, 42)
                    textSize = 8.5f
                    isFakeBoldText = true
                }

                canvas.drawText(label, margin + 12f, rowY, labelPaint)
                canvas.drawText("${String.format(Locale.US, "%.1f", pct)}%", margin + col1Width - 36f, rowY, valuePaint)

                // Small progress track
                val barWidth = (col1Width - 24f) * (pct.toFloat() / 100f).coerceIn(0f, 1f)
                canvas.drawRoundRect(RectF(margin + 12f, rowY + 4f, margin + 12f + (col1Width - 24f), rowY + 9f), 2.5f, 2.5f, borderPaint)
                if (barWidth > 0) {
                    canvas.drawRoundRect(RectF(margin + 12f, rowY + 4f, margin + 12f + barWidth, rowY + 9f), 2.5f, 2.5f, barPaint)
                }

                rowY += 27f
            }

            // Right: Core Clinical Metrics
            val metricsBox = RectF(col2Left, panelTop, 595f - margin, panelTop + panelHeight)
            canvas.drawRoundRect(metricsBox, 8f, 8f, headerBgPaint)
            canvas.drawRoundRect(metricsBox, 8f, 8f, borderPaint)

            val metricsTitle = if (isRu) "ОСНОВНЫЕ ПОКАЗАТЕЛИ (ATTD / ADA СТАНДАРТ)" else "CORE CGM METRICS (ATTD / ADA STANDARD)"
            canvas.drawText(metricsTitle, col2Left + 12f, panelTop + 18f, boxTitlePaint)

            val nightStr = if (statistics.nightStability.isStable) {
                if (isRu) "Стабильный (TIR ${String.format(Locale.US, "%.1f", statistics.nightStability.tirPercent)}%)"
                else "Stable (TIR ${String.format(Locale.US, "%.1f", statistics.nightStability.tirPercent)}%)"
            } else {
                if (isRu) "Колебания (TIR ${String.format(Locale.US, "%.1f", statistics.nightStability.tirPercent)}%)"
                else "Fluctuations (TIR ${String.format(Locale.US, "%.1f", statistics.nightStability.tirPercent)}%)"
            }

            val meanStr = if (isMmol) {
                String.format(Locale.US, "%.1f %s (%s %.1f)", statistics.meanMmol, if (isRu) "ммоль/л" else "mmol/L", if (isRu) "Медиана" else "Median", statistics.medianMmol)
            } else {
                String.format(Locale.US, "%d %s (%s %d)", (statistics.meanMmol * 18.0182).toInt(), if (isRu) "мг/дл" else "mg/dL", if (isRu) "Медиана" else "Median", (statistics.medianMmol * 18.0182).toInt())
            }
            val sdStr = if (isMmol) {
                String.format(Locale.US, "%.2f", statistics.sdMmol)
            } else {
                String.format(Locale.US, "%d", (statistics.sdMmol * 18.0182).toInt())
            }

            val minVal = statistics.minMmol
            val maxVal = statistics.maxMmol
            val minMaxStr = if (isMmol) {
                String.format(Locale.US, "%.1f – %.1f", minVal, maxVal)
            } else {
                String.format(Locale.US, "%d – %d", (minVal * 18.0182).toInt(), (maxVal * 18.0182).toInt())
            }

            val latestHba1c = userSettings.latestHba1cRecord
            val hba1cDateFmt = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault())
            val labHba1cVal = if (latestHba1c != null) {
                val dateStr = hba1cDateFmt.format(Date(latestHba1c.timestamp))
                "${String.format(Locale.US, "%.1f%%", latestHba1c.valuePercent)} ($dateStr)"
            } else {
                "—"
            }

            var statY = panelTop + 38f

            //Row 1: Mean & Min/Max
            val meanTitle = if (isRu) "Средний сахар (Mean) • Мин/Макс:" else "Average Glucose (Mean) • Min/Max:"
            val minMaxPrefix = if (isRu) "Мин/Макс" else "Min/Max"
            val meanVal = "$meanStr • $minMaxPrefix: $minMaxStr"
            canvas.drawText(meanTitle, col2Left + 12f, statY, subTextPaint)
            canvas.drawText(meanVal, col2Left + 12f, statY + 12f, textPaint)
            statY += 26f

            // Row 2: CV & SD
            val cvTitle = if (isRu) "Вариабельность глюкозы (%CV):" else "Glucose Variability (%CV):"
            val cvVal = String.format(Locale.US, if (isRu) "%.1f%% (Цель ≤36.0%%) • SD: %s" else "%.1f%% (Target ≤36.0%%) • SD: %s", statistics.cvPercent, sdStr)
            canvas.drawText(cvTitle, col2Left + 12f, statY, subTextPaint)
            canvas.drawText(cvVal, col2Left + 12f, statY + 12f, textPaint)
            statY += 26f

            // Row 3: eA1c & Lab HbA1c (2 columns)
            val ea1cTitle = if (isRu) "Расчётный eA1c (GMI):" else "Estimated A1c (GMI):"
            val ea1cVal = String.format(Locale.US, "%.1f%% (%d mmol/mol)", statistics.gmiPercent, statistics.hba1cMmolMol)
            val labHba1cTitle = if (isRu) "Лаб. HbA1c:" else "Lab HbA1c:"
            canvas.drawText(ea1cTitle, col2Left + 12f, statY, subTextPaint)
            canvas.drawText(ea1cVal, col2Left + 12f, statY + 12f, textPaint)
            canvas.drawText(labHba1cTitle, col2Left + 150f, statY, subTextPaint)
            canvas.drawText(labHba1cVal, col2Left + 150f, statY + 12f, textPaint)
            statY += 26f

            // Row 4: GRI
            val griTitle = if (isRu) "GRI (риск гипо / Klonoff 2022):" else "Glycemia Risk Index (GRI / Hypo Risk):"
            val griVal = String.format(Locale.US, if (isRu) "%.1f (%s, цель ≤40.0)" else "%.1f (%s, target ≤40.0)", statistics.gri, statistics.griLabel)
            canvas.drawText(griTitle, col2Left + 12f, statY, subTextPaint)
            canvas.drawText(griVal, col2Left + 12f, statY + 12f, textPaint)
            statY += 26f

            // Row 5: GVI / PGS
            val gviTitle = if (isRu) "Индексы GVI / PGS:" else "Variability Indexes (GVI/PGS):"
            val gviVal = String.format(Locale.US, "GVI %.2f (≤1.20) • PGS %.1f (≤35.0)", statistics.gvi, statistics.pgs)
            canvas.drawText(gviTitle, col2Left + 12f, statY, subTextPaint)
            canvas.drawText(gviVal, col2Left + 12f, statY + 12f, textPaint)
            statY += 26f

            // Row 6: Night Profile
            val nightTitle = if (isRu) "Ночной профиль (${String.format(Locale.US, "%02d:00", userSettings.nightStartHour)}–${String.format(Locale.US, "%02d:00", userSettings.nightEndHour)}):"
                             else "Night Sleep Profile (${String.format(Locale.US, "%02d:00", userSettings.nightStartHour)}–${String.format(Locale.US, "%02d:00", userSettings.nightEndHour)}):"
            canvas.drawText(nightTitle, col2Left + 12f, statY, subTextPaint)
            canvas.drawText(nightStr, col2Left + 12f, statY + 12f, textPaint)

            // 3. AGP 24-Hour Modal Day Chart with 3-Hour Perpendiculars
            val chartTop = 326f
            val chartHeight = 236f
            val chartBox = RectF(margin, chartTop, 595f - margin, chartTop + chartHeight)
            canvas.drawRoundRect(chartBox, 8f, 8f, headerBgPaint)
            canvas.drawRoundRect(chartBox, 8f, 8f, borderPaint)

            val daysGenitiveUpper = com.tirup.app.domain.util.PluralUtils.formatDaysGenitive(displayDays, isRu).uppercase(Locale.getDefault())
            val agpChartTitle = if (isRu) {
                "СВОДНЫЙ СУТОЧНЫЙ ПРОФИЛЬ AGP (НАЛОЖЕНИЕ $daysGenitiveUpper ЗА 24 ЧАСА)"
            } else {
                "COMPOSITE 24-HOUR AGP MODAL PROFILE ($daysGenitiveUpper SUPERIMPOSED)"
            }
            val agpChartSub = if (isRu) {
                "Медиана 50% (зелёная линия), 25–75% межквартильный диапазон и 10–90% перцентильное облако"
            } else {
                "50% Median curve (green), 25–75% interquartile band, and 10–90% percentile cloud"
            }
            canvas.drawText(agpChartTitle, margin + 12f, chartTop + 18f, boxTitlePaint)
            canvas.drawText(agpChartSub, margin + 12f, chartTop + 30f, subTextPaint)

            val graphLeft = margin + 30f
            val graphRight = 595f - margin - 18f
            val graphTop = chartTop + 42f
            val graphBottom = chartTop + chartHeight - 26f
            val graphWidth = graphRight - graphLeft
            val graphH = graphBottom - graphTop

            val maxMmol = 16f
            fun yPoint(mmol: Double): Float = (graphBottom - (mmol.coerceIn(0.0, maxMmol.toDouble()) / maxMmol) * graphH).toFloat()

            // Target Band (userSettings.targetRanges)
            val tirLowMmol = userSettings.targetRanges.tirLowMmol
            val tirHighMmol = userSettings.targetRanges.tirHighMmol
            val yTirLow = yPoint(tirLowMmol)
            val yTirHigh = yPoint(tirHighMmol)
            val targetBandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(209, 250, 229)
                style = Paint.Style.FILL
            }
            canvas.drawRect(graphLeft, yTirHigh, graphRight, yTirLow, targetBandPaint)

            val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(226, 232, 240)
                strokeWidth = 1f
            }
            canvas.drawLine(graphLeft, yTirLow, graphRight, yTirLow, gridPaint)
            canvas.drawLine(graphLeft, yTirHigh, graphRight, yTirHigh, gridPaint)
            val highLabel = if (isMmol) String.format(Locale.US, "%.1f", tirHighMmol) else kotlin.math.round(tirHighMmol * 18.0182).toInt().toString()
            val lowLabel = if (isMmol) String.format(Locale.US, "%.1f", tirLowMmol) else kotlin.math.round(tirLowMmol * 18.0182).toInt().toString()
            canvas.drawText(highLabel, margin + 6f, yTirHigh + 4f, subTextPaint)
            canvas.drawText(lowLabel, margin + (if (isMmol) 10f else 11f), yTirLow + 4f, subTextPaint)

            // Vertical 3-Hour Perpendiculars
            val vGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(203, 213, 225)
                strokeWidth = 0.8f
                pathEffect = DashPathEffect(floatArrayOf(4f, 4f), 0f)
            }
            val hours3 = listOf(0, 3, 6, 9, 12, 15, 18, 21, 24)
            hours3.forEach { hr ->
                val x = graphLeft + (hr.toFloat() / 24f) * graphWidth
                canvas.drawLine(x, graphTop, x, graphBottom, vGridPaint)
            }

            val agpBins = AGPPercentilesCalculator.calculatePercentiles(readings, binsCount = 48)
            val validBins = agpBins.filter { it.readingsCount > 0 }

            if (validBins.size >= 2) {
                val p1090Path = Path()
                val p2575Path = Path()
                val p50Path = Path()

                fun xPoint(binIdx: Int): Float = graphLeft + (binIdx.toFloat() / 47f) * graphWidth

                // 10-90
                p1090Path.moveTo(xPoint(validBins.first().binIndex), yPoint(validBins.first().p90))
                validBins.forEach { p1090Path.lineTo(xPoint(it.binIndex), yPoint(it.p90)) }
                validBins.reversed().forEach { p1090Path.lineTo(xPoint(it.binIndex), yPoint(it.p10)) }
                p1090Path.close()

                val p1090Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(40, 16, 185, 129)
                    style = Paint.Style.FILL
                }
                canvas.drawPath(p1090Path, p1090Paint)

                // 25-75
                p2575Path.moveTo(xPoint(validBins.first().binIndex), yPoint(validBins.first().p75))
                validBins.forEach { p2575Path.lineTo(xPoint(it.binIndex), yPoint(it.p75)) }
                validBins.reversed().forEach { p2575Path.lineTo(xPoint(it.binIndex), yPoint(it.p25)) }
                p2575Path.close()

                val p2575Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(80, 16, 185, 129)
                    style = Paint.Style.FILL
                }
                canvas.drawPath(p2575Path, p2575Paint)

                // 50 Median
                p50Path.moveTo(xPoint(validBins.first().binIndex), yPoint(validBins.first().p50))
                validBins.forEach { p50Path.lineTo(xPoint(it.binIndex), yPoint(it.p50)) }

                val p50Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(5, 150, 105)
                    style = Paint.Style.STROKE
                    strokeWidth = 2.5f
                }
                canvas.drawPath(p50Path, p50Paint)
            }

            // X Axis 3-hour time ticks (staggered hours without minutes)
            val hourLabels = listOf("00", "03", "06", "09", "12", "15", "18", "21", "24")
            hourLabels.forEachIndexed { idx, lbl ->
                val x = graphLeft + (idx.toFloat() / 8f) * graphWidth
                val y = graphBottom + 12f
                canvas.drawText(lbl, x - 5f, y, subTextPaint)
            }

            // 4. Clinical Assessment in 2 Columns
            val notesTop = 570f
            val notesBox = RectF(margin, notesTop, 595f - margin, 742f)
            canvas.drawRoundRect(notesBox, 8f, 8f, headerBgPaint)
            canvas.drawRoundRect(notesBox, 8f, 8f, borderPaint)

            val notesTitle = if (isRu) "КЛИНИЧЕСКАЯ ОЦЕНКА" else "CLINICAL ASSESSMENT"
            canvas.drawText(notesTitle, margin + 12f, notesTop + 17f, boxTitlePaint)

            val passPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(5, 150, 105)
                textSize = 8.5f
                isFakeBoldText = true
            }
            val warnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(217, 119, 6)
                textSize = 8.5f
                isFakeBoldText = true
            }
            val failPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(220, 38, 38)
                textSize = 8.5f
                isFakeBoldText = true
            }

            val allItems = statistics.clinicalSummary.evaluatedMetrics
            // Separate night stability (wide descriptive metric) from numeric items
            val gridItems = allItems.filter { !it.title.contains("Ночной", ignoreCase = true) && !it.title.contains("Night", ignoreCase = true) }
            val wideItems = allItems.filter { it.title.contains("Ночной", ignoreCase = true) || it.title.contains("Night", ignoreCase = true) }

            val midPoint = (gridItems.size + 1) / 2
            val col1X = margin + 12f
            val col2X = margin + 12f + 205f

            gridItems.forEachIndexed { index, item ->
                val pnt = if (item.isMet) passPaint else if (item.isWarning) warnPaint else failPaint
                val isCol2 = index >= midPoint
                val x = if (isCol2) col2X else col1X
                val rowInCol = if (isCol2) index - midPoint else index
                val y = notesTop + 32f + (rowInCol * 13f)

                val line = "${item.symbol} ${item.title}: ${item.valueStr} (${item.targetStr})"
                canvas.drawText(line, x, y, pnt)
            }

            var nextY = notesTop + 32f + (midPoint * 13f) + 4f
            wideItems.forEach { wideItem ->
                val pnt = if (wideItem.isMet) passPaint else if (wideItem.isWarning) warnPaint else failPaint
                val line = "${wideItem.symbol} ${wideItem.title}: ${wideItem.valueStr} (${wideItem.targetStr})"
                canvas.drawText(line, margin + 12f, nextY, pnt)
                nextY += 13f
            }

            nextY += 2f
            val conclPrefix = if (isRu) "• Заключение: " else "• Conclusion: "
            val recPrefix = if (isRu) "• Рекомендация: " else "• Recommendation: "
            canvas.drawText("$conclPrefix${statistics.clinicalSummary.overallStatus}", margin + 12f, nextY, textPaint)
            canvas.drawText("$recPrefix${statistics.clinicalSummary.recommendation}", margin + 12f, nextY + 13f, subTextPaint)

            // Footer with telegram channel link
            val footerText = if (isRu) {
                "TIRUp Ambulatory Glucose Profile Report • Сгенерировано для медицинских консультаций и самоконтроля • Telegram: @diakia"
            } else {
                "TIRUp Ambulatory Glucose Profile Report • Generated for clinical consultations and self-monitoring • Telegram: @diakia"
            }
            canvas.drawText(footerText, margin, 814f, subTextPaint)

            document.finishPage(page)

            val reportsDir = File(context.cacheDir, "reports")
            if (!reportsDir.exists()) reportsDir.mkdirs()

            val pdfFile = File(reportsDir, "TIRUp_AGP_Report_${System.currentTimeMillis()}.pdf")
            FileOutputStream(pdfFile).use { out ->
                document.writeTo(out)
            }

            Result.success(pdfFile)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            document.close()
        }
    }
}
