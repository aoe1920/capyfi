package com.aoe1920.capyfi.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aoe1920.capyfi.core.ConnectionState
import com.aoe1920.capyfi.core.LogEntry
import com.aoe1920.capyfi.core.ProfileConfig
import com.aoe1920.capyfi.core.ServiceSnapshot
import com.aoe1920.capyfi.ui.components.ElasticSlimeSwitch
import com.aoe1920.capyfi.ui.theme.CapyFiTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen(
    snapshot: ServiceSnapshot,
    profiles: List<ProfileConfig>,
    latestLog: LogEntry?,
    onTogglePause: () -> Unit,
    onCheckNow: () -> Unit,
    onToggleProfile: (String, Boolean) -> Unit,
    onOpenLogs: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = CapyFiTheme.colors
    val isPaused = snapshot.state == ConnectionState.PAUSED
    val isBusy = snapshot.state == ConnectionState.CHECKING || snapshot.state == ConnectionState.RECONNECTING
    val isError = snapshot.state == ConnectionState.ERROR

    val cardColor by animateColorAsState(
        targetValue = when (snapshot.state) {
            ConnectionState.CONNECTED -> colors.primaryContainer
            ConnectionState.CHECKING, ConnectionState.RECONNECTING -> colors.primaryContainer
            ConnectionState.ERROR -> colors.errorContainer
            ConnectionState.STANDBY, ConnectionState.PAUSED, ConnectionState.DISCONNECTED -> colors.pausedContainer
        },
        animationSpec = tween(300),
        label = "statusCardBg"
    )

    val circleColor by animateColorAsState(
        targetValue = when (snapshot.state) {
            ConnectionState.CONNECTED, ConnectionState.CHECKING, ConnectionState.RECONNECTING -> colors.primary
            ConnectionState.ERROR -> colors.statusError
            ConnectionState.STANDBY, ConnectionState.PAUSED, ConnectionState.DISCONNECTED -> colors.textSecondary
        },
        animationSpec = tween(300),
        label = "statusCircle"
    )

    val headlineColor by animateColorAsState(
        targetValue = when (snapshot.state) {
            ConnectionState.CONNECTED, ConnectionState.CHECKING, ConnectionState.RECONNECTING -> colors.onPrimaryContainer
            ConnectionState.ERROR -> colors.statusError
            ConnectionState.STANDBY, ConnectionState.PAUSED, ConnectionState.DISCONNECTED -> colors.textPrimary
        },
        animationSpec = tween(300),
        label = "statusHeadline"
    )

    val headline = when (snapshot.state) {
        ConnectionState.CONNECTED -> "Đã kết nối"
        ConnectionState.STANDBY -> "Đang chờ"
        ConnectionState.CHECKING -> "Đang kiểm tra..."
        ConnectionState.RECONNECTING -> "Đang kết nối lại..."
        ConnectionState.PAUSED -> "Đã tạm dừng"
        ConnectionState.ERROR -> "Kết nối thất bại"
        ConnectionState.DISCONNECTED -> "Chưa kết nối Wi-Fi"
    }

    val subtitle = when (snapshot.state) {
        ConnectionState.PAUSED -> "Tự kiểm tra đang tạm ngưng"
        ConnectionState.STANDBY -> snapshot.activeSsid?.let { "$it · Ngoài hồ sơ" } ?: "Wi-Fi ngoài hồ sơ"
        else -> snapshot.activeSsid ?: "Đang chờ mạng Wi-Fi phù hợp"
    }

    val timeLabel = snapshot.lastCheckedMs?.let {
        "Kiểm tra lúc ${formatTime(it)}"
    } ?: "Sẵn sàng kiểm tra"

    val infiniteTransition = rememberInfiniteTransition(label = "busyTransition")
    val iconPulse by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (isBusy) 0.45f else 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(650, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "wifiPulse"
    )
    val spinDegrees by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = if (isBusy) 360f else 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "refreshSpin"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Trang chủ",
            fontSize = 26.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
        )

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = cardColor,
            shape = RoundedCornerShape(24.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(circleColor)
                        .alpha(if (isBusy) iconPulse else 1f),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (snapshot.state == ConnectionState.DISCONNECTED || isPaused) {
                            Icons.Rounded.WifiOff
                        } else {
                            Icons.Rounded.Wifi
                        },
                        contentDescription = null,
                        tint = colors.onPrimary,
                        modifier = Modifier.size(28.dp)
                    )
                }
                Spacer(Modifier.width(18.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    AnimatedContent(
                        targetState = headline,
                        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                        label = "headlineAnim"
                    ) { text ->
                        Text(
                            text = text,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = headlineColor
                        )
                    }
                    Text(
                        text = subtitle,
                        fontSize = 14.sp,
                        color = if (isError) colors.statusError else colors.textPrimary.copy(alpha = 0.8f)
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = timeLabel,
                        fontSize = 12.sp,
                        color = colors.textSecondary
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(CircleShape)
                    .background(colors.secondaryButton)
                    .clickable(onClick = onTogglePause),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        contentDescription = null,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (isPaused) "Tiếp tục" else "Tạm dừng",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.textPrimary
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(CircleShape)
                    .background(colors.primary)
                    .clickable(enabled = !isBusy, onClick = onCheckNow),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = colors.onPrimary,
                        modifier = Modifier
                            .size(18.dp)
                            .rotate(if (isBusy) spinDegrees else 0f)
                    )
                    Text(
                        text = if (isError || snapshot.state == ConnectionState.DISCONNECTED) {
                            "Kết nối lại"
                        } else {
                            "Kiểm tra lại"
                        },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onPrimary
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Mạng Wi-Fi",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.primary,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = colors.card,
                shape = RoundedCornerShape(24.dp)
            ) {
                Column {
                    profiles.forEachIndexed { index, profile ->
                        val isActive = snapshot.activeProfileId == profile.id &&
                            snapshot.state == ConnectionState.CONNECTED
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 68.dp)
                                .clickable { onToggleProfile(profile.id, !profile.enabled) }
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = profile.title,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.textPrimary
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = profile.subtitle,
                                        fontSize = 13.sp,
                                        color = colors.textSecondary
                                    )
                                    if (isActive) {
                                        Text(
                                            text = " · Đang dùng",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.primary
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            ElasticSlimeSwitch(
                                checked = profile.enabled,
                                onCheckedChange = { onToggleProfile(profile.id, it) }
                            )
                        }
                        if (index < profiles.lastIndex) {
                            HorizontalDivider(color = colors.divider, thickness = 1.dp)
                        }
                    }
                }
            }
        }

        val latestSummary = latestLog?.let { entry ->
            val time = formatTime(entry.timestampMs)
            val latency = entry.latencyMs?.let { " · $it ms" }.orEmpty()
            "Gần nhất: $time$latency"
        } ?: "Chưa có bản ghi"

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = colors.card,
            shape = RoundedCornerShape(24.dp)
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .clickable(onClick = onOpenLogs)
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ReceiptLong,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Nhật ký",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.textPrimary
                        )
                        Text(
                            text = latestSummary,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = colors.textSecondary
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = colors.textSecondary
                    )
                }
                HorizontalDivider(color = colors.divider, thickness = 1.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .clickable(onClick = onOpenSettings)
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(
                        text = "Cài đặt",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = colors.textSecondary
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

private fun formatTime(timestampMs: Long): String {
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestampMs))
}
