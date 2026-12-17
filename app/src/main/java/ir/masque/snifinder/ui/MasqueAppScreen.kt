package ir.masque.snifinder.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.masque.snifinder.model.ScanMode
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MasqueAppScreen(vm: MainViewModel) {
    val ui by vm.ui.collectAsState()
    val tunnel by vm.tunnelState.collectAsState()
    var tab by remember { mutableIntStateOf(0) }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Scaffold(
            containerColor = AmoledBlack,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("MASQUE SNI Finder", fontWeight = FontWeight.Bold, color = NeonGreen, fontSize = 18.sp)
                            Text("تست واقعی تونل Connect-IP (H2/H3) + سوییچ خودکار", color = TextSecondary, fontSize = 11.sp)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = CardDark),
                )
            },
            bottomBar = {
                NavigationBar(containerColor = CardDark) {
                    NavigationBarItem(
                        selected = tab == 0,
                        onClick = { tab = 0 },
                        icon = { Icon(Icons.Default.Radar, contentDescription = null) },
                        label = { Text("اسکنر") },
                    )
                    NavigationBarItem(
                        selected = tab == 1,
                        onClick = { tab = 1 },
                        icon = { Icon(Icons.Default.Shield, contentDescription = null) },
                        label = { Text("تونل زنده") },
                    )
                    NavigationBarItem(
                        selected = tab == 2,
                        onClick = { tab = 2 },
                        icon = { Icon(Icons.Default.Code, contentDescription = null) },
                        label = { Text("خروجی") },
                    )
                    NavigationBarItem(
                        selected = tab == 3,
                        onClick = { tab = 3 },
                        icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                        label = { Text("تنظیمات") },
                    )
                }
            },
        ) { padding ->
            Box(modifier = Modifier.fillMaxSize().padding(padding).padding(12.dp)) {
                when (tab) {
                    0 -> ScannerTab(ui, vm)
                    1 -> TunnelTab(ui, tunnel, vm)
                    2 -> ExportTab(vm)
                    3 -> SettingsTab(ui, vm)
                }
            }
        }
    }
}

@Composable
private fun ScannerTab(ui: MainUiState, vm: MainViewModel) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Account card
        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            border = BorderStroke(1.dp, if (ui.account != null) NeonGreen.copy(alpha = 0.4f) else CardBorder),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (ui.account != null) "اکانت WARP MASQUE فعال است" else "اکانت WARP ثبت نشده",
                        color = if (ui.account != null) NeonGreen else AmberWarn,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        if (ui.account != null) "IP تونل: ${ui.account.ipv4} | پین SPKI فعال" else "برای اسکن واقعی یک‌بار ثبت‌نام کنید",
                        color = TextSecondary,
                        fontSize = 12.sp,
                    )
                }
                Button(
                    onClick = { vm.registerWarpAccount() },
                    enabled = !ui.isRegistering,
                    colors = ButtonDefaults.buttonColors(containerColor = NeonGreen, contentColor = AmoledBlack),
                ) {
                    if (ui.isRegistering) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = AmoledBlack)
                    } else {
                        Text(if (ui.account != null) "تجدید کلید" else "ثبت‌نام WARP", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Mode chips
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ScanMode.entries.forEach { mode ->
                FilterChip(
                    selected = ui.scanMode == mode,
                    onClick = { vm.setScanMode(mode) },
                    label = { Text(mode.labelFa, fontSize = 11.sp) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Scan trigger button
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { if (ui.isScanning) vm.stopScan() else vm.startScan() },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (ui.isScanning) CrimsonErr else NeonGreen,
                    contentColor = if (ui.isScanning) Color.White else AmoledBlack,
                ),
            ) {
                Text(
                    if (ui.isScanning) "توقف اسکن (${ui.scanDone}/${ui.scanTotal})" else "شروع اسکن عمیق تونل واقعی",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                )
            }
        }

        if (ui.isScanning && ui.scanTotal > 0) {
            LinearProgressIndicator(
                progress = { ui.scanDone.toFloat() / ui.scanTotal.toFloat() },
                modifier = Modifier.fillMaxWidth(),
                color = NeonGreen,
            )
        }

        ui.statusBanner?.let {
            Text(it, color = NeonCyan, fontSize = 12.sp)
        }

        // Results list
        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(ui.results) { item ->
                ResultCard(item)
            }
        }
    }
}

@Composable
private fun ResultCard(r: TunnelTestResult) {
    val accent = when {
        r.isWorking -> NeonGreen
        r.stage == TunnelStage.CONNECT_OK || r.stage == TunnelStage.TLS_OK -> AmberWarn
        else -> CrimsonErr
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = CardDark),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(r.sni, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text("${r.transport.uppercase()} | امتیاز ${r.score}", color = accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            Text(
                "${r.endpoint}:${r.port}  •  مرحله: ${r.stage.name}  •  Pin: ${if (r.pinVerified) "OK" else "NO"}",
                color = TextSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
            )
            if (r.isWorking) {
                Text(
                    "RTT تونل: ${r.tunnelRttAvgMs ?: "-"} ms  |  افت بسته: ${r.packetLossPct}%  |  DNS: ${if (r.dnsVerified) "تایید" else "-"}",
                    color = NeonGreen,
                    fontSize = 12.sp,
                )
            } else if (!r.error.isNullOrBlank()) {
                Text(r.error, color = CrimsonErr, fontSize = 11.sp, maxLines = 2)
            }
        }
    }
}

@Composable
private fun TunnelTab(ui: MainUiState, tunnel: ir.masque.snifinder.model.TunnelRuntimeState, vm: MainViewModel) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(modifier = Modifier.height(6.dp))
        Button(
            onClick = { vm.toggleTunnel() },
            shape = CircleShape,
            modifier = Modifier.size(132.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (tunnel.isRunning) NeonGreen else CardDark,
                contentColor = if (tunnel.isRunning) AmoledBlack else NeonGreen,
            ),
            border = BorderStroke(2.dp, NeonGreen),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(44.dp))
                Text(if (tunnel.isRunning) "قطع اتصال" else "اتصال خودکار", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }

        Text(tunnel.statusText, color = if (tunnel.isRunning) NeonGreen else TextSecondary, fontWeight = FontWeight.Bold)

        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            border = BorderStroke(1.dp, CardBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("پروکسی محلی SOCKS5: 127.0.0.1:${tunnel.socksPort}", color = NeonCyan, fontFamily = FontFamily.Monospace)
                Text("SNI فعال: ${tunnel.activeSni}", color = TextPrimary, fontSize = 13.sp)
                Text("Endpoint / پروتکل: ${tunnel.activeEndpoint} (${tunnel.activeTransport})", color = TextSecondary, fontSize = 12.sp)
                Text("پینگ زنده: ${tunnel.lastRttMs?.let { "$it ms" } ?: "-"}  |  نود کلودفلر: ${tunnel.edgeColo}", color = NeonGreen, fontSize = 12.sp)
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF070E0B)),
            border = BorderStroke(1.dp, CardBorder),
            modifier = Modifier.fillMaxWidth().weight(1f),
        ) {
            LazyColumn(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(tunnel.logs.reversed()) { line ->
                    Text(line, color = TextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun ExportTab(vm: MainViewModel) {
    val ctx = LocalContext.current
    val json = remember(vm.ui.collectAsState().value.results) { vm.buildBestSingBoxJson() }
    var copiedMsg by remember { mutableStateOf<String?>(null) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("کانفیگ آماده ایمپورت در Husi / NekoBox / sing-box", color = NeonGreen, fontWeight = FontWeight.Bold)
        Button(
            onClick = {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("masque-singbox", json))
                copiedMsg = "کانفیگ در کلیپ‌بورد کپی شد!"
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = NeonGreen, contentColor = AmoledBlack),
        ) {
            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("کپی کامل JSON", fontWeight = FontWeight.Bold)
        }
        copiedMsg?.let { Text(it, color = NeonCyan, fontSize = 12.sp) }
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF070E0B)),
            border = BorderStroke(1.dp, CardBorder),
            modifier = Modifier.fillMaxWidth().weight(1f),
        ) {
            Text(
                json,
                color = TextPrimary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(10.dp).verticalScroll(rememberScrollState()),
            )
        }
    }
}

@Composable
private fun SettingsTab(ui: MainUiState, vm: MainViewModel) {
    var sniEdit by remember(ui.sniText) { mutableStateOf(ui.sniText) }
    var epEdit by remember(ui.endpointsText) { mutableStateOf(ui.endpointsText) }
    var portsEdit by remember(ui.portsText) { mutableStateOf(ui.portsText) }
    var importEdit by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("تایید سخت‌گیرانه SPKI Pin کلودفلر (ضد MITM)", color = TextPrimary, fontSize = 13.sp)
            Switch(checked = ui.verifyPin, onCheckedChange = { vm.toggleVerifyPin(it) })
        }

        OutlinedTextField(
            value = portsEdit,
            onValueChange = { portsEdit = it; vm.updatePorts(it) },
            label = { Text("پورت‌ها (با کاما، مثلا 443,8443,2053)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )

        OutlinedTextField(
            value = sniEdit,
            onValueChange = { sniEdit = it },
            label = { Text("لیست دامنه‌های SNI (هر خط یک دامنه)") },
            modifier = Modifier.fillMaxWidth().height(150.dp),
        )

        OutlinedTextField(
            value = epEdit,
            onValueChange = { epEdit = it },
            label = { Text("لیست Endpointهای WARP (هر خط یک IP)") },
            modifier = Modifier.fillMaxWidth().height(110.dp),
        )

        Button(
            onClick = { vm.saveWordlists(sniEdit, epEdit) },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = NeonGreen, contentColor = AmoledBlack),
        ) {
            Text("ذخیره لیست SNI و Endpointها", fontWeight = FontWeight.Bold)
        }

        OutlinedTextField(
            value = importEdit,
            onValueChange = { importEdit = it },
            label = { Text("ورود دستی config.json آماده از usque (اختیاری)") },
            modifier = Modifier.fillMaxWidth().height(100.dp),
        )

        OutlinedButton(
            onClick = { if (importEdit.isNotBlank()) vm.importUsqueJson(importEdit) },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
        ) {
            Text("ایمپورت اکانت usque")
        }
    }
}
