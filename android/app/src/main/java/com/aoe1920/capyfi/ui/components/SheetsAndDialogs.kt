package com.aoe1920.capyfi.ui.components

import android.os.Build
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aoe1920.capyfi.core.UpdateInfo
import com.aoe1920.capyfi.core.VersionUtils
import com.aoe1920.capyfi.service.PermissionStatus
import com.aoe1920.capyfi.ui.theme.CapyFiTheme

@Composable
private fun CompactSheetHandle() {
    val colors = CapyFiTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(width = 32.dp, height = 4.dp)
                .clip(CircleShape)
                .background(colors.divider)
        )
    }
}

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
        animationSpec = tween(durationMillis = 280, easing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)),
        label = "liquidMerge"
    )

    ModalBottomSheet(
        onDismissRequest = { if (!downloading) onLater() },
        sheetState = sheetState,
        containerColor = colors.card,
        contentColor = colors.textPrimary,
        dragHandle = { CompactSheetHandle() }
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

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
            ) {
                val density = LocalDensity.current
                val gapDp = 12.dp
                val halfWidth = (maxWidth - gapDp) / 2f
                val inwardShiftPx = with(density) { (gapDp / 2f + 10.dp).toPx() } * mergeProgress
                val textShiftPx = with(density) { 12.dp.toPx() } * mergeProgress
                val pillScaleX = 1f + 0.08f * mergeProgress
                val pillLayerAlpha = (1f - ((mergeProgress - 0.55f) / 0.45f).coerceIn(0f, 1f))
                val buttonTextAlpha = (1f - (mergeProgress / 0.45f).coerceIn(0f, 1f))
                val progressAlpha = ((mergeProgress - 0.45f) / 0.55f).coerceIn(0f, 1f)
                val progressScale = 0.96f + 0.04f * progressAlpha

                if (pillLayerAlpha > 0.01f) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(halfWidth)
                            .fillMaxHeight()
                            .graphicsLayer {
                                translationX = inwardShiftPx
                                scaleX = pillScaleX
                                transformOrigin = TransformOrigin(0f, 0.5f)
                                alpha = pillLayerAlpha
                            }
                            .clip(CircleShape)
                            .background(colors.primary)
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(halfWidth)
                            .fillMaxHeight()
                            .graphicsLayer {
                                translationX = -inwardShiftPx
                                scaleX = pillScaleX
                                transformOrigin = TransformOrigin(1f, 0.5f)
                                alpha = pillLayerAlpha
                            }
                            .clip(CircleShape)
                            .background(colors.primary)
                    )
                }

                if (buttonTextAlpha > 0.01f || !downloading) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(gapDp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .clickable(enabled = !downloading, onClick = onLater),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Để sau",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onPrimary,
                                maxLines = 1,
                                modifier = Modifier.graphicsLayer {
                                    alpha = buttonTextAlpha
                                    translationX = textShiftPx
                                }
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .clickable(enabled = !downloading, onClick = onUpdate),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Cập nhật",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onPrimary,
                                maxLines = 1,
                                modifier = Modifier.graphicsLayer {
                                    alpha = buttonTextAlpha
                                    translationX = -textShiftPx
                                }
                            )
                        }
                    }
                }

                if (progressAlpha > 0.01f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = progressAlpha
                                scaleX = progressScale
                                scaleY = progressScale
                            }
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
        dragHandle = { CompactSheetHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Cấp quyền",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary
            )
            Text(
                text = "CapyFi cần các quyền cơ bản để có thể hoạt động ổn định.",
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
                title = "Sử dụng pin",
                subtitle = "Tránh bị hệ thống tự tắt khi khóa màn hình",
                granted = status.batteryUnrestricted,
                onClick = onRequestBattery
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
        dragHandle = { CompactSheetHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Giấy phép MIT",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val justifiedStyle = TextStyle(
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Justify,
                    lineBreak = LineBreak.Paragraph,
                    color = colors.textSecondary
                )
                Text(
                    text = "Bản quyền © 2027 aoe1920",
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Cấp phép miễn phí cho bất kỳ ai nhận được bản sao phần mềm và tài liệu đi kèm quyền sử dụng, sao chép, chỉnh sửa, hợp nhất, xuất bản, phân phối, cấp phép lại và/hoặc bán phần mềm không giới hạn.",
                    style = justifiedStyle,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Thông báo bản quyền và giấy phép này phải được giữ nguyên trong mọi bản sao hoặc phần quan trọng của phần mềm.",
                    style = justifiedStyle,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Phần mềm được cung cấp \"nguyên trạng\", không kèm bất kỳ bảo đảm nào. Tác giả không chịu trách nhiệm đối với mọi khiếu nại, thiệt hại hoặc nghĩa vụ phát sinh từ việc sử dụng phần mềm.",
                    style = justifiedStyle,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugInfoBottomSheet(
    appVersion: String,
    activeSsid: String?,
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
        dragHandle = { CompactSheetHandle() }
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
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = colors.background,
                shape = RoundedCornerShape(20.dp)
            ) {
                Column {
                    DebugLine("Phiên bản", appVersion)
                    HorizontalDivider(color = colors.divider, thickness = 1.dp)
                    DebugLine("Thiết bị", "${Build.MANUFACTURER} ${Build.MODEL}")
                    HorizontalDivider(color = colors.divider, thickness = 1.dp)
                    DebugLine("Android", "${Build.VERSION.RELEASE} · $abi")
                    HorizontalDivider(color = colors.divider, thickness = 1.dp)
                    DebugLine("SSID hiện tại", activeSsid ?: "Không xác định")
                }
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
            .padding(horizontal = 16.dp, vertical = 12.dp)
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
