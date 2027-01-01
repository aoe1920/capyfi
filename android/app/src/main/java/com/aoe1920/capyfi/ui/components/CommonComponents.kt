package com.aoe1920.capyfi.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.PathParser
import com.aoe1920.capyfi.R
import com.aoe1920.capyfi.ui.theme.CapyFiTheme
import kotlinx.coroutines.launch

@Composable
fun ElasticSlimeSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = CapyFiTheme.colors
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    val trackColor by animateColorAsState(
        targetValue = if (checked) colors.primary else colors.secondaryButton,
        animationSpec = tween(200),
        label = "switchTrack"
    )
    val borderColor by animateColorAsState(
        targetValue = if (checked) colors.primary else colors.textSecondary.copy(alpha = 0.45f),
        animationSpec = tween(200),
        label = "switchBorder"
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) colors.onPrimary else colors.textSecondary,
        animationSpec = tween(200),
        label = "switchThumb"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 20.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.58f, stiffness = 380f),
        label = "switchOffset"
    )

    val stretch = remember { Animatable(1f) }
    LaunchedEffect(checked) {
        stretch.snapTo(1.22f)
        stretch.animateTo(
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 0.52f, stiffness = 420f)
        )
    }

    val scaleX = (if (pressed) 1.08f else 1f) * stretch.value
    val scaleY = (if (pressed) 0.92f else 1f) * (2f - stretch.value).coerceIn(0.84f, 1.08f)

    Box(
        modifier = modifier
            .size(width = 52.dp, height = 32.dp)
            .clip(CircleShape)
            .background(trackColor)
            .border(width = 2.dp, color = borderColor, shape = CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .padding(4.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(24.dp)
                .graphicsLayer {
                    this.scaleX = scaleX
                    this.scaleY = scaleY
                }
                .clip(CircleShape)
                .background(thumbColor),
            contentAlignment = Alignment.Center
        ) {
            if (checked) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
fun ElasticGliderTabs(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = CapyFiTheme.colors
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var previousIndex by remember { mutableIntStateOf(selectedIndex) }
    var movingRight by remember { mutableStateOf(true) }
    val wobble = remember { Animatable(1f) }
    var pressedIndex by remember { mutableIntStateOf(-1) }

    LaunchedEffect(selectedIndex) {
        if (selectedIndex != previousIndex) {
            movingRight = selectedIndex > previousIndex
            previousIndex = selectedIndex
            wobble.snapTo(1.26f)
            wobble.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.40f, stiffness = 300f)
            )
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(CircleShape)
            .background(colors.card)
            .border(1.dp, colors.divider, CircleShape)
            .padding(4.dp)
    ) {
        val count = options.size.coerceAtLeast(1)
        val segmentWidth = maxWidth / count
        val targetLeft = segmentWidth * selectedIndex
        val targetRight = targetLeft + segmentWidth

        val leftEdge by animateDpAsState(
            targetValue = targetLeft,
            animationSpec = spring(
                dampingRatio = if (movingRight) 0.56f else 0.44f,
                stiffness = if (movingRight) 260f else 520f
            ),
            label = "gliderLeft"
        )
        val rightEdge by animateDpAsState(
            targetValue = targetRight,
            animationSpec = spring(
                dampingRatio = if (movingRight) 0.44f else 0.56f,
                stiffness = if (movingRight) 520f else 260f
            ),
            label = "gliderRight"
        )

        val gliderLeft = minOf(leftEdge, rightEdge)
        val gliderWidth = (maxOf(leftEdge, rightEdge) - gliderLeft).coerceAtLeast(segmentWidth)
        val isPressingActive = pressedIndex == selectedIndex
        val activeScaleX = (if (isPressingActive) 1.07f else 1f) * wobble.value.coerceIn(0.92f, 1.28f)
        val activeScaleY = (if (isPressingActive) 0.86f else 1f) * (2f - wobble.value).coerceIn(0.78f, 1.12f)

        Box(
            modifier = Modifier
                .offset(x = gliderLeft)
                .width(gliderWidth)
                .fillMaxHeight()
                .graphicsLayer {
                    scaleX = activeScaleX
                    scaleY = activeScaleY
                }
                .clip(CircleShape)
                .background(colors.primaryContainer)
        )

        Row(modifier = Modifier.fillMaxSize()) {
            options.forEachIndexed { index, label ->
                val active = index == selectedIndex
                val interactionSource = remember { MutableInteractionSource() }
                val pressed by interactionSource.collectIsPressedAsState()
                LaunchedEffect(pressed) {
                    if (pressed) {
                        pressedIndex = index
                    } else if (pressedIndex == index) {
                        pressedIndex = -1
                    }
                }
                val textColor by animateColorAsState(
                    targetValue = if (active) colors.onPrimaryContainer else colors.textSecondary,
                    animationSpec = tween(180),
                    label = "gliderText"
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (index != selectedIndex) {
                                onSelect(index)
                            } else {
                                scope.launch {
                                    wobble.snapTo(1.22f)
                                    wobble.animateTo(
                                        targetValue = 1f,
                                        animationSpec = spring(dampingRatio = 0.36f, stiffness = 320f)
                                    )
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = textColor,
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
fun CapyFiSquircleIcon(
    size: Dp = 32.dp,
    cornerRadius: Dp = 10.dp,
    modifier: Modifier = Modifier
) {
    Image(
        painter = painterResource(id = R.drawable.capyfi_icon),
        contentDescription = "CapyFi",
        contentScale = ContentScale.Crop,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
    )
}

@Composable
fun GitHubMarkIcon(
    tint: Color,
    size: Dp = 26.dp,
    modifier: Modifier = Modifier
) {
    val pathData = remember {
        PathParser.createPathFromPathData(
            "M12 0.297c-6.63 0-12 5.373-12 12 0 5.303 3.438 9.8 8.205 11.385.6.113.82-.258.82-.577 0-.285-.01-1.04-.015-2.04-3.338.724-4.042-1.61-4.042-1.61C4.422 18.07 3.633 17.7 3.633 17.7c-1.087-.744.084-.729.084-.729 1.205.084 1.838 1.236 1.838 1.236 1.07 1.835 2.809 1.305 3.495.998.108-.776.417-1.305.76-1.605-2.665-.3-5.466-1.332-5.466-5.93 0-1.31.465-2.38 1.235-3.22-.135-.303-.54-1.523.105-3.176 0 0 1.005-.322 3.3 1.23.96-.267 1.98-.399 3-.405 1.02.006 2.04.138 3 .405 2.28-1.552 3.285-1.23 3.285-1.23.645 1.653.24 2.873.12 3.176.765.84 1.23 1.91 1.23 3.22 0 4.61-2.805 5.625-5.475 5.92.42.36.81 1.096.81 2.22 0 1.606-.015 2.896-.015 3.286 0 .315.21.69.825.57C20.565 22.092 24 17.592 24 12.297c0-6.627-5.373-12-12-12"
        )?.asComposePath() ?: Path()
    }
    Canvas(modifier = modifier.size(size)) {
        val scale = this.size.minDimension / 24f
        drawContext.canvas.save()
        drawContext.canvas.scale(scale, scale)
        drawPath(path = pathData, color = tint)
        drawContext.canvas.restore()
    }
}
