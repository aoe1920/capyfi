package com.aoe1920.capyfi.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aoe1920.capyfi.service.PermissionStatus
import com.aoe1920.capyfi.ui.components.CapyFiSquircleIcon
import com.aoe1920.capyfi.ui.components.ElasticSlimeSwitch
import com.aoe1920.capyfi.ui.components.GitHubMarkIcon
import com.aoe1920.capyfi.ui.theme.CapyFiTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SettingsScreen(
    appVersion: String,
    autoCheckUpdates: Boolean,
    permissions: PermissionStatus,
    onBack: () -> Unit,
    onToggleAutoCheckUpdates: (Boolean) -> Unit,
    onCheckUpdatesNow: () -> Unit,
    onRequestBattery: () -> Unit,
    onRequestNotification: () -> Unit,
    onRequestLocation: () -> Unit,
    onOpenAutostart: () -> Unit,
    onOpenGitHub: () -> Unit,
    onOpenLicense: () -> Unit,
    onVersionTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = CapyFiTheme.colors
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val iconScale = remember { Animatable(1f) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Quay lại",
                    tint = colors.textSecondary
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "Cài đặt",
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
        }

        SettingsSection(title = "Chung") {
            SettingsToggleRow(
                icon = Icons.Rounded.CloudDownload,
                title = "Tự động kiểm tra cập nhật",
                subtitle = "Thông báo khi có phiên bản mới",
                checked = autoCheckUpdates,
                onCheckedChange = onToggleAutoCheckUpdates
            )
            HorizontalDivider(color = colors.divider, thickness = 1.dp)
            SettingsActionRow(
                icon = Icons.Rounded.SystemUpdate,
                title = "Kiểm tra cập nhật",
                subtitle = "Phiên bản hiện tại: $appVersion",
                onClick = onCheckUpdatesNow
            )
        }

        SettingsSection(title = "Quyền chạy nền") {
            SettingsActionRow(
                icon = Icons.Rounded.Bolt,
                title = "Tự khởi chạy",
                subtitle = "Mở cài đặt hệ thống",
                onClick = onOpenAutostart,
                showChevron = true
            )
            HorizontalDivider(color = colors.divider, thickness = 1.dp)
            PermissionStatusRow(
                icon = Icons.Rounded.BatterySaver,
                title = "Không tối ưu pin",
                granted = permissions.batteryUnrestricted,
                onClick = onRequestBattery
            )
            HorizontalDivider(color = colors.divider, thickness = 1.dp)
            PermissionStatusRow(
                icon = Icons.Rounded.Notifications,
                title = "Thông báo",
                granted = permissions.notificationGranted,
                onClick = onRequestNotification
            )
            HorizontalDivider(color = colors.divider, thickness = 1.dp)
            PermissionStatusRow(
                icon = Icons.Rounded.LocationOn,
                title = "Vị trí",
                granted = permissions.locationGranted,
                onClick = onRequestLocation
            )
        }

        SettingsSection(title = "Giới thiệu") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .combinedClickable(
                        onClick = onVersionTap,
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            scope.launch {
                                iconScale.snapTo(1.24f)
                                iconScale.animateTo(
                                    targetValue = 1f,
                                    animationSpec = spring(dampingRatio = 0.42f, stiffness = 360f)
                                )
                            }
                        }
                    )
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier.size(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CapyFiSquircleIcon(
                        size = 32.dp,
                        cornerRadius = 10.dp,
                        modifier = Modifier.graphicsLayer {
                            scaleX = iconScale.value
                            scaleY = (2f - iconScale.value).coerceIn(0.8f, 1.2f)
                        }
                    )
                }
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "CapyFi",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "Phiên bản $appVersion",
                        fontSize = 13.sp,
                        color = colors.textSecondary
                    )
                }
            }
            HorizontalDivider(color = colors.divider, thickness = 1.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .clickable(onClick = onOpenGitHub)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier.size(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    GitHubMarkIcon(tint = colors.textSecondary, size = 26.dp)
                }
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "GitHub",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "aoe1920/capyfi",
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        color = colors.textSecondary
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
            HorizontalDivider(color = colors.divider, thickness = 1.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .clickable(onClick = onOpenLicense)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier.size(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Description,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(26.dp)
                    )
                }
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Giấy phép",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "MIT License",
                        fontSize = 13.sp,
                        color = colors.textSecondary
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = colors.textSecondary
                )
            }
        }

        Text(
            text = "© 2027 CapyFi · aoe1920",
            fontSize = 12.sp,
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp, bottom = 14.dp)
        )
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable () -> Unit
) {
    val colors = CapyFiTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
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
            Column { content() }
        }
    }
}

@Composable
private fun SettingsToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = CapyFiTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(24.dp)
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary,
                maxLines = 1
            )
            Text(
                text = subtitle,
                fontSize = 13.sp,
                color = colors.textSecondary,
                maxLines = 1
            )
        }
        Spacer(Modifier.width(12.dp))
        ElasticSlimeSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    showChevron: Boolean = false
) {
    val colors = CapyFiTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clickable(enabled = !granted, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(24.dp)
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary,
                maxLines = 1
            )
            Text(
                text = subtitle,
                fontSize = 13.sp,
                color = colors.textSecondary,
                maxLines = 1
            )
        }
        if (showChevron) {
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = colors.textSecondary
            )
        }
    }
}

@Composable
private fun PermissionStatusRow(
    icon: ImageVector,
    title: String,
    granted: Boolean,
    onClick: () -> Unit
) {
    val colors = CapyFiTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clickable(enabled = !granted, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(24.dp)
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary,
                maxLines = 1
            )
            Text(
                text = if (granted) "Đã cấp quyền" else "Chưa cấp quyền",
                fontSize = 13.sp,
                color = if (granted) colors.textSecondary else colors.statusError,
                maxLines = 1
            )
        }
        Icon(
            imageVector = if (granted) Icons.Rounded.CheckCircleOutline else Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = if (granted) colors.primary else colors.statusError,
            modifier = Modifier.size(22.dp)
        )
    }
}
