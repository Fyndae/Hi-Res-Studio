package com.hiresmic.ui.theme

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.rememberCanvasBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import kotlin.math.roundToInt

val LocalLiquidBackdrop = compositionLocalOf<LayerBackdrop?> { null }
val LocalIsDark = compositionLocalOf { true }

object LiquidPalette {
    fun screenBg(isDark: Boolean): Color = if (isDark) Color(0xFF000000) else Color(0xFFF5F5F7)
    fun cardBg(isDark: Boolean): Color = if (isDark) Color(0xFF121214) else Color(0xFFFFFFFF)
    fun title(isDark: Boolean): Color = if (isDark) Color(0xFFF2F2F7) else Color(0xFF111113)
    fun summary(isDark: Boolean): Color = if (isDark) Color(0xFF8E8E93) else Color(0xFF6E6E73)
    fun section(isDark: Boolean): Color = if (isDark) Color(0xFF8E8E93) else Color(0xFF6E6E73)
    fun divider(isDark: Boolean): Color = if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.07f)
    fun accent(isDark: Boolean): Color = if (isDark) Color(0xFF4B8BFF) else Color(0xFF007AFF)
    fun chipBg(isDark: Boolean): Color = if (isDark) Color(0xFF222226) else Color(0xFFEEEEF2)

    val green = Color(0xFF30D158)
    val amber = Color(0xFFFF9F0A)
    val red = Color(0xFFFF453A)
}

@Composable
fun LiquidScreen(
    title: String,
    subtitle: String? = null,
    trailingAction: (@Composable () -> Unit)? = null,
    content: LazyListScope.() -> Unit
) {
    val isDark = LocalIsDark.current
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LiquidPalette.screenBg(isDark))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, top = topInset + 14.dp, end = 16.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = LiquidPalette.title(isDark),
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp
                )
                if (!subtitle.isNullOrEmpty()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        color = LiquidPalette.summary(isDark),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Normal
                    )
                }
            }
            if (trailingAction != null) {
                trailingAction()
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .scrollEndHaptic()
                .overScrollVertical(),
            contentPadding = PaddingValues(top = 4.dp, bottom = bottomInset + 132.dp),
            content = content
        )
    }
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    val isDark = LocalIsDark.current
    Text(
        text = title,
        color = LiquidPalette.section(isDark),
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.2.sp,
        modifier = modifier.padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 7.dp)
    )
}

@Composable
fun SettingsGroupCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val isDark = LocalIsDark.current
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(shape)
            .background(LiquidPalette.cardBg(isDark))
            .border(
                width = 0.5.dp,
                color = if (isDark) Color.White.copy(alpha = 0.065f) else Color.Black.copy(alpha = 0.055f),
                shape = shape
            ),
        content = content
    )
}

@Composable
fun RowDivider() {
    val isDark = LocalIsDark.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .height(0.5.dp)
            .background(LiquidPalette.divider(isDark))
    )
}

@Composable
fun LiquidToggleRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    title: String,
    summary: String? = null,
    summaryColor: Color? = null,
    showDivider: Boolean = true
) {
    val isDark = LocalIsDark.current
    if (showDivider) RowDivider()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = LiquidPalette.title(isDark),
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium
            )
            if (!summary.isNullOrEmpty()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = summary,
                    color = summaryColor ?: LiquidPalette.summary(isDark),
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        LiquidGlassSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            surfaceColor = LiquidPalette.cardBg(isDark),
            isDark = isDark,
            accentColor = LiquidPalette.accent(isDark)
        )
    }
}

@Composable
fun LiquidSliderRow(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    title: String,
    valueText: String,
    summary: String? = null,
    enabled: Boolean = true,
    resetLabel: String? = null,
    onReset: (() -> Unit)? = null,
    leftLabel: String? = null,
    centerLabel: String? = null,
    rightLabel: String? = null,
    showDivider: Boolean = true
) {
    val isDark = LocalIsDark.current
    val accent = LiquidPalette.accent(isDark)
    if (showDivider) RowDivider()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 18.dp, vertical = 13.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = LiquidPalette.title(isDark),
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Medium
                )
                if (!summary.isNullOrEmpty()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = summary,
                        color = LiquidPalette.summary(isDark),
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = valueText,
                    color = accent,
                    fontSize = 13.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
                if (resetLabel != null && onReset != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(LiquidPalette.chipBg(isDark))
                            .clickable(enabled = enabled, onClick = onReset)
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = resetLabel,
                            color = LiquidPalette.title(isDark),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        LiquidGlassSlider(
            value = value,
            onValueChange = { if (enabled) onValueChange(it) },
            onValueChangeFinished = {},
            valueRange = valueRange,
            surfaceColor = LiquidPalette.cardBg(isDark),
            isDark = isDark,
            accentColor = accent,
            enabled = enabled
        )
        if (leftLabel != null || centerLabel != null || rightLabel != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(leftLabel.orEmpty(), color = LiquidPalette.summary(isDark), fontSize = 11.sp)
                if (centerLabel != null) {
                    Text(centerLabel, color = LiquidPalette.summary(isDark), fontSize = 11.sp)
                }
                Text(rightLabel.orEmpty(), color = LiquidPalette.summary(isDark), fontSize = 11.sp)
            }
        }
    }
}

@Composable
fun LiquidInfoRow(
    title: String,
    value: String,
    valueColor: Color? = null,
    showDivider: Boolean = true
) {
    val isDark = LocalIsDark.current
    if (showDivider) RowDivider()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            color = LiquidPalette.title(isDark),
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = value,
            color = valueColor ?: LiquidPalette.summary(isDark),
            fontSize = 14.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
fun LiquidActionRow(
    title: String,
    summary: String? = null,
    trailing: String? = null,
    trailingColor: Color? = null,
    showDivider: Boolean = true,
    onClick: () -> Unit
) {
    val isDark = LocalIsDark.current
    if (showDivider) RowDivider()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = LiquidPalette.title(isDark),
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium
            )
            if (!summary.isNullOrEmpty()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = summary,
                    color = LiquidPalette.summary(isDark),
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp
                )
            }
        }
        if (!trailing.isNullOrEmpty()) {
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = trailing,
                color = trailingColor ?: LiquidPalette.summary(isDark),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
fun CompactPillButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    accentOverride: Color? = null,
    enabled: Boolean = true
) {
    val isDark = LocalIsDark.current
    val fill = when {
        highlighted -> accentOverride ?: LiquidPalette.accent(isDark)
        else -> LiquidPalette.chipBg(isDark)
    }
    val textColor = if (highlighted) Color.White else LiquidPalette.title(isDark)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(fill)
            .alpha(if (enabled) 1f else 0.5f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun LiquidSegmentedPill(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = LocalIsDark.current
    val accent = LiquidPalette.accent(isDark)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(15.dp))
            .background(LiquidPalette.chipBg(isDark))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        labels.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (selected) accent else Color.Transparent)
                    .clickable { onSelect(idx) }
                    .padding(vertical = 9.dp, horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    color = if (selected) Color.White else LiquidPalette.title(isDark).copy(alpha = 0.78f),
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun LiquidBanner(
    text: String,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(tint.copy(alpha = 0.14f))
            .border(0.5.dp, tint.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp)
    ) {
        Text(
            text = text,
            color = tint,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
fun RowScope.LiquidBottomTab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .weight(1f)
            .fillMaxHeight()
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        content = content
    )
}

@Composable
fun LiquidBottomTabs(
    selectedTabIndex: () -> Int,
    onTabSelected: (Int) -> Unit,
    backdrop: Backdrop,
    tabsCount: Int,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val currentSelected = selectedTabIndex()
    val latestOnSelect by rememberUpdatedState(onTabSelected)

    val containerBg = if (isDark) Color(0xE0141418) else Color(0xEAEAEAF0)

    val animPos = remember { Animatable(currentSelected.toFloat()) }
    var isDragging by remember { mutableStateOf(false) }

    LaunchedEffect(currentSelected) {
        if (!isDragging) {
            animPos.animateTo(
                targetValue = currentSelected.toFloat(),
                animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f)
            )
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .height(62.dp)
            .fillMaxWidth()
    ) {
        val totalWidthPx = with(density) { maxWidth.toPx() }
        val padPx = with(density) { 4.dp.toPx() }
        val innerWidthPx = (totalWidthPx - padPx * 2f).coerceAtLeast(1f)
        val tabWidthPx = innerWidthPx / tabsCount.coerceAtLeast(1)

        key(isDark) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { CircleShape },
                        effects = {
                            blur(24.dp.toPx())
                            lens(10.dp.toPx(), 12.dp.toPx())
                        },
                        highlight = { Highlight.Default.copy(alpha = if (isDark) 0.45f else 0.85f) },
                        shadow = {
                            Shadow(
                                radius = 14.dp,
                                color = Color.Black.copy(alpha = if (isDark) 0.50f else 0.12f)
                            )
                        },
                        onDrawSurface = { drawRect(containerBg) }
                    )
                    .border(
                        0.75.dp,
                        if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f),
                        CircleShape
                    )
                    .pointerInput(tabsCount, tabWidthPx) {
                        detectHorizontalDragGestures(
                            onDragStart = { isDragging = true },
                            onDragEnd = {
                                isDragging = false
                                val target = animPos.value.roundToInt().coerceIn(0, tabsCount - 1)
                                scope.launch {
                                    animPos.animateTo(
                                        target.toFloat(),
                                        spring(dampingRatio = 0.78f, stiffness = 420f)
                                    )
                                }
                                if (target != selectedTabIndex()) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    latestOnSelect(target)
                                }
                            },
                            onDragCancel = {
                                isDragging = false
                                scope.launch {
                                    animPos.animateTo(
                                        selectedTabIndex().toFloat(),
                                        spring(dampingRatio = 0.78f, stiffness = 420f)
                                    )
                                }
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                val next = (animPos.value + dragAmount / tabWidthPx)
                                    .coerceIn(0f, (tabsCount - 1).toFloat())
                                scope.launch { animPos.snapTo(next) }
                            }
                        )
                    }
                    .padding(4.dp)
            ) {
                val xOffsetPx = (animPos.value * tabWidthPx).roundToInt()
                val pillWidthDp = with(density) { tabWidthPx.toDp() }
                val pillModifier = Modifier
                    .offset { IntOffset(xOffsetPx, 0) }
                    .width(pillWidthDp)
                    .height(54.dp)
                    .graphicsLayer {
                        val s = if (isDragging) 1.05f else 1.0f
                        scaleX = s
                        scaleY = s
                    }
                val styledPillModifier = if (!isDark) {
                    pillModifier
                        .shadow(
                            elevation = if (isDragging) 6.dp else 3.dp,
                            shape = CircleShape,
                            ambientColor = Color.Black.copy(alpha = 0.10f),
                            spotColor = Color.Black.copy(alpha = 0.12f)
                        )
                        .clip(CircleShape)
                        .background(Color(0xFCFFFFFF))
                        .border(0.75.dp, Color.Black.copy(alpha = 0.06f), CircleShape)
                } else {
                    pillModifier
                        .clip(CircleShape)
                        .background(Color(if (isDragging) 0x34FFFFFF else 0x26FFFFFF))
                        .border(
                            0.75.dp,
                            Color.White.copy(alpha = if (isDragging) 0.32f else 0.20f),
                            CircleShape
                        )
                }
                Box(modifier = styledPillModifier)

                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                    content = content
                )
            }
        }
    }
}

@Composable
fun LiquidGlassSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    surfaceColor: Color,
    isDark: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val latestChecked by rememberUpdatedState(checked)
    val latestOnChange by rememberUpdatedState(onCheckedChange)

    val progress = remember { Animatable(if (checked) 1f else 0f) }
    var isDragging by remember { mutableStateOf(false) }

    LaunchedEffect(checked) {
        if (!isDragging) {
            progress.animateTo(
                if (checked) 1f else 0f,
                spring(dampingRatio = 0.72f, stiffness = 500f)
            )
        }
    }

    val trackOff = if (isDark) Color(0xFF343438) else Color(0xFFD6D6DC)
    val trackW = 52.dp
    val trackH = 30.dp
    val thumbW = 26.dp
    val thumbH = 24.dp
    val density = LocalDensity.current
    val maxTravelPx = with(density) { (trackW - thumbW - 6.dp).toPx() }

    val trackBackdrop = key(isDark, surfaceColor) {
        rememberCanvasBackdrop {
            val f = progress.value.coerceIn(0f, 1f)
            val c = Color(
                red = lerp(trackOff.red, accentColor.red, f),
                green = lerp(trackOff.green, accentColor.green, f),
                blue = lerp(trackOff.blue, accentColor.blue, f),
                alpha = 1f
            )
            drawRect(surfaceColor)
            drawRect(c)
        }
    }

    Box(
        modifier = modifier
            .size(trackW, trackH)
            .clip(CircleShape)
            .background(
                Color(
                    red = lerp(trackOff.red, accentColor.red, progress.value.coerceIn(0f, 1f)),
                    green = lerp(trackOff.green, accentColor.green, progress.value.coerceIn(0f, 1f)),
                    blue = lerp(trackOff.blue, accentColor.blue, progress.value.coerceIn(0f, 1f)),
                    alpha = 1f
                )
            )
            .pointerInput(Unit) {
                detectTapGestures {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    latestOnChange(!latestChecked)
                }
            }
            .pointerInput(maxTravelPx) {
                detectHorizontalDragGestures(
                    onDragStart = { isDragging = true },
                    onDragEnd = {
                        isDragging = false
                        val target = progress.value >= 0.5f
                        scope.launch {
                            progress.animateTo(
                                if (target) 1f else 0f,
                                spring(dampingRatio = 0.72f, stiffness = 500f)
                            )
                        }
                        if (target != latestChecked) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            latestOnChange(target)
                        }
                    },
                    onDragCancel = {
                        isDragging = false
                        scope.launch { progress.animateTo(if (latestChecked) 1f else 0f) }
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        val next = (progress.value + dragAmount / maxTravelPx).coerceIn(0f, 1f)
                        scope.launch { progress.snapTo(next) }
                    }
                )
            }
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        val xPx = (progress.value.coerceIn(0f, 1f) * maxTravelPx).roundToInt()
        key(isDark) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(xPx, 0) }
                    .size(thumbW, thumbH)
                    .graphicsLayer {
                        val s = if (isDragging) 1.12f else 1.0f
                        scaleX = s
                        scaleY = s
                    }
                    .drawBackdrop(
                        backdrop = trackBackdrop,
                        shape = { CircleShape },
                        effects = {
                            lens(
                                refractionHeight = if (isDragging) 9.dp.toPx() else 5.dp.toPx(),
                                refractionAmount = if (isDragging) 12.dp.toPx() else 6.dp.toPx(),
                                chromaticAberration = isDragging
                            )
                        },
                        highlight = { Highlight.Default.copy(alpha = 0.85f) },
                        shadow = { Shadow(radius = 4.dp, color = Color.Black.copy(alpha = 0.25f)) },
                        onDrawSurface = { drawRect(Color.White.copy(alpha = if (isDragging) 0.78f else 0.96f)) }
                    )
            )
        }
    }
}

@Composable
fun LiquidGlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    surfaceColor: Color,
    isDark: Boolean,
    accentColor: Color,
    enabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestOnFinished by rememberUpdatedState(onValueChangeFinished)
    val latestEnabled by rememberUpdatedState(enabled)

    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-5f)
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(((value - valueRange.start) / span).coerceIn(0f, 1f)) }
    var lastHapticStep by remember { mutableIntStateOf(-1) }

    val fraction = if (isDragging) {
        dragFraction
    } else {
        ((value - valueRange.start) / span).coerceIn(0f, 1f)
    }

    val trackBg = if (isDark) Color(0xFF2C2C30) else Color(0xFFE0E0E6)
    val thumbW = 30.dp
    val thumbH = 22.dp

    val thumbBackdrop = key(isDark, surfaceColor) {
        rememberCanvasBackdrop {
            drawRect(surfaceColor)
            drawRect(accentColor.copy(alpha = 0.35f))
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        val totalPx = with(density) { maxWidth.toPx() }
        val thumbPx = with(density) { thumbW.toPx() }
        val usablePx = (totalPx - thumbPx).coerceAtLeast(1f)

        fun updateFromX(x: Float) {
            if (!latestEnabled) return
            val f = ((x - thumbPx / 2f) / usablePx).coerceIn(0f, 1f)
            dragFraction = f
            val step = (f * 20f).roundToInt()
            if (step != lastHapticStep) {
                lastHapticStep = step
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            latestOnChange(valueRange.start + f * span)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(valueRange, usablePx, enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures { offset ->
                        updateFromX(offset.x)
                        latestOnFinished()
                    }
                }
                .pointerInput(valueRange, usablePx, enabled) {
                    if (!enabled) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            isDragging = true
                            updateFromX(offset.x)
                        },
                        onDragEnd = {
                            isDragging = false
                            latestOnFinished()
                        },
                        onDragCancel = {
                            isDragging = false
                            latestOnFinished()
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            updateFromX(change.position.x)
                        }
                    )
                },
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(trackBg)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(3.dp))
                        .background(accentColor)
                )
            }

            val xOffset = (fraction * usablePx).roundToInt()
            key(isDark) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(xOffset, 0) }
                        .size(thumbW, thumbH)
                        .graphicsLayer {
                            val s = if (isDragging) 1.15f else 1.0f
                            scaleX = s
                            scaleY = s
                        }
                        .drawBackdrop(
                            backdrop = thumbBackdrop,
                            shape = { CircleShape },
                            effects = {
                                lens(
                                    refractionHeight = if (isDragging) 10.dp.toPx() else 6.dp.toPx(),
                                    refractionAmount = if (isDragging) 14.dp.toPx() else 8.dp.toPx(),
                                    chromaticAberration = isDragging
                                )
                            },
                            highlight = { Highlight.Default.copy(alpha = 0.85f) },
                            shadow = { Shadow(radius = 5.dp, color = Color.Black.copy(alpha = 0.28f)) },
                            onDrawSurface = { drawRect(Color.White.copy(alpha = if (isDragging) 0.72f else 0.94f)) }
                        )
                )
            }
        }
    }
}

/**
 * Ultra-lightweight vector icons (replaces the 42 MB material-icons-extended dependency).
 */
object HiResIcons {
    val Waveform: ImageVector by lazy {
        ImageVector.Builder("Waveform", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
                moveTo(4f, 10f); lineTo(4f, 14f)
                moveTo(8f, 6f); lineTo(8f, 18f)
                moveTo(12f, 3f); lineTo(12f, 21f)
                moveTo(16f, 7f); lineTo(16f, 17f)
                moveTo(20f, 10f); lineTo(20f, 14f)
            }
        }.build()
    }

    val Equalizer: ImageVector by lazy {
        ImageVector.Builder("Equalizer", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
                moveTo(5f, 4f); lineTo(5f, 20f)
                moveTo(12f, 4f); lineTo(12f, 20f)
                moveTo(19f, 4f); lineTo(19f, 20f)
                moveTo(3f, 9f); lineTo(7f, 9f)
                moveTo(10f, 15f); lineTo(14f, 15f)
                moveTo(17f, 11f); lineTo(21f, 11f)
            }
        }.build()
    }

    val VirtualHub: ImageVector by lazy {
        ImageVector.Builder("VirtualHub", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 5f); lineTo(12f, 13f)
                moveTo(9f, 7f); curveTo(9f, 5.3f, 10.3f, 4f, 12f, 4f); curveTo(13.7f, 4f, 15f, 5.3f, 15f, 7f)
                lineTo(15f, 11f); curveTo(15f, 12.7f, 13.7f, 14f, 12f, 14f); curveTo(10.3f, 14f, 9f, 12.7f, 9f, 11f); close()
                moveTo(6f, 11f); curveTo(6f, 14.3f, 8.7f, 17f, 12f, 17f); curveTo(15.3f, 17f, 18f, 14.3f, 18f, 11f)
                moveTo(12f, 17f); lineTo(12f, 20.5f)
                moveTo(8.5f, 20.5f); lineTo(15.5f, 20.5f)
            }
        }.build()
    }

    val DiscWavs: ImageVector by lazy {
        ImageVector.Builder("DiscWavs", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3.5f)
                curveTo(16.7f, 3.5f, 20.5f, 7.3f, 20.5f, 12f)
                curveTo(20.5f, 16.7f, 16.7f, 20.5f, 12f, 20.5f)
                curveTo(7.3f, 20.5f, 3.5f, 16.7f, 3.5f, 12f)
                curveTo(3.5f, 7.3f, 7.3f, 3.5f, 12f, 3.5f); close()
                moveTo(12f, 9.5f)
                curveTo(13.4f, 9.5f, 14.5f, 10.6f, 14.5f, 12f)
                curveTo(14.5f, 13.4f, 13.4f, 14.5f, 12f, 14.5f)
                curveTo(10.6f, 14.5f, 9.5f, 13.4f, 9.5f, 12f)
                curveTo(9.5f, 10.6f, 10.6f, 9.5f, 12f, 9.5f); close()
            }
        }.build()
    }

    val StopSquare: ImageVector by lazy {
        ImageVector.Builder("StopSquare", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(6f, 6f); lineTo(18f, 6f); lineTo(18f, 18f); lineTo(6f, 18f); close()
            }
        }.build()
    }

    val MicOff: ImageVector by lazy {
        ImageVector.Builder("MicOff", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 4f); lineTo(20f, 20f)
                moveTo(9f, 9f); lineTo(9f, 11f); curveTo(9f, 12.7f, 10.3f, 14f, 12f, 14f)
                moveTo(15f, 10.5f); lineTo(15f, 7f); curveTo(15f, 5.3f, 13.7f, 4f, 12f, 4f); curveTo(10.7f, 4f, 9.6f, 4.8f, 9.2f, 6f)
                moveTo(6.5f, 11f); curveTo(6.5f, 14.1f, 8.9f, 16.6f, 12f, 16.9f)
                moveTo(12f, 17f); lineTo(12f, 20.5f)
            }
        }.build()
    }

    val MusicNote: ImageVector by lazy {
        ImageVector.Builder("MusicNote", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 18f); lineTo(9f, 6f); lineTo(19f, 4f); lineTo(19f, 16f)
                moveTo(9f, 18f); curveTo(9f, 19.65f, 7.65f, 21f, 6f, 21f); curveTo(4.35f, 21f, 3f, 19.65f, 3f, 18f); curveTo(3f, 16.35f, 4.35f, 15f, 6f, 15f); curveTo(7.65f, 15f, 9f, 16.35f, 9f, 18f); close()
                moveTo(19f, 16f); curveTo(19f, 17.65f, 17.65f, 19f, 16f, 19f); curveTo(14.35f, 19f, 13f, 17.65f, 13f, 16f); curveTo(13f, 14.35f, 14.35f, 13f, 16f, 13f); curveTo(17.65f, 13f, 19f, 14.35f, 19f, 16f); close()
            }
        }.build()
    }

    val PauseBars: ImageVector by lazy {
        ImageVector.Builder("PauseBars", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(6.5f, 5f); lineTo(10.2f, 5f); lineTo(10.2f, 19f); lineTo(6.5f, 19f); close()
                moveTo(13.8f, 5f); lineTo(17.5f, 5f); lineTo(17.5f, 19f); lineTo(13.8f, 19f); close()
            }
        }.build()
    }

    val SkipPrev: ImageVector by lazy {
        ImageVector.Builder("SkipPrev", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(6f, 6f); lineTo(8.2f, 6f); lineTo(8.2f, 18f); lineTo(6f, 18f); close()
                moveTo(18f, 6.2f); lineTo(9.8f, 12f); lineTo(18f, 17.8f); close()
            }
        }.build()
    }

    val SkipNext: ImageVector by lazy {
        ImageVector.Builder("SkipNext", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(15.8f, 6f); lineTo(18f, 6f); lineTo(18f, 18f); lineTo(15.8f, 18f); close()
                moveTo(6f, 6.2f); lineTo(14.2f, 12f); lineTo(6f, 17.8f); close()
            }
        }.build()
    }

    val RepeatIcon: ImageVector by lazy {
        ImageVector.Builder("RepeatIcon", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(17f, 2.5f); lineTo(20.5f, 6f); lineTo(17f, 9.5f)
                moveTo(4f, 11f); lineTo(4f, 9f); curveTo(4f, 7.3f, 5.3f, 6f, 7f, 6f); lineTo(20f, 6f)
                moveTo(7f, 21.5f); lineTo(3.5f, 18f); lineTo(7f, 14.5f)
                moveTo(20f, 13f); lineTo(20f, 15f); curveTo(20f, 16.7f, 18.7f, 18f, 17f, 18f); lineTo(4f, 18f)
            }
        }.build()
    }

    val ShuffleIcon: ImageVector by lazy {
        ImageVector.Builder("ShuffleIcon", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(16f, 3.5f); lineTo(20f, 3.5f); lineTo(20f, 7.5f)
                moveTo(4f, 20f); lineTo(20f, 4f)
                moveTo(20f, 16.5f); lineTo(20f, 20.5f); lineTo(16f, 20.5f)
                moveTo(14.5f, 14.5f); lineTo(20f, 20f)
                moveTo(4f, 4f); lineTo(9.5f, 9.5f)
            }
        }.build()
    }

    val RecordDot: ImageVector by lazy {
        ImageVector.Builder("RecordDot", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(12f, 5.5f)
                curveTo(15.6f, 5.5f, 18.5f, 8.4f, 18.5f, 12f)
                curveTo(18.5f, 15.6f, 15.6f, 18.5f, 12f, 18.5f)
                curveTo(8.4f, 18.5f, 5.5f, 15.6f, 5.5f, 12f)
                curveTo(5.5f, 8.4f, 8.4f, 5.5f, 12f, 5.5f); close()
            }
        }.build()
    }

    val ExtraGrid: ImageVector by lazy {
        ImageVector.Builder("ExtraGrid", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 4f); lineTo(10f, 4f); lineTo(10f, 10f); lineTo(4f, 10f); close()
                moveTo(14f, 4f); lineTo(20f, 4f); lineTo(20f, 10f); lineTo(14f, 10f); close()
                moveTo(4f, 14f); lineTo(10f, 14f); lineTo(10f, 20f); lineTo(4f, 20f); close()
                moveTo(14f, 14f); lineTo(20f, 14f); lineTo(20f, 20f); lineTo(14f, 20f); close()
            }
        }.build()
    }

    val Check: ImageVector by lazy {
        ImageVector.Builder("Check", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 2.2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5f, 12.5f); lineTo(9.5f, 17f); lineTo(19f, 7f)
            }
        }.build()
    }

    val UnfoldChevrons: ImageVector by lazy {
        ImageVector.Builder("UnfoldChevrons", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(8f, 9f); lineTo(12f, 5f); lineTo(16f, 9f)
                moveTo(8f, 15f); lineTo(12f, 19f); lineTo(16f, 15f)
            }
        }.build()
    }
}
