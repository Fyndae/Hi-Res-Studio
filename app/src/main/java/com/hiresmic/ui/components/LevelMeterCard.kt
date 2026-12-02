package com.hiresmic.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hiresmic.core.model.AudioMeterSnapshot
import com.hiresmic.ui.theme.LiquidPalette
import com.hiresmic.ui.theme.LocalIsDark
import com.hiresmic.ui.theme.SettingsGroupCard
import top.yukonga.miuix.kmp.basic.Text
import java.util.Locale

@Composable
fun LevelMeterCard(
    meters: AudioMeterSnapshot,
    isStereo: Boolean,
    isRunning: Boolean,
    modifier: Modifier = Modifier
) {
    val isDark = LocalIsDark.current
    val accent = LiquidPalette.accent(isDark)

    SettingsGroupCard(modifier = modifier) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 15.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "SIGNAL LEVEL (dBFS)",
                    color = LiquidPalette.summary(isDark),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.4.sp
                )
                if (meters.clipped && isRunning) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(LiquidPalette.red)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "PEAK LIMIT",
                            color = Color.White,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                    val peakDb = maxOf(meters.peakLeftDb, meters.peakRightDb)
                    Text(
                        text = if (isRunning) String.format(Locale.US, "%+.1f dB", peakDb) else "IDLE",
                        color = if (isRunning) accent else LiquidPalette.summary(isDark),
                        fontSize = 12.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            ChannelMeterRow(
                label = if (isStereo) "L" else "M",
                peakDb = meters.peakLeftDb,
                rmsDb = meters.rmsLeftDb,
                isRunning = isRunning,
                isDark = isDark
            )

            if (isStereo) {
                Spacer(modifier = Modifier.height(8.dp))
                ChannelMeterRow(
                    label = "R",
                    peakDb = meters.peakRightDb,
                    rmsDb = meters.rmsRightDb,
                    isRunning = isRunning,
                    isDark = isDark
                )
            }

            Spacer(modifier = Modifier.height(7.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                listOf("-60", "-48", "-36", "-24", "-12", "-6", "0").forEach { mark ->
                    Text(
                        text = mark,
                        color = LiquidPalette.summary(isDark),
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelMeterRow(
    label: String,
    peakDb: Float,
    rmsDb: Float,
    isRunning: Boolean,
    isDark: Boolean
) {
    val peakFrac = if (isRunning) dbToFraction(peakDb) else 0f
    val rmsFrac = if (isRunning) dbToFraction(rmsDb) else 0f
    val trackColor = LiquidPalette.chipBg(isDark)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = LiquidPalette.summary(isDark),
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(end = 10.dp)
        )
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(12.dp)
        ) {
            val radius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
            drawRoundRect(
                color = trackColor,
                size = size,
                cornerRadius = radius
            )

            val meterBrush = Brush.horizontalGradient(
                0.0f to LiquidPalette.green,
                0.72f to LiquidPalette.green,
                0.88f to LiquidPalette.amber,
                1.0f to LiquidPalette.red
            )

            if (rmsFrac > 0.002f) {
                drawRoundRect(
                    brush = meterBrush,
                    size = Size(width = size.width * rmsFrac, height = size.height),
                    cornerRadius = radius
                )
            }
            if (peakFrac > rmsFrac) {
                drawRoundRect(
                    brush = meterBrush,
                    alpha = 0.42f,
                    size = Size(width = size.width * peakFrac, height = size.height),
                    cornerRadius = radius
                )
            }
            if (peakFrac > 0.01f) {
                val tickX = (size.width * peakFrac).coerceIn(2f, size.width - 3f)
                drawLine(
                    color = if (isDark) Color.White else Color(0xFF111113),
                    start = Offset(tickX, 1f),
                    end = Offset(tickX, size.height - 1f),
                    strokeWidth = 2.5f
                )
            }
        }
    }
}

private fun dbToFraction(db: Float): Float {
    val floor = AudioMeterSnapshot.FLOOR_DB
    return ((db - floor) / (0f - floor)).coerceIn(0f, 1f)
}
