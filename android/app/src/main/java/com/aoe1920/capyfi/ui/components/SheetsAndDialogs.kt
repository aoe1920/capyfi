package com.aoe1920.capyfi.ui.components

import android.os.Build
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aoe1920.capyfi.core.UpdateInfo
import com.aoe1920.capyfi.core.VersionUtils
import com.aoe1920.capyfi.service.PermissionStatus
import com.aoe1920.capyfi.ui.theme.CapyFiTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateBottomSheet(
    update: UpdateInfo,
    downloading: Boolean,
    progressPercent: Int,
    downloadedBytes: Long,
    totalBytes: Long,
    error: String?,
    onLater: () -> Unit,
    onCancel: () -> Unit,
    onUpdate: () -> Unit
) {
    val colors = CapyFiTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val effectiveTotal = if (totalBytes > 0L) totalBytes else update.sizeBytes
    val downloadedLabel = if (downloadedBytes > 0L) VersionUtils.formatBytes(downloadedBytes) else "0 KB"
    val progressLabel = when {
        effectiveTotal > 0L -> "$downloadedLabel / ${VersionUtils.formatBytes(effectiveTotal)}"
        downloadedBytes > 0L -> downloadedLabel
        else -> "Đang tải..."
    }
    val pctFraction = if (progressPercent >= 0) (progressPercent.coerceIn(0, 100) / 100f) else 0.45f
    val animatedPct by animateFloatAsState(
        targetValue = if (downloading) pctFraction else 0f,
        animationSpec = tween(160),
        label = "updateProgress"
    )
    val mergeProgress by animateFloatAsState(
        targetValue = if (downloading) 1f else 0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f),
        label = "liquidMerge"
    )

    ModalBottomSheet(
        onDismissRequest = { if (!downloading) onLater() },
        sheetState = sheetState,
        containerColor = colors.card,
        contentColor = colors.textPrimary,
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = colors.divider,
                modifier = Modifier.padding(top = 8.dp, bottom = 0.dp)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CapyFiSquircleIcon(size = 44.dp, cornerRadius = 12.dp)
                Column {
                    Text(
                        text = "Bản cập nhật mới",
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "CapyFi v${update.version}",
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        color = colors.textSecondary
                    )
                }
            }

            val notes = if (update.notes.isNotEmpty()) update.notes else listOf("Cải thiện hiệu năng và sửa lỗi.")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                notes.forEach { item ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 7.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(colors.primary)
                        )
                        Text(
                            text = item,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = colors.textSecondary
                        )
                    }
                }
            }

            if (!error.isNullOrBlank()) {
                Text(
                    text = error,
                    fontSize = 12.sp,
                    color = colors.statusError,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.errorContainer.copy(alpha = 0.7f))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
            ) {
                if (mergeProgress < 0.99f && !downloading) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(colors.secondaryButton)
                                .clickable(onClick = onLater),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Để sau",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(colors.primary)
                                .clickable(onClick = onUpdate),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Cập nhật",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onPrimary
                            )
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .background(colors.primaryContainer)
                            .border(1.dp, colors.primary.copy(alpha = 0.25f), CircleShape)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(animatedPct.coerceIn(0f, 1f))
                                .background(colors.primary)
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 44.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = progressLabel,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                                color = colors.onPrimaryContainer
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .drawWithContent {
                                    clipRect(right = size.width * animatedPct.coerceIn(0f, 1f)) {
                                        this@drawWithContent.drawContent()
                                    }
                                }
                                .padding(horizontal = 44.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = progressLabel,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                                color = colors.onPrimary
                            )
                        }
                        IconButton(
                            onClick = onCancel,
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .padding(end = 4.dp)
                                .size(36.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (animatedPct >= 0.88f) {
                                            colors.onPrimary.copy(alpha = 0.2f)
                                        } else {
                                            colors.card.copy(alpha = 0.9f)
                                        }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Hủy",
                                    tint = if (animatedPct >= 0.88f) colors.onPrimary else colors.textPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionsBottomSheet(
    status: PermissionStatus,
    onDismiss: () -> Unit,
    onRequestLocation: () -> Unit,
    onRequestNotification: () -> Unit,
    onRequestBattery: () -> Unit
) {
    val colors = CapyFiTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.card,
        contentColor = colors.textPrimary,
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = colors.divider,
                modifier = Modifier.padding(top = 8.dp, bottom = 0.dp)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Cấp quyền chạy nền",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary
            )
            Text(
                text = "CapyFi cần 3 quyền cơ bản để tự nhận diện đúng tên Wi-Fi và giữ kết nối ổn định.",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = colors.textSecondary
            )

            PermissionSheetRow(
                icon = Icons.Rounded.LocationOn,
                title = "Vị trí",
                subtitle = "Đọc tên mạng Wi-Fi đang kết nối",
                granted = status.locationGranted,
                onClick = onRequestLocation
            )
            PermissionSheetRow(
                icon = Icons.Rounded.Notifications,
                title = "Thông báo",
                subtitle = "Hiển thị trạng thái khi chạy nền",
                granted = status.notificationGranted,
                onClick = onRequestNotification
            )
            PermissionSheetRow(
                icon = Icons.Rounded.BatterySaver,
                title = "Không tối ưu pin",
                subtitle = "Tránh bị hệ thống tự tắt khi khóa màn hình",
                granted = status.batteryUnrestricted,
                onClick = onRequestBattery
            )

            Text(
                text = "Lưu ý cho Xiaomi, Oppo, Samsung: hãy bật Tự khởi chạy và chọn Không hạn chế pin trong cài đặt ứng dụng nếu máy vẫn tự tắt nền.",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = colors.textSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.background)
                    .padding(12.dp)
            )

            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary
                )
            ) {
                Text(
                    text = if (status.allGranted) "Hoàn tất" else "Để sau",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun PermissionSheetRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    onClick: () -> Unit
) {
    val colors = CapyFiTheme.colors
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = !granted, onClick = onClick),
        color = colors.background,
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary
                )
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = colors.textSecondary
                )
            }
            if (granted) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Đã cấp quyền",
                    tint = colors.primary,
                    modifier = Modifier.size(22.dp)
                )
            } else {
                Text(
                    text = "Cấp quyền",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primary
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MitLicenseBottomSheet(onDismiss: () -> Unit) {
    val colors = CapyFiTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.card,
        contentColor = colors.textPrimary,
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = colors.divider,
                modifier = Modifier.padding(top = 8.dp, bottom = 0.dp)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "MIT License",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary
            )
            Text(
                text = "Copyright (c) 2027 aoe1920",
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                color = colors.textSecondary
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the \"Software\"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Justify,
                    color = colors.textSecondary
                )
                Text(
                    text = "The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Justify,
                    color = colors.textSecondary
                )
                Text(
                    text = "THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Justify,
                    color = colors.textSecondary
                )
            }
            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary
                )
            ) {
                Text("Đóng", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugInfoBottomSheet(
    appVersion: String,
    activeSsid: String?,
    lastDebugDetail: String,
    onDismiss: () -> Unit
) {
    val colors = CapyFiTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.card,
        contentColor = colors.textPrimary,
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = colors.divider,
                modifier = Modifier.padding(top = 8.dp, bottom = 0.dp)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Thông tin gỡ lỗi",
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary
            )
            DebugLine("Phiên bản", appVersion)
            DebugLine("Thiết bị", "${Build.MANUFACTURER} ${Build.MODEL}")
            DebugLine("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · $abi")
            DebugLine("SSID hiện tại", activeSsid ?: "Không xác định")
            DebugLine("Phản hồi gần nhất", lastDebugDetail.ifBlank { "Chưa có dữ liệu" })
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary
                )
            ) {
                Text("Đóng", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun DebugLine(label: String, value: String) {
    val colors = CapyFiTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.background)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = colors.textSecondary
        )
        Text(
            text = value,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            color = colors.textPrimary
        )
    }
}
