package com.aoe1920.capyfi.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aoe1920.capyfi.core.LogCategory
import com.aoe1920.capyfi.core.LogEntry
import com.aoe1920.capyfi.ui.components.ElasticGliderTabs
import com.aoe1920.capyfi.ui.theme.CapyFiTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LogsScreen(
    entries: List<LogEntry>,
    onBack: () -> Unit,
    onShareLogs: (List<LogEntry>) -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = CapyFiTheme.colors
    val haptic = LocalHapticFeedback.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var showMenu by remember { mutableStateOf(false) }

    val filtered = remember(entries, selectedTab) {
        when (selectedTab) {
            1 -> entries.filter { it.category == LogCategory.CONNECTED }
            2 -> entries.filter { it.category == LogCategory.ERROR }
            else -> entries
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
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
                text = "Nhật ký",
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f)
            )
            Box {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .combinedClickable(
                            onClick = { onShareLogs(filtered) },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                showMenu = true
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "Chia sẻ nhật ký",
                        tint = colors.textSecondary
                    )
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Chia sẻ nhật ký") },
                        onClick = {
                            showMenu = false
                            onShareLogs(filtered)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Xóa nhật ký") },
                        onClick = {
                            showMenu = false
                            onClearLogs()
                        }
                    )
                }
            }
        }

        ElasticGliderTabs(
            options = listOf("Tất cả", "Kết nối", "Lỗi"),
            selectedIndex = selectedTab,
            onSelect = { selectedTab = it }
        )

        AnimatedContent(
            targetState = selectedTab,
            transitionSpec = {
                val direction = if (targetState > initialState) 1 else -1
                val spec = tween<IntOffset>(durationMillis = 240, easing = FastOutSlowInEasing)
                val fadeSpec = tween<Float>(durationMillis = 200, easing = FastOutSlowInEasing)
                (slideInHorizontally(animationSpec = spec) { fullWidth -> direction * (fullWidth / 8) } + fadeIn(fadeSpec))
                    .togetherWith(
                        slideOutHorizontally(animationSpec = spec) { fullWidth -> -direction * (fullWidth / 8) } + fadeOut(fadeSpec)
                    )
            },
            label = "logsTabContent",
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) { tab ->
            val tabEntries = remember(entries, tab) {
                when (tab) {
                    1 -> entries.filter { it.category == LogCategory.CONNECTED }
                    2 -> entries.filter { it.category == LogCategory.ERROR }
                    else -> entries
                }
            }

            if (tabEntries.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Chưa có bản ghi nào",
                        fontSize = 14.sp,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize()
                ) {
                    item(key = "header_today") {
                        Text(
                            text = "Hôm nay",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary,
                            modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                        )
                    }
                    itemsIndexed(
                        items = tabEntries,
                        key = { _, entry -> entry.id }
                    ) { index, entry ->
                        val isFirst = index == 0
                        val isLast = index == tabEntries.lastIndex
                        val cardShape = when {
                            isFirst && isLast -> RoundedCornerShape(24.dp)
                            isFirst -> RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
                            isLast -> RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)
                            else -> RoundedCornerShape(0.dp)
                        }
                        val dotColor = when (entry.category) {
                            LogCategory.CONNECTED -> colors.statusConnected
                            LogCategory.SKIPPED -> colors.statusSkipped
                            LogCategory.ERROR -> colors.statusError
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = colors.card,
                            shape = cardShape
                        ) {
                            Column {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(dotColor)
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.title,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.textPrimary
                                        )
                                        Text(
                                            text = entry.detail,
                                            fontSize = 12.sp,
                                            color = colors.textSecondary
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = formatLogTime(entry.timestampMs),
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = colors.textSecondary
                                        )
                                        entry.latencyMs?.let { latency ->
                                            Text(
                                                text = "$latency ms",
                                                fontSize = 12.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = colors.textSecondary
                                            )
                                        }
                                    }
                                }
                                if (!isLast) {
                                    HorizontalDivider(color = colors.divider, thickness = 1.dp)
                                }
                            }
                        }
                    }
                    item(key = "footer_spacer") {
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}

private fun formatLogTime(timestampMs: Long): String {
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestampMs))
}
