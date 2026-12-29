package com.sonylink.ui.album

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sonylink.core.model.ConnectionState
import com.sonylink.core.settings.AppSettings
import com.sonylink.data.ftp.EmbeddedFtpServer
import com.sonylink.data.ftp.WifiDirectHotspotManager
import com.sonylink.data.local.DeletedPhotoEntity
import com.sonylink.ui.MainViewModel
import com.sonylink.ui.SheetSection
import com.sonylink.ui.theme.SlateColors
import com.sonylink.ui.theme.SlateDeleteConfirmDialog
import com.sonylink.ui.theme.horizontalSafeCutoutPadding
import com.sonylink.ui.theme.slateClickable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupGuideSheet(
    activeSection: SheetSection,
    onSelectSection: (SheetSection) -> Unit,
    connectionState: ConnectionState,
    settings: AppSettings,
    sessionCacheBytes: Long,
    blacklistEntries: List<DeletedPhotoEntity>,
    hasWifiPermission: Boolean,
    onRequestWifiPermission: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onResetSettings: () -> Unit,
    onClearCache: () -> Unit,
    onRemoveBlacklistEntries: (List<String>) -> Unit,
    onClearBlacklist: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    BackHandler(enabled = activeSection == SheetSection.BLACKLIST) {
        onSelectSection(SheetSection.SETTINGS)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SlateColors.SurfaceCard,
        contentColor = SlateColors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalSafeCutoutPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (activeSection == SheetSection.BLACKLIST) {
                BlacklistManagementContent(
                    entries = blacklistEntries,
                    onBack = { onSelectSection(SheetSection.SETTINGS) },
                    onRemoveEntries = onRemoveBlacklistEntries,
                    onClearAll = onClearBlacklist
                )
            } else {
                // Panel header: Title + single-line description without trailing period (DESIGN.md §2.9)
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = if (activeSection == SheetSection.SETTINGS) "偏好与运行参数设置" else "A7C II 连接配置指引",
                        style = MaterialTheme.typography.titleMedium,
                        color = SlateColors.TextStrong
                    )
                    Text(
                        text = if (activeSection == SheetSection.SETTINGS) {
                            "自定义轮询频率、等待时长、省电休眠、缓存配额与看图交互"
                        } else {
                            "一次性配置无线固定 IP 热点或 USB-C 有线读卡参数"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = SlateColors.TextMuted
                    )
                }

                // Segmented section switcher: 常用设置 | 连接指引
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(SlateColors.BgDeep)
                        .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(8.dp))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SheetSegmentButton(
                        title = "常用设置",
                        selected = activeSection == SheetSection.SETTINGS,
                        onClick = { onSelectSection(SheetSection.SETTINGS) },
                        modifier = Modifier.weight(1f)
                    )
                    SheetSegmentButton(
                        title = "连接指引",
                        selected = activeSection == SheetSection.GUIDE,
                        onClick = { onSelectSection(SheetSection.GUIDE) },
                        modifier = Modifier.weight(1f)
                    )
                }

                when (activeSection) {
                    SheetSection.SETTINGS -> {
                        SettingsSectionContent(
                            settings = settings,
                            sessionCacheBytes = sessionCacheBytes,
                            blacklistCount = blacklistEntries.size,
                            onOpenBlacklist = { onSelectSection(SheetSection.BLACKLIST) },
                            onUpdateSettings = onUpdateSettings,
                            onResetSettings = onResetSettings,
                            onClearCache = onClearCache
                        )
                    }

                    SheetSection.GUIDE -> {
                        GuideSectionContent(
                            connectionState = connectionState,
                            settings = settings,
                            hasWifiPermission = hasWifiPermission,
                            onRequestWifiPermission = onRequestWifiPermission
                        )
                    }

                    SheetSection.BLACKLIST -> Unit
                }
            }
        }
    }
}

@Composable
private fun SheetSegmentButton(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) SlateColors.SurfaceSelected else Color.Transparent)
            .border(
                width = 1.dp,
                color = if (selected) SlateColors.BorderCard else Color.Transparent,
                shape = RoundedCornerShape(6.dp)
            )
            .slateClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = title,
            fontSize = 13.sp,
            color = if (selected) SlateColors.Accent else SlateColors.TextMuted,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

@Composable
private fun SettingsSectionContent(
    settings: AppSettings,
    sessionCacheBytes: Long,
    blacklistCount: Int,
    onOpenBlacklist: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onResetSettings: () -> Unit,
    onClearCache: () -> Unit
) {
    // Group 1: Polling, Connection & Power
    SectionBlock(title = "连接、轮询与省电") {
        SlateBoxedList {
            SettingsSwitchRow(
                label = "自动启用无线热点通道",
                subtitle = "关闭后仅监听 USB 有线接入，节省无线待机功耗",
                checked = settings.autoStartWifiHotspot,
                onCheckedChange = { enabled ->
                    onUpdateSettings { it.copy(autoStartWifiHotspot = enabled) }
                }
            )
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            SettingsComboRow(
                label = "前台相册轮询间隔",
                subtitle = "USB 模式下检测新照片的刷新间隔",
                selectedValueText = formatPollInterval(settings.usbPollIntervalMs),
                options = AppSettings.POLL_INTERVAL_OPTIONS_MS,
                optionLabel = ::formatPollInterval,
                isOptionSelected = { it == settings.usbPollIntervalMs },
                onSelect = { ms -> onUpdateSettings { it.copy(usbPollIntervalMs = ms) } }
            )
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            SettingsComboRow(
                label = "未连接等待时长",
                subtitle = "前台未连入相机时维持无线热点的时长",
                selectedValueText = formatForegroundWait(settings.foregroundWaitTimeoutMin),
                options = AppSettings.FOREGROUND_WAIT_OPTIONS_MIN,
                optionLabel = ::formatForegroundWait,
                isOptionSelected = { it == settings.foregroundWaitTimeoutMin },
                onSelect = { min -> onUpdateSettings { it.copy(foregroundWaitTimeoutMin = min) } }
            )
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            SettingsComboRow(
                label = "后台省电休眠间隔",
                subtitle = "切后台且相机关机断开后自动关闭热点的延时",
                selectedValueText = formatBgHibernate(settings.backgroundHibernateDelayMin),
                options = AppSettings.BG_HIBERNATE_OPTIONS_MIN,
                optionLabel = ::formatBgHibernate,
                isOptionSelected = { it == settings.backgroundHibernateDelayMin },
                onSelect = { min -> onUpdateSettings { it.copy(backgroundHibernateDelayMin = min) } }
            )
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            SettingsComboRow(
                label = "无线传输超时时长",
                subtitle = "单张原图数据流读写的超时上限",
                selectedValueText = "${settings.transferTimeoutSec} 秒",
                options = AppSettings.TRANSFER_TIMEOUT_OPTIONS_SEC,
                optionLabel = { "${it} 秒" },
                isOptionSelected = { it == settings.transferTimeoutSec },
                onSelect = { sec -> onUpdateSettings { it.copy(transferTimeoutSec = sec) } }
            )
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            SettingsComboRow(
                label = "内置 FTP 监听端口",
                subtitle = "修改后需同步更新相机 FTP 端口设置",
                selectedValueText = settings.ftpPort.toString(),
                options = AppSettings.FTP_PORT_OPTIONS,
                optionLabel = { if (it == AppSettings.DEFAULT_FTP_PORT) "$it (默认)" else it.toString() },
                isOptionSelected = { it == settings.ftpPort },
                onSelect = { port -> onUpdateSettings { it.copy(ftpPort = port) } }
            )
        }
    }

    // Group 2: Cache Quota & Storage
    SectionBlock(title = "缓存区与空间管理") {
        SlateBoxedList {
            SettingsComboRow(
                label = "临时缓存区大小上限",
                subtitle = "超出后自动淘汰最早的未收藏照片",
                selectedValueText = formatQuotaMb(settings.cacheQuotaMb),
                options = AppSettings.CACHE_QUOTA_OPTIONS_MB,
                optionLabel = ::formatQuotaMb,
                isOptionSelected = { it == settings.cacheQuotaMb },
                onSelect = { mb -> onUpdateSettings { it.copy(cacheQuotaMb = mb) } }
            )
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            SettingsSwitchRow(
                label = "进入省电休眠时自动清缓存",
                subtitle = "仅清理临时看图区，绝不影响收藏夹",
                checked = settings.autoClearCacheOnHibernate,
                onCheckedChange = { enabled ->
                    onUpdateSettings { it.copy(autoClearCacheOnHibernate = enabled) }
                }
            )
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "当前临时缓存占用",
                        fontSize = 13.sp,
                        color = SlateColors.TextPrimary,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "${MainViewModel.formatBytes(sessionCacheBytes)} / ${formatQuotaMb(settings.cacheQuotaMb)} · 收藏夹独立保留",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = SlateColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(SlateColors.SurfaceChip)
                        .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(6.dp))
                        .slateClickable(onClick = onClearCache)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "立即清理",
                        fontSize = 12.sp,
                        color = SlateColors.TextCode
                    )
                }
            }
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .slateClickable(onClick = onOpenBlacklist)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "黑名单管理",
                        fontSize = 13.sp,
                        color = SlateColors.TextPrimary,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "管理已删除照片记录，移除后可恢复正常显示",
                        fontSize = 11.sp,
                        color = SlateColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "$blacklistCount 项",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = SlateColors.TextCode
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = null,
                        tint = SlateColors.TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }

    // Group 3: Album & Viewer Display
    SectionBlock(title = "看图与显示偏好") {
        SlateBoxedList {
            SettingsComboRow(
                label = "相册网格列数",
                subtitle = "调整相册与收藏夹缩略图排列密度",
                selectedValueText = "${settings.gridColumns} 列",
                options = AppSettings.GRID_COLUMN_OPTIONS,
                optionLabel = { "${it} 列" },
                isOptionSelected = { it == settings.gridColumns },
                onSelect = { cols -> onUpdateSettings { it.copy(gridColumns = cols) } }
            )
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            SettingsSwitchRow(
                label = "相册网格显示文件名",
                subtitle = "在相机相册缩略图底部显示 DSCxxxx.JPG",
                checked = settings.showFileNameInAlbumGrid,
                onCheckedChange = { show ->
                    onUpdateSettings { it.copy(showFileNameInAlbumGrid = show) }
                }
            )
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            SettingsComboRow(
                label = "双击验焦放大倍率",
                subtitle = "大图详情页双击画面的目标缩放倍数",
                selectedValueText = formatZoomScale(settings.doubleTapZoomScale),
                options = AppSettings.DOUBLE_TAP_ZOOM_OPTIONS,
                optionLabel = ::formatZoomScale,
                isOptionSelected = { kotlin.math.abs(it - settings.doubleTapZoomScale) < 0.05f },
                onSelect = { z -> onUpdateSettings { it.copy(doubleTapZoomScale = z) } }
            )
        }
    }

    // Flat reset action at bottom (DESIGN.md §4.4)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(SlateColors.SurfaceChip)
            .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(8.dp))
            .slateClickable(onClick = onResetSettings),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "恢复默认配置",
            fontSize = 13.sp,
            color = SlateColors.TextMuted
        )
    }
}

@Composable
private fun GuideSectionContent(
    connectionState: ConnectionState,
    settings: AppSettings,
    hasWifiPermission: Boolean,
    onRequestWifiPermission: () -> Unit
) {
    val (dotColor, statusDesc) = when (connectionState) {
        is ConnectionState.ConnectedUsb ->
            SlateColors.OnlineMint to "USB 有线已连接（${connectionState.deviceName} · 已自动停用无线热点）"
        is ConnectionState.ConnectedWifi ->
            SlateColors.OnlineMint to "无线 FTP 已连接（已暂停 USB 扫描 · 本次收图 ${connectionState.receivedCount} 张）"
        is ConnectionState.Waiting ->
            SlateColors.Accent to connectionState.statusHint
        is ConnectionState.Hibernated ->
            SlateColors.TextMuted to connectionState.reason
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(SlateColors.SurfaceChip)
            .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = statusDesc,
            fontSize = 12.sp,
            color = SlateColors.TextPrimary
        )
    }

    if (!hasWifiPermission) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(SlateColors.SurfaceSelected)
                .border(1.dp, SlateColors.BorderAccentMuted, RoundedCornerShape(8.dp))
                .slateClickable(onClick = onRequestWifiPermission),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "授予附近 Wi-Fi 权限以开启固定 192.168.49.1 热点",
                fontSize = 13.sp,
                color = SlateColors.Accent,
                fontWeight = FontWeight.Medium
            )
        }
    }

    SectionBlock(title = "方式一 · 无线 FTP（终身配一次，拍完关相机也能离线看）") {
        val ssid = when (connectionState) {
            is ConnectionState.Waiting -> connectionState.hotspotSsid ?: WifiDirectHotspotManager.DEFAULT_DIRECT_SSID
            is ConnectionState.ConnectedWifi -> connectionState.hotspotSsid ?: WifiDirectHotspotManager.DEFAULT_DIRECT_SSID
            else -> WifiDirectHotspotManager.DEFAULT_DIRECT_SSID
        }
        val pass = (connectionState as? ConnectionState.Waiting)?.hotspotPassphrase
            ?: WifiDirectHotspotManager.DEFAULT_DIRECT_PASSPHRASE
        val lanIp = (connectionState as? ConnectionState.Waiting)?.lanIp

        SlateBoxedList {
            BoxedMonoRow("相机连接 Wi-Fi", ssid)
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            BoxedMonoRow("Wi-Fi 密码", pass)
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            BoxedMonoRow("FTP 主机名 (永久固定)", EmbeddedFtpServer.WIFI_DIRECT_FIXED_IP)
            if (lanIp != null) {
                HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
                BoxedMonoRow("同路由器局域网 IP", lanIp)
            }
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            BoxedMonoRow("端口 / 安全协议", "${settings.ftpPort} (安全协议: 关)")
            HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
            BoxedMonoRow("账号 / 密码 (或匿名)", "${EmbeddedFtpServer.DEFAULT_FTP_USER} / ${EmbeddedFtpServer.DEFAULT_FTP_PASS}")
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "• 相机菜单：网络 → 传输/远程 → FTP 传输功能 → 拍摄时自动传输「开」，传输目标「仅 JPEG」，JPEG 尺寸推荐「原始尺寸」，FTP 省电「开」。\n" +
                "• 街拍省电贴士：拍完最后一张稍等 1~2 秒传完即可关掉相机电源，手机端离线 0 秒放大验焦。",
            style = MaterialTheme.typography.bodySmall,
            color = SlateColors.TextMuted
        )
    }

    SectionBlock(title = "方式二 · USB-C 有线（1 秒翻看整张 SD 卡历史照片）") {
        Text(
            text = "• 相机菜单：设置 → USB → USB 连接模式设为「MTP」。\n" +
                "• 省电必改：设置 → USB → USB 供电设为「关」（防止插线看图时相机反向抽取手机电量）。\n" +
                "• 用 Type-C 线直连手机即可秒读缩略图，点「显示原图」按需拉取完整 3300 万像素 JPEG。",
            style = MaterialTheme.typography.bodySmall,
            color = SlateColors.TextMuted
        )
    }
}

/**
 * Chromeless Readest AdwComboRow inside a BoxedList (DESIGN.md §5):
 * uniform >= 52dp row height, single-line clamped subtitle, end-aligned monospace value + trailing chevron.
 */
@Composable
private fun <T> SettingsComboRow(
    label: String,
    subtitle: String,
    selectedValueText: String,
    options: List<T>,
    optionLabel: (T) -> String,
    isOptionSelected: (T) -> Boolean,
    onSelect: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .slateClickable { expanded = true }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    fontSize = 13.sp,
                    color = SlateColors.TextPrimary,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = SlateColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = selectedValueText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = SlateColors.TextCode
                )
                Spacer(modifier = Modifier.width(2.dp))
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = null,
                    tint = SlateColors.TextMuted,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier
                .background(SlateColors.SurfaceCard)
                .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(6.dp))
        ) {
            options.forEach { opt ->
                val selected = isOptionSelected(opt)
                DropdownMenuItem(
                    text = {
                        Text(
                            text = optionLabel(opt),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = if (selected) SlateColors.Accent else SlateColors.TextPrimary,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(opt)
                    }
                )
            }
        }
    }
}

/**
 * Readest AdwSwitchRow inside a BoxedList (DESIGN.md §5):
 * full-row tap toggles, custom minimal Dark Slate capsule switch flush with trailing edge.
 */
@Composable
private fun SettingsSwitchRow(
    label: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .slateClickable { onCheckedChange(!checked) }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                fontSize = 13.sp,
                color = SlateColors.TextPrimary,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = SlateColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        // Calm Dark Slate toggle capsule (40x22dp)
        Box(
            modifier = Modifier
                .width(40.dp)
                .height(22.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(if (checked) SlateColors.AccentBar else SlateColors.SurfaceChip)
                .border(
                    width = 1.dp,
                    color = if (checked) SlateColors.Accent else SlateColors.BorderCard,
                    shape = RoundedCornerShape(999.dp)
                )
                .padding(horizontal = 3.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .size(15.dp)
                    .clip(CircleShape)
                    .background(if (checked) SlateColors.TextStrong else SlateColors.TextMuted)
            )
        }
    }
}

@Composable
private fun SectionBlock(
    title: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = SlateColors.TextMuted
        )
        content()
    }
}

@Composable
private fun BlacklistManagementContent(
    entries: List<DeletedPhotoEntity>,
    onBack: () -> Unit,
    onRemoveEntries: (List<String>) -> Unit,
    onClearAll: () -> Unit
) {
    var rawSelectedIds by remember { mutableStateOf(setOf<String>()) }
    var showClearConfirm by remember { mutableStateOf(false) }

    val validIds = remember(entries) { entries.map { it.id }.toSet() }
    val selectedIds = rawSelectedIds.intersect(validIds)
    val allSelected = entries.isNotEmpty() && selectedIds.size == entries.size

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .slateClickable(onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(SlateColors.SurfaceChip)
                        .border(1.dp, SlateColors.BorderSubtle, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "返回设置",
                        tint = SlateColors.TextStrong,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "黑名单管理",
                    style = MaterialTheme.typography.titleMedium,
                    color = SlateColors.TextStrong
                )
                Text(
                    text = "按删除时间从最近到最远排序，移出后照片可重新正常显示",
                    style = MaterialTheme.typography.bodySmall,
                    color = SlateColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (entries.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(SlateColors.BgDeep)
                    .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(8.dp))
                    .padding(vertical = 32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "黑名单为空",
                    fontSize = 13.sp,
                    color = SlateColors.TextMuted
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(SlateColors.SurfaceChip)
                        .border(1.dp, SlateColors.BorderCard, RoundedCornerShape(6.dp))
                        .slateClickable {
                            rawSelectedIds = if (allSelected) emptySet() else validIds
                        }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (allSelected) "取消全选" else "全选",
                        fontSize = 12.sp,
                        color = SlateColors.TextPrimary
                    )
                }

                val removeEnabled = selectedIds.isNotEmpty()
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (removeEnabled) SlateColors.SurfaceSelected else SlateColors.BgDeep)
                        .border(
                            width = 1.dp,
                            color = if (removeEnabled) SlateColors.BorderAccentMuted else SlateColors.BorderSubtle,
                            shape = RoundedCornerShape(6.dp)
                        )
                        .slateClickable(enabled = removeEnabled) {
                            val toRemove = selectedIds.toList()
                            rawSelectedIds = emptySet()
                            onRemoveEntries(toRemove)
                        }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (removeEnabled) "移除所选 (${selectedIds.size})" else "移除所选",
                        fontSize = 12.sp,
                        color = if (removeEnabled) SlateColors.Accent else SlateColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(SlateColors.SurfaceChip)
                        .border(1.dp, SlateColors.Heart.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                        .slateClickable { showClearConfirm = true }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "一键清除",
                        fontSize = 12.sp,
                        color = SlateColors.Heart,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // Use Column/forEachInside BoxedList rather than nested LazyColumn because SetupGuideSheet scrolls vertically
            SlateBoxedList {
                entries.forEachIndexed { index, entry ->
                    if (index > 0) {
                        HorizontalDivider(thickness = 1.dp, color = SlateColors.BorderSubtle)
                    }
                    val isSelected = entry.id in selectedIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .background(if (isSelected) SlateColors.SurfaceSelected else Color.Transparent)
                            .slateClickable {
                                rawSelectedIds = if (isSelected) {
                                    selectedIds - entry.id
                                } else {
                                    selectedIds + entry.id
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(if (isSelected) SlateColors.Accent else SlateColors.SurfaceChip)
                                .border(
                                    width = 1.2.dp,
                                    color = if (isSelected) SlateColors.Accent else SlateColors.BorderCard,
                                    shape = CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = "已选中",
                                    tint = SlateColors.BgDeep,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = entry.fileName,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = SlateColors.TextCode,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = formatBlacklistTime(entry.deletedAtEpochMs),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = SlateColors.TextMuted
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .slateClickable {
                                    rawSelectedIds = selectedIds - entry.id
                                    onRemoveEntries(listOf(entry.id))
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "移除此项",
                                tint = SlateColors.TextMuted,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        SlateDeleteConfirmDialog(
            title = "清空全部黑名单？",
            description = "共 ${entries.size} 条记录将被清空，相机内仍在的照片下次连接会回到正常相册",
            confirmLabel = "一键清除",
            onConfirm = {
                showClearConfirm = false
                rawSelectedIds = emptySet()
                onClearAll()
            },
            onDismiss = { showClearConfirm = false }
        )
    }
}

private val BLACKLIST_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

private fun formatBlacklistTime(epochMs: Long): String {
    if (epochMs <= 0L) return "--"
    return Instant.ofEpochMilli(epochMs)
        .atZone(ZoneId.systemDefault())
        .format(BLACKLIST_TIME_FORMATTER)
}

private fun formatQuotaMb(mb: Int): String {
    return if (mb >= 1024) {
        val gb = mb / 1024.0
        if (mb % 1024 == 0) "${mb / 1024} GB" else String.format(Locale.US, "%.1f GB", gb)
    } else {
        "$mb MB"
    }
}

private fun formatPollInterval(ms: Long): String {
    val sec = ms / 1000.0
    val text = if (ms % 1000L == 0L) "${ms / 1000} 秒" else String.format(Locale.US, "%.1f 秒", sec)
    return if (ms == AppSettings.DEFAULT_USB_POLL_INTERVAL_MS) "$text (默认)" else text
}

private fun formatForegroundWait(min: Int): String {
    return if (min <= 0) "不限 (始终待命)" else "$min 分钟"
}

private fun formatBgHibernate(min: Int): String {
    return when {
        min < 0 -> "不自动休眠"
        min == 0 -> "立即休眠"
        min == AppSettings.DEFAULT_BG_HIBERNATE_DELAY_MIN -> "$min 分钟 (默认)"
        else -> "$min 分钟"
    }
}

private fun formatZoomScale(scale: Float): String {
    val base = String.format(Locale.US, "%.1fx", scale)
    return if (kotlin.math.abs(scale - AppSettings.DEFAULT_DOUBLE_TAP_ZOOM) < 0.05f) "$base (默认)" else base
}
