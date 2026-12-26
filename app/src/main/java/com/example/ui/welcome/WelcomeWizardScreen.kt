package com.example.ui.welcome

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import kotlinx.coroutines.launch
import kotlin.math.PI

/**
 * 3-page swipeable Welcome wizard shown once on first normal launch and replayable from Settings.
 * Supports light/dark themes, large font scaling, compact screens, and TalkBack navigation.
 */
@Composable
fun WelcomeWizardScreen(
    isReplay: Boolean = false,
    onComplete: () -> Unit,
    onNavigateBackFromFirstPage: (() -> Unit)? = null
) {
    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { WelcomeWizardPolicy.PAGE_COUNT }
    )
    val scope = rememberCoroutineScope()
    val colorScheme = MaterialTheme.colorScheme
    val isLastPage = WelcomeWizardPolicy.isLastPage(pagerState.currentPage)

    BackHandler(enabled = pagerState.currentPage > 0 || (isReplay && onNavigateBackFromFirstPage != null)) {
        val prev = WelcomeWizardPolicy.previousPageOrNull(pagerState.currentPage)
        if (prev != null) {
            scope.launch { pagerState.animateScrollToPage(prev) }
        } else {
            onNavigateBackFromFirstPage?.invoke()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = colorScheme.background,
        modifier = Modifier
            .fillMaxSize()
            .testTag("welcome_wizard_screen")
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top bar with Skip action
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onComplete,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("welcome_skip_button")
                ) {
                    Text(
                        text = stringResource(R.string.welcome_skip),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }

            // Swipeable pages
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("welcome_pager")
            ) { pageIndex ->
                when (pageIndex) {
                    0 -> WelcomeIconPage(
                        icon = Icons.Rounded.Layers,
                        containerColor = colorScheme.primaryContainer,
                        contentColor = colorScheme.onPrimaryContainer,
                        title = stringResource(R.string.welcome_page1_title),
                        body = stringResource(R.string.welcome_page1_body),
                        testTag = "welcome_page_0"
                    )

                    1 -> WelcomeIconPage(
                        icon = Icons.Rounded.Lock,
                        containerColor = colorScheme.secondaryContainer,
                        contentColor = colorScheme.onSecondaryContainer,
                        title = stringResource(R.string.welcome_page2_title),
                        body = stringResource(R.string.welcome_page2_body),
                        testTag = "welcome_page_1"
                    )

                    else -> WelcomeGesturePage(
                        title = stringResource(R.string.welcome_page3_title),
                        body = stringResource(R.string.welcome_page3_body),
                        testTag = "welcome_page_2"
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Page indicator dots
            val indicatorDesc = stringResource(
                R.string.welcome_page_indicator_desc,
                pagerState.currentPage + 1,
                WelcomeWizardPolicy.PAGE_COUNT
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .semantics(mergeDescendants = true) {
                        contentDescription = indicatorDesc
                    }
                    .testTag("welcome_page_dots")
            ) {
                repeat(WelcomeWizardPolicy.PAGE_COUNT) { index ->
                    val selected = index == pagerState.currentPage
                    val dotWidth by animateDpAsState(
                        targetValue = if (selected) 24.dp else 8.dp,
                        label = "welcome_dot_width"
                    )
                    val dotColor by animateColorAsState(
                        targetValue = if (selected) colorScheme.primary else colorScheme.outlineVariant,
                        label = "welcome_dot_color"
                    )
                    Box(
                        modifier = Modifier
                            .height(8.dp)
                            .width(dotWidth)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Primary action button: Next (pages 1-2) / Start (last page)
            Button(
                onClick = {
                    if (isLastPage) {
                        onComplete()
                    } else {
                        val next = WelcomeWizardPolicy.nextPageIndex(pagerState.currentPage)
                        scope.launch { pagerState.animateScrollToPage(next) }
                    }
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp)
                    .minimumInteractiveComponentSize()
                    .padding(bottom = 8.dp)
                    .testTag(if (isLastPage) "welcome_start_button" else "welcome_next_button")
            ) {
                Text(
                    text = stringResource(
                        if (isLastPage) R.string.welcome_start else R.string.welcome_next
                    ),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun WelcomeIconPage(
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    title: String,
    body: String,
    testTag: String
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 24.dp)
            .testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            color = containerColor,
            shape = CircleShape,
            modifier = Modifier.size(104.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(48.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(28.dp))

        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .widthIn(max = 480.dp)
                .semantics { heading() }
        )

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = body,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 480.dp)
        )
    }
}

@Composable
private fun WelcomeGesturePage(
    title: String,
    body: String,
    testTag: String
) {
    val colorScheme = MaterialTheme.colorScheme
    val demoDescription = stringResource(R.string.welcome_gesture_demo_desc)

    val transition = rememberInfiniteTransition(label = "welcome_gesture_demo")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "welcome_gesture_phase"
    )

    val isHorizontalPhase = phase in 0.44f..0.96f

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 16.dp)
            .testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            color = colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 340.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = demoDescription
                }
                .testTag("welcome_gesture_demo")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(148.dp)
                ) {
                    val w = size.width
                    val h = size.height
                    val rowCount = 3
                    val rowHeight = 20.dp.toPx()
                    val rowGap = 16.dp.toPx()
                    val totalRowsHeight = rowCount * rowHeight + (rowCount - 1) * rowGap
                    val topY = (h - totalRowsHeight) / 2f
                    val trackLeft = 14.dp.toPx()
                    val trackRight = w - 14.dp.toPx()
                    val trackWidth = (trackRight - trackLeft).coerceAtLeast(1f)
                    val rowCenterY = { idx: Int -> topY + idx * (rowHeight + rowGap) + rowHeight / 2f }

                    // Compute smooth animated state from phase [0, 1)
                    val activeRowFloat: Float
                    val valueFraction: Float
                    val pointerX: Float
                    val pointerY: Float

                    when {
                        phase < 0.22f -> {
                            // Vertical drag up: selection moves DOWN list (row 1 -> row 2)
                            val p = easeInOut(phase / 0.22f)
                            activeRowFloat = 1f + p
                            valueFraction = 0.52f
                            pointerX = w * 0.50f
                            pointerY = lerp(rowCenterY(1), rowCenterY(0), p)
                        }
                        phase < 0.44f -> {
                            // Vertical drag down: selection moves UP list (row 2 -> row 1)
                            val p = easeInOut((phase - 0.22f) / 0.22f)
                            activeRowFloat = 2f - p
                            valueFraction = 0.52f
                            pointerX = w * 0.50f
                            pointerY = lerp(rowCenterY(0), rowCenterY(1), p)
                        }
                        phase < 0.70f -> {
                            // Horizontal drag right: 52% -> 88%
                            val p = easeInOut((phase - 0.44f) / 0.26f)
                            activeRowFloat = 1f
                            valueFraction = lerp(0.52f, 0.88f, p)
                            pointerX = trackLeft + trackWidth * valueFraction
                            pointerY = rowCenterY(1)
                        }
                        phase < 0.94f -> {
                            // Horizontal drag left: 88% -> 24%
                            val p = easeInOut((phase - 0.70f) / 0.24f)
                            activeRowFloat = 1f
                            valueFraction = lerp(0.88f, 0.24f, p)
                            pointerX = trackLeft + trackWidth * valueFraction
                            pointerY = rowCenterY(1)
                        }
                        else -> {
                            // Smooth return to center
                            val p = easeInOut((phase - 0.94f) / 0.06f)
                            activeRowFloat = 1f
                            valueFraction = lerp(0.24f, 0.52f, p)
                            pointerX = trackLeft + trackWidth * valueFraction
                            pointerY = rowCenterY(1)
                        }
                    }

                    val activeIndex = when {
                        activeRowFloat < 0.5f -> 0
                        activeRowFloat < 1.5f -> 1
                        else -> 2
                    }

                    // Faint axis guide track
                    val guideColor = colorScheme.outlineVariant.copy(alpha = 0.7f)
                    if (!isHorizontalPhase) {
                        val guideX = w * 0.50f
                        drawLine(
                            color = colorScheme.primary.copy(alpha = 0.45f),
                            start = Offset(guideX, topY - 12.dp.toPx()),
                            end = Offset(guideX, topY + totalRowsHeight + 12.dp.toPx()),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    } else {
                        val guideY = rowCenterY(1)
                        drawLine(
                            color = guideColor,
                            start = Offset(trackLeft, guideY),
                            end = Offset(trackRight, guideY),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }

                    // Draw 3 parameter rows
                    val inactiveTrack = colorScheme.surfaceContainerHighest
                    val activeTrack = colorScheme.primaryContainer
                    val fillColor = colorScheme.primary
                    val defaultValues = floatArrayOf(0.38f, valueFraction, 0.64f)

                    for (i in 0 until rowCount) {
                        val y = topY + i * (rowHeight + rowGap)
                        val isSelected = i == activeIndex
                        val radius = CornerRadius(rowHeight / 2f, rowHeight / 2f)

                        drawRoundRect(
                            color = if (isSelected) activeTrack else inactiveTrack,
                            topLeft = Offset(trackLeft, y),
                            size = Size(trackWidth, rowHeight),
                            cornerRadius = radius
                        )

                        val fillWidth = (trackWidth * defaultValues[i]).coerceAtLeast(rowHeight)
                        drawRoundRect(
                            color = if (isSelected) fillColor else colorScheme.outlineVariant,
                            topLeft = Offset(trackLeft, y),
                            size = Size(fillWidth, rowHeight),
                            cornerRadius = radius
                        )

                        if (isSelected) {
                            drawRoundRect(
                                color = fillColor,
                                topLeft = Offset(trackLeft, y),
                                size = Size(trackWidth, rowHeight),
                                cornerRadius = radius,
                                style = Stroke(width = 1.5.dp.toPx())
                            )
                        }
                    }

                    // Animated fingertip halo + touch circle
                    val touchCenter = Offset(pointerX, pointerY)
                    drawCircle(
                        color = colorScheme.primary.copy(alpha = 0.22f),
                        radius = 20.dp.toPx(),
                        center = touchCenter
                    )
                    drawCircle(
                        color = colorScheme.onPrimary,
                        radius = 10.dp.toPx(),
                        center = touchCenter
                    )
                    drawCircle(
                        color = colorScheme.primary,
                        radius = 7.dp.toPx(),
                        center = touchCenter
                    )
                }

                // Active gesture direction chips
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GestureAxisBadge(
                        icon = Icons.Rounded.SwapVert,
                        label = stringResource(R.string.welcome_gesture_axis_vertical),
                        active = !isHorizontalPhase
                    )
                    GestureAxisBadge(
                        icon = Icons.Rounded.SwapHoriz,
                        label = stringResource(R.string.welcome_gesture_axis_horizontal),
                        active = isHorizontalPhase
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(26.dp))

        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .widthIn(max = 480.dp)
                .semantics { heading() }
        )

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = body,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 480.dp)
        )
    }
}

@Composable
private fun GestureAxisBadge(
    icon: ImageVector,
    label: String,
    active: Boolean
) {
    val colorScheme = MaterialTheme.colorScheme
    val container by animateColorAsState(
        targetValue = if (active) colorScheme.primaryContainer else colorScheme.surfaceContainer,
        label = "axis_badge_bg"
    )
    val content by animateColorAsState(
        targetValue = if (active) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
        label = "axis_badge_fg"
    )

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = container
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                ),
                color = content
            )
        }
    }
}

private fun easeInOut(t: Float): Float {
    val clamped = t.coerceIn(0f, 1f)
    return 0.5f * (1f - kotlin.math.cos(clamped * PI).toFloat())
}

private fun lerp(start: Float, end: Float, fraction: Float): Float =
    start + (end - start) * fraction
