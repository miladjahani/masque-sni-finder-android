package ir.masque.snifinder.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.masque.snifinder.engine.QrCodeHelper
import ir.masque.snifinder.engine.SniRepository
import ir.masque.snifinder.model.ExportFormat
import ir.masque.snifinder.model.ScanMode
import ir.masque.snifinder.model.TunnelRuntimeState
import ir.masque.snifinder.model.TunnelStage
import ir.masque.snifinder.model.TunnelTestResult
import ir.masque.snifinder.ui.theme.AmberWarn
import ir.masque.snifinder.ui.theme.AmoledBlack
import ir.masque.snifinder.ui.theme.CardBorder
import ir.masque.snifinder.ui.theme.CardDark
import ir.masque.snifinder.ui.theme.CrimsonErr
import ir.masque.snifinder.ui.theme.NeonCyan
import ir.masque.snifinder.ui.theme.NeonGreen
import ir.masque.snifinder.ui.theme.TextPrimary
import ir.masque.snifinder.ui.theme.TextSecondary

private const val MILICONFIG_URL = "https://t.me/miliconfig"
private const val AETHER_RELEASE_URL = "https://github.com/ArasTey/Aether/releases/tag/client-v0.5.0"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MasqueAppScreen(
    vm: MainViewModel,
    onRequestStartVpn: () -> Unit,
) {
    val ctx = LocalContext.current
    val ui by vm.ui.collectAsState()
    val tunnel by vm.tunnelState.collectAsState()
    var tab by remember { mutableIntStateOf(0) }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        if (ui.showVpnConflictDialog) {
            AlertDialog(
                onDismissRequest = { vm.dismissVpnConflictDialog() },
                containerColor = CardDark,
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = CrimsonErr)
                        Spacer(Modifier.width(8.dp))
                        Text("VPN فعال شناسایی شد!", color = CrimsonErr, fontWeight = FontWeight.Bold)
                    }
                },
                text = {
                    Text(
                        "هم‌اکنون یک VPN روی گوشی شما روشن است. اسکن SNI در حالی که VPN روشن است نتایج واقعی شبکه/اپراتور شما را نشان نمی‌دهد.\n\nلطفاً ابتدا VPN فعلی را خاموش کنید.",
                        color = TextPrimary,
                        fontSize = 13.sp,
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            vm.dismissVpnConflictDialog()
                            if (tunnel.isRunning) {
                                vm.stopVpn()
                            } else {
                                openUrlOrSettings(ctx, Settings.ACTION_VPN_SETTINGS, isAction = true)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = NeonGreen, contentColor = AmoledBlack),
                    ) {
                        Text(if (tunnel.isRunning) "خاموش کردن MASQUE VPN" else "تنظیمات VPN گوشی", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { vm.requestStartScan(forceIgnoreVpn = true) }) {
                        Text("ادامه با ریسک خودم", color = AmberWarn)
                    }
                },
            )
        }

        Scaffold(
            containerColor = AmoledBlack,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("MASQUE Pro  •  @miliconfig", fontWeight = FontWeight.Bold, color = NeonGreen, fontSize = 17.sp)
                            val netInfo = buildString {
                                append(ui.networkStatus.transportLabel)
                                if (ui.networkStatus.operatorName.isNotBlank()) append(" (${ui.networkStatus.operatorName})")
                                append("  •  مخزن: ${ui.totalSniPoolCount} SNI")
                            }
                            Text(netInfo, color = TextSecondary, fontSize = 11.sp)
                        }
                    },
                    actions = {
                        IconButton(onClick = { openUrlOrSettings(ctx, MILICONFIG_URL, isAction = false) }) {
                            Icon(Icons.Default.Send, contentDescription = "@miliconfig", tint = NeonCyan)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = CardDark),
                )
            },
            bottomBar = {
                NavigationBar(containerColor = CardDark) {
                    NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Icon(Icons.Default.Radar, null) }, label = { Text("اسکنر", fontSize = 11.sp) })
                    NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Icon(Icons.Default.Shield, null) }, label = { Text("VPN زنده", fontSize = 11.sp) })
                    NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Icon(Icons.Default.QrCode2, null) }, label = { Text("خروجی", fontSize = 11.sp) })
                    NavigationBarItem(selected = tab == 3, onClick = { tab = 3 }, icon = { Icon(Icons.Default.Dns, null) }, label = { Text("مخزن SNI", fontSize = 11.sp) })
                    NavigationBarItem(selected = tab == 4, onClick = { tab = 4 }, icon = { Icon(Icons.Default.Settings, null) }, label = { Text("پشتیبانی", fontSize = 11.sp) })
                }
            },
        ) { padding ->
            Box(modifier = Modifier.fillMaxSize().padding(padding).padding(12.dp)) {
                when (tab) {
                    0 -> ScannerTab(ui, tunnel, vm)
                    1 -> VpnTab(tunnel, vm, onRequestStartVpn)
                    2 -> ExportTab(ui, vm)
                    3 -> SniPoolTab(ui, vm)
                    4 -> SupportAndSettingsTab(ui, vm)
                }
            }
        }
    }
}

@Composable
private fun ScannerTab(ui: MainUiState, tunnel: TunnelRuntimeState, vm: MainViewModel) {
    val ctx = LocalContext.current
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Active conflicting VPN alert banner
        if (ui.networkStatus.isOtherVpnActive) {
            Card(
                colors = CardDefaults.cardColors(containerColor = CrimsonErr.copy(alpha = 0.16f)),
                border = BorderStroke(1.dp, CrimsonErr),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = CrimsonErr, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("یک VPN دیگر روشن است! برای اسکن دقیق خاموشش کنید.", color = TextPrimary, fontSize = 11.sp)
                    }
                    TextButton(onClick = { openUrlOrSettings(ctx, Settings.ACTION_VPN_SETTINGS, isAction = true) }) {
                        Text("تنظیمات VPN", color = CrimsonErr, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    }
                }
            }
        }

        // WARP Account bar
        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            border = BorderStroke(1.dp, if (ui.account != null) NeonGreen.copy(alpha = 0.4f) else CardBorder),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (ui.account != null) "اکانت WARP MASQUE فعال" else "اکانت WARP ثبت نشده",
                        color = if (ui.account != null) NeonGreen else AmberWarn,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                    )
                    Text(
                        if (ui.account != null) "IP: ${ui.account.ipv4} • مچ با Aether/usque" else "برای تست واقعی یک‌بار ثبت‌نام کنید",
                        color = TextSecondary,
                        fontSize = 11.sp,
                    )
                }
                Button(
                    onClick = { vm.registerWarpAccount() },
                    enabled = !ui.isRegistering,
                    colors = ButtonDefaults.buttonColors(containerColor = NeonGreen, contentColor = AmoledBlack),
                ) {
                    if (ui.isRegistering) {
                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = AmoledBlack)
                    } else {
                        Text(if (ui.account != null) "کلید جدید" else "ثبت‌نام WARP", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
        }

        // Mode & Batch size selectors
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ScanMode.entries.forEach { mode ->
                FilterChip(
                    selected = ui.scanMode == mode,
                    onClick = { vm.setScanMode(mode) },
                    label = { Text(mode.labelFa, fontSize = 10.sp) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val batches = listOf(50, 200, 500, 1000, 5000, ui.totalSniPoolCount.coerceAtLeast(10000))
            items(batches) { sz ->
                FilterChip(
                    selected = ui.batchSize == sz,
                    onClick = { vm.setBatchSize(sz) },
                    label = { Text(if (sz >= 10000) "همه (${ui.totalSniPoolCount})" else "$sz SNI", fontSize = 11.sp) },
                )
            }
        }

        // Start/Stop button
        Button(
            onClick = { if (ui.isScanning) vm.stopScan() else vm.requestStartScan() },
            modifier = Modifier.fillMaxWidth().height(46.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (ui.isScanning) CrimsonErr else NeonGreen,
                contentColor = if (ui.isScanning) Color.White else AmoledBlack,
            ),
        ) {
            Text(
                if (ui.isScanning) "توقف اسکن (${ui.scanDone}/${ui.scanTotal} • سالم: ${ui.verifiedCount})"
                else "شروع اسکن واقعی (${ui.batchSize} SNI • ${ui.concurrency} نخ)",
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
            )
        }

        if (ui.isScanning && ui.scanTotal > 0) {
            LinearProgressIndicator(
                progress = { (ui.scanDone.toFloat() / ui.scanTotal.toFloat()).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = NeonGreen,
            )
        }

        ui.statusBanner?.let { Text(it, color = NeonCyan, fontSize = 11.sp) }

        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            items(ui.results) { item ->
                ResultCard(item) { copied ->
                    copyToClipboard(ctx, "sni", copied)
                }
            }
        }
    }
}

@Composable
private fun ResultCard(r: TunnelTestResult, onCopy: (String) -> Unit) {
    val accent = when {
        r.isWorking -> NeonGreen
        r.stage == TunnelStage.CONNECT_OK || r.stage == TunnelStage.TLS_OK -> AmberWarn
        else -> CrimsonErr
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = CardDark),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(r.sni, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text("${r.transport.uppercase()} • ${r.score}", color = accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                IconButton(onClick = { onCopy(r.sni) }, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "کپی SNI", tint = TextSecondary, modifier = Modifier.size(16.dp))
                }
            }
            Text(
                "${r.endpoint}:${r.port} • ${r.stage.name} • Pin:${if (r.pinVerified) "OK" else "NO"}",
                color = TextSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
            )
            if (r.isWorking) {
                Text(
                    "پینگ تونل: ${r.tunnelRttAvgMs ?: "-"} ms  |  افت بسته: ${r.packetLossPct}%  |  DNS: ${if (r.dnsVerified) "تایید" else "-"}",
                    color = NeonGreen,
                    fontSize = 11.sp,
                )
            } else if (!r.error.isNullOrBlank()) {
                Text(r.error, color = CrimsonErr, fontSize = 10.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun VpnTab(
    tunnel: TunnelRuntimeState,
    vm: MainViewModel,
    onRequestStartVpn: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        Button(
            onClick = { if (tunnel.isRunning) vm.stopVpn() else onRequestStartVpn() },
            shape = CircleShape,
            modifier = Modifier.size(136.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (tunnel.isRunning) NeonGreen else CardDark,
                contentColor = if (tunnel.isRunning) AmoledBlack else NeonGreen,
            ),
            border = BorderStroke(2.5.dp, NeonGreen),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(46.dp))
                Text(if (tunnel.isRunning) "قطع VPN" else "اتصال VPN", fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
        }

        Text(
            tunnel.statusText,
            color = if (tunnel.isRunning) NeonGreen else TextSecondary,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
        )

        // Live throughput + telemetry card (Aether-grade!)
        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            border = BorderStroke(1.dp, CardBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("دانلود: ${formatRate(tunnel.rxBytesPerSec)}", color = NeonGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("آپلود: ${formatRate(tunnel.txBytesPerSec)}", color = NeonCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("حجم کل: ${formatBytes(tunnel.totalRxBytes + tunnel.totalTxBytes)}", color = TextSecondary, fontSize = 11.sp)
                    Text("سوییچ خودکار: ${tunnel.failoverCount} بار", color = AmberWarn, fontSize = 11.sp)
                }
                Text("SNI فعال: ${tunnel.activeSni}", color = TextPrimary, fontSize = 12.sp)
                Text("مسیر: ${tunnel.activeEndpoint} (${tunnel.activeTransport}) • SOCKS5: 127.0.0.1:${tunnel.socksPort}", color = TextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                Text("پینگ زنده: ${tunnel.lastRttMs?.let { "$it ms" } ?: "-"}  |  نود کلودفلر: ${tunnel.edgeColo}", color = NeonGreen, fontSize = 12.sp)
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF070E0B)),
            border = BorderStroke(1.dp, CardBorder),
            modifier = Modifier.fillMaxWidth().weight(1f),
        ) {
            LazyColumn(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                items(tunnel.logs.reversed()) { line ->
                    Text(line, color = TextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun ExportTab(ui: MainUiState, vm: MainViewModel) {
    val ctx = LocalContext.current
    val content = remember(ui.selectedExportFormat, ui.results, ui.account) { vm.buildExportContent() }
    val qrBitmap = remember(ui.selectedExportFormat, content) {
        if (ui.selectedExportFormat == ExportFormat.URI_QR || ui.selectedExportFormat == ExportFormat.AETHER) {
            QrCodeHelper.generateQr(content, 480)
        } else null
    }
    var toastMsg by remember { mutableStateOf<String?>(null) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(ExportFormat.entries) { fmt ->
                FilterChip(
                    selected = ui.selectedExportFormat == fmt,
                    onClick = { vm.setExportFormat(fmt) },
                    label = { Text(fmt.labelFa, fontSize = 11.sp) },
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    copyToClipboard(ctx, "masque_export", content)
                    toastMsg = "خروجی ${ui.selectedExportFormat.labelFa} در کلیپ‌بورد کپی شد!"
                },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = NeonGreen, contentColor = AmoledBlack),
            ) {
                Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
                Text("کپی", fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = { shareText(ctx, content, "MASQUE Pro (${ui.selectedExportFormat.labelFa})") },
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Default.Share, null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
                Text("اشتراک‌گذاری")
            }
        }

        toastMsg?.let { Text(it, color = NeonCyan, fontSize = 12.sp) }

        if (qrBitmap != null) {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = qrBitmap,
                    contentDescription = "QR Code",
                    modifier = Modifier
                        .size(190.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White)
                        .padding(6.dp),
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF070E0B)),
            border = BorderStroke(1.dp, CardBorder),
            modifier = Modifier.fillMaxWidth().weight(1f),
        ) {
            Text(
                content,
                color = TextPrimary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(10.dp).verticalScroll(rememberScrollState()),
            )
        }
    }
}

@Composable
private fun SniPoolTab(ui: MainUiState, vm: MainViewModel) {
    var onlineUrl by remember { mutableStateOf(SniRepository.PRESET_TRANCO_URL) }
    var customSnis by remember(ui.customSniText) { mutableStateOf(ui.customSniText) }
    var endpoints by remember(ui.endpointsText) { mutableStateOf(ui.endpointsText) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            border = BorderStroke(1.dp, NeonGreen.copy(alpha = 0.4f)),
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("مخزن فعال: ${ui.totalSniPoolCount} دامنه SNI واقعی", color = NeonGreen, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text("شامل ۱۲,۰۰۰ دامنه معتبر آفلاین + قابلیت آپدیت آنلاین از Tranco یا هر لینک مستقیم TXT/CSV/ZIP.", color = TextSecondary, fontSize = 12.sp)
                OutlinedTextField(
                    value = onlineUrl,
                    onValueChange = { onlineUrl = it },
                    label = { Text("آدرس آنلاین لیست SNI") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Button(
                    onClick = { vm.downloadOnlineSnis(onlineUrl) },
                    enabled = !ui.isDownloadingSnis,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = NeonCyan, contentColor = AmoledBlack),
                ) {
                    if (ui.isDownloadingSnis) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = AmoledBlack)
                    } else {
                        Icon(Icons.Default.CloudDownload, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("دریافت و ادغام آنلاین SNIها", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        ui.statusBanner?.let { Text(it, color = NeonCyan, fontSize = 12.sp) }

        OutlinedTextField(
            value = customSnis,
            onValueChange = { customSnis = it },
            label = { Text("SNIهای سفارشی اولویت‌دار (هر خط یک دامنه)") },
            modifier = Modifier.fillMaxWidth().height(120.dp),
        )

        OutlinedTextField(
            value = endpoints,
            onValueChange = { endpoints = it },
            label = { Text("Endpointهای WARP (هر خط یک IP)") },
            modifier = Modifier.fillMaxWidth().height(110.dp),
        )

        Button(
            onClick = { vm.saveCustomSnisAndEndpoints(customSnis, endpoints) },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = NeonGreen, contentColor = AmoledBlack),
        ) {
            Text("ذخیره مخزن و Endpointها", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun SupportAndSettingsTab(ui: MainUiState, vm: MainViewModel) {
    val ctx = LocalContext.current
    var portsEdit by remember(ui.portsText) { mutableStateOf(ui.portsText) }
    var importEdit by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // @miliconfig Support Channel Card
        Card(
            colors = CardDefaults.cardColors(containerColor = NeonGreen.copy(alpha = 0.12f)),
            border = BorderStroke(1.dp, NeonGreen),
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("کانال رسمی پشتیبانی: @miliconfig", color = NeonGreen, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("برای دریافت آپدیت‌ها، لیست‌های جدید SNI، آموزش‌های تخصصی و پشتیبانی مستقیم عضو کانال تلگرام شوید.", color = TextPrimary, fontSize = 12.sp)
                Button(
                    onClick = { openUrlOrSettings(ctx, MILICONFIG_URL, isAction = false) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = NeonGreen, contentColor = AmoledBlack),
                ) {
                    Icon(Icons.Default.Send, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("ورود به کانال تلگرام @miliconfig", fontWeight = FontWeight.Bold)
                }
            }
        }

        // Aether Companion Card
        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.5f)),
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("مکمل رسمی Aether Client v0.5.0", color = NeonCyan, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text("خروجی تب «مکمل Aether» را می‌توانید مستقیم در Aether CLI یا کلاینت دسکتاپ/اندروید Aether استفاده کنید.", color = TextSecondary, fontSize = 12.sp)
                OutlinedButton(
                    onClick = { openUrlOrSettings(ctx, AETHER_RELEASE_URL, isAction = false) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("مشاهده صفحه رسمی Aether در GitHub")
                }
            }
        }

        // Advanced scanner settings
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("پیش‌نیاز STUN برای باز کردن UDP/H3 (روش Aether)", color = TextPrimary, fontSize = 12.sp)
            Switch(checked = ui.enableStun, onCheckedChange = { vm.setEnableStun(it) })
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("تایید سخت‌گیرانه SPKI Pin کلودفلر (ضد MITM)", color = TextPrimary, fontSize = 12.sp)
            Switch(checked = ui.verifyPin, onCheckedChange = { vm.setVerifyPin(it) })
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("انتخاب تصادفی SNIها در هر اسکن (Shuffle)", color = TextPrimary, fontSize = 12.sp)
            Switch(checked = ui.shuffleSnis, onCheckedChange = { vm.setShuffle(it) })
        }

        Column {
            Text("سرعت / تعداد نخ همزمان اسکن: ${ui.concurrency}", color = TextPrimary, fontSize = 12.sp)
            Slider(
                value = ui.concurrency.toFloat(),
                onValueChange = { vm.setConcurrency(it.toInt()) },
                valueRange = 2f..32f,
            )
        }

        OutlinedTextField(
            value = portsEdit,
            onValueChange = { portsEdit = it; vm.updatePorts(it) },
            label = { Text("پورت‌ها (با کاما، مثلا 443,8443,2053)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )

        OutlinedTextField(
            value = importEdit,
            onValueChange = { importEdit = it },
            label = { Text("ایمپورت دستی config.json از usque") },
            modifier = Modifier.fillMaxWidth().height(90.dp),
        )
        OutlinedButton(
            onClick = { if (importEdit.isNotBlank()) vm.importUsqueJson(importEdit) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("وارد کردن اکانت usque")
        }
    }
}

private fun copyToClipboard(ctx: Context, label: String, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun shareText(ctx: Context, text: String, title: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    ctx.startActivity(Intent.createChooser(send, title))
}

private fun openUrlOrSettings(ctx: Context, target: String, isAction: Boolean) {
    val intent = if (isAction) {
        Intent(target).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    } else {
        Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    }
    runCatching { ctx.startActivity(intent) }
}

private fun formatRate(bps: Long): String = when {
    bps >= 1024 * 1024 -> String.format("%.1f MB/s", bps / (1024.0 * 1024.0))
    bps >= 1024 -> String.format("%.1f KB/s", bps / 1024.0)
    else -> "$bps B/s"
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> String.format("%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
