@file:OptIn(ExperimentalMaterial3Api::class)

package com.dhet.oivinstaller

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.dhet.oivinstaller.engine.Rpf7Engine
import com.dhet.oivinstaller.oiv.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val BgDark = Color(0xFF0D1117)
private val CardDark = Color(0xFF161B22)
private val CardElevated = Color(0xFF1F2630)
private val AccentEmerald = Color(0xFF00C896)
private val AccentBlue = Color(0xFF38BDF8)
private val DangerRed = Color(0xFFEF4444)
private val TextMain = Color(0xFFF0F6FC)
private val TextMuted = Color(0xFF8B949E)

private val DhetColorScheme = darkColorScheme(
    primary = AccentEmerald,
    onPrimary = Color(0xFF052017),
    secondary = AccentBlue,
    background = BgDark,
    surface = CardDark,
    surfaceVariant = CardElevated,
    onBackground = TextMain,
    onSurface = TextMain,
    onSurfaceVariant = TextMuted,
    error = DangerRed
)

class MainActivity : ComponentActivity() {
    private val hasPermissionState = mutableStateOf(false)

    private val legacyPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasPermissionState.value = checkStoragePermission()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasPermissionState.value = checkStoragePermission()

        setContent {
            MaterialTheme(colorScheme = DhetColorScheme) {
                DhetAppRoot(
                    hasPermission = hasPermissionState.value,
                    onRequestPermission = { requestStoragePermission() },
                    cacheDir = cacheDir
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hasPermissionState.value = checkStoragePermission()
    }

    private fun checkStoragePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            legacyPermLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }
}

@Composable
private fun DhetAppRoot(
    hasPermission: Boolean,
    onRequestPermission: () -> Unit,
    cacheDir: File
) {
    var selectedTab by remember { mutableIntStateOf(0) }

    Scaffold(
        containerColor = BgDark,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "DHET OIV INSTALLER",
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 18.sp,
                            color = TextMain
                        )
                        Text(
                            "GTA V Android Mod Engine • v1.0.0",
                            fontSize = 11.sp,
                            color = AccentEmerald
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = CardDark)
            )
        },
        bottomBar = {
            NavigationBar(containerColor = CardDark) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Filled.Build, contentDescription = "OIV") },
                    label = { Text("OIV") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Filled.History, contentDescription = "Backup") },
                    label = { Text("Backup") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Filled.DirectionsCar, contentDescription = "Add-On") },
                    label = { Text("Add-On") }
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (!hasPermission) {
                PermissionScreen(onRequestPermission)
            } else {
                when (selectedTab) {
                    0 -> OivInstallerTab(cacheDir)
                    1 -> BackupTab()
                    2 -> AddonRoadmapTab()
                }
            }
        }
    }
}

@Composable
private fun PermissionScreen(onRequestPermission: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            Icons.Filled.Storage,
            contentDescription = null,
            tint = AccentEmerald,
            modifier = Modifier.size(64.dp)
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "Izin Akses Penyimpanan Diperlukan",
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            color = TextMain
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "DHET OIV Installer membutuhkan izin 'Akses Semua File' agar bisa membaca file .oiv, " +
                "mem-backup update.rpf, dan memasang mod langsung ke folder GTA V Android.",
            fontSize = 14.sp,
            color = TextMuted
        )
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onRequestPermission,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().height(50.dp)
        ) {
            Text("Berikan Izin Penyimpanan", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun OivInstallerTab(cacheDir: File) {
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()

    val defaultGamePath = "/storage/emulated/0/com.thegwchr.fuzzy/files/game"
    var gameRootPath by remember { mutableStateOf(defaultGamePath) }
    var useModsFolder by remember { mutableStateOf(true) }
    var autoBackup by remember { mutableStateOf(true) }
    var autoPortAndroid by remember { mutableStateOf(true) }

    var loadedPkg by remember { mutableStateOf<OivPackage?>(null) }
    var parseError by remember { mutableStateOf<String?>(null) }
    var isInstalling by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var logs by remember { mutableStateOf(listOf<String>()) }

    var showOivPicker by remember { mutableStateOf(false) }
    var showFolderPicker by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // === KARTU TARGET GAME ===
        Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("1. Target Folder GTA V", fontWeight = FontWeight.Bold, color = AccentEmerald, fontSize = 14.sp)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                    selected = gameRootPath == defaultGamePath && useModsFolder,
                    onClick = {
                        gameRootPath = defaultGamePath
                        useModsFolder = true
                    },
                    label = { Text("Default (fuzzy/mods)", fontSize = 12.sp) }
                )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(CardElevated)
                        .clickable { showFolderPicker = true }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Folder, contentDescription = null, tint = AccentBlue)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            gameRootPath,
                            fontSize = 12.sp,
                            color = TextMain,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        val exists = File(gameRootPath).isDirectory
                        Text(
                            if (exists) "Folder ditemukan" else "Folder belum ada — tap untuk pilih manual",
                            fontSize = 11.sp,
                            color = if (exists) AccentEmerald else DangerRed
                        )
                    }
                    Icon(Icons.Filled.FolderOpen, contentDescription = "Pilih", tint = TextMuted)
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Pasang ke folder mods/", fontSize = 13.sp, color = TextMain)
                        Text("Aktif untuk 1.61; matikan jika merge langsung (1.73)", fontSize = 11.sp, color = TextMuted)
                    }
                    Switch(checked = useModsFolder, onCheckedChange = { useModsFolder = it })
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Auto-Port x64 → android", fontSize = 13.sp, color = TextMain)
                        Text("Ubah jalur & isi dlc.rpf PC otomatis ke Android", fontSize = 11.sp, color = TextMuted)
                    }
                    Switch(checked = autoPortAndroid, onCheckedChange = { autoPortAndroid = it })
                }

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Auto-Backup sebelum pasang", fontSize = 13.sp, color = TextMain)
                        Text("1 Master Backup ori (file mod tidak ikut dibackup)", fontSize = 11.sp, color = TextMuted)
                    }
                    Switch(checked = autoBackup, onCheckedChange = { autoBackup = it })
                }
            }
        }

        // === KARTU PILIH FILE .OIV ===
        Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("2. Paket Mod (.oiv)", fontWeight = FontWeight.Bold, color = AccentEmerald, fontSize = 14.sp)

                OutlinedButton(
                    onClick = { showOivPicker = true },
                    enabled = !isInstalling,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().height(46.dp)
                ) {
                    Icon(Icons.Filled.InsertDriveFile, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(loadedPkg?.file?.name ?: "Pilih File .oiv dari Penyimpanan")
                }

                parseError?.let { err ->
                    Text(err, color = DangerRed, fontSize = 12.sp)
                }

                loadedPkg?.let { pkg ->
                    val bmp = remember(pkg.metadata.iconBytes) {
                        pkg.metadata.iconBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(CardElevated)
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = "Mod Icon",
                                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(10.dp))
                            )
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(pkg.metadata.name, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = TextMain)
                            Text(
                                "By ${pkg.metadata.author} • v${pkg.metadata.version}",
                                fontSize = 12.sp,
                                color = AccentBlue
                            )
                            if (pkg.metadata.description.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    pkg.metadata.description,
                                    fontSize = 12.sp,
                                    color = TextMuted,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    val addCount = pkg.operations.count { it is OivOp.AddFile }
                    val xmlCount = pkg.operations.count { it is OivOp.XmlEdit || it is OivOp.TextEdit }
                    val delCount = pkg.operations.count { it is OivOp.DeleteFile }
                    val arcNames = pkg.operations.mapNotNull { it.archiveStack.firstOrNull() }.distinct()

                    Text(
                        "Ringkasan: $addCount pasang file • $xmlCount edit XML/teks • $delCount hapus",
                        fontSize = 12.sp,
                        color = AccentEmerald
                    )
                    if (arcNames.isNotEmpty()) {
                        Text(
                            "Arsip tersentuh: ${arcNames.joinToString(", ")}",
                            fontSize = 11.sp,
                            color = TextMuted
                        )
                    }

                    Button(
                        onClick = {
                            isInstalling = true
                            progress = 0f
                            logs = listOf("Memulai pemasangan ${pkg.metadata.name}...")
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        OivEngine.installOiv(
                                            pkg = pkg,
                                            gameRoot = File(gameRootPath),
                                            useModsFolder = useModsFolder,
                                            autoBackup = autoBackup,
                                            autoPortAndroid = autoPortAndroid,
                                            cacheDir = cacheDir,
                                            log = { msg ->
                                                scope.launch { logs = logs + msg }
                                            },
                                            onProgress = { p ->
                                                scope.launch { progress = p }
                                            }
                                        )
                                    }
                                } catch (t: Throwable) {
                                    logs = logs + "[ERROR] ${t.message ?: t.javaClass.simpleName}"
                                } finally {
                                    isInstalling = false
                                }
                            }
                        },
                        enabled = !isInstalling,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(50.dp)
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (isInstalling) "Sedang Memasang..." else "INSTALL OIV SEKARANG",
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }
        }

        // === LOG & PROGRESS ===
        if (isInstalling || logs.isNotEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(14.dp)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Log Proses", fontWeight = FontWeight.Bold, color = AccentBlue, fontSize = 13.sp)
                    if (isInstalling) {
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                            color = AccentEmerald
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 100.dp, max = 260.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF090C10))
                            .padding(10.dp)
                    ) {
                        LazyColumn {
                            items(logs) { line ->
                                val col = when {
                                    line.contains("[ERROR]") -> DangerRed
                                    line.contains("[SUKSES]") -> AccentEmerald
                                    line.contains("[BACKUP]") -> AccentBlue
                                    else -> Color(0xFFD0D7DE)
                                }
                                Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = col)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showOivPicker) {
        FileBrowserDialog(
            title = "Pilih File .oiv",
            startDir = File("/storage/emulated/0/Download"),
            pickFolder = false,
            extensionFilter = ".oiv",
            onDismiss = { showOivPicker = false },
            onSelect = { file ->
                showOivPicker = false
                parseError = null
                loadedPkg = null
                scope.launch {
                    try {
                        val pkg = withContext(Dispatchers.IO) { OivEngine.parseOiv(file) }
                        loadedPkg = pkg
                    } catch (t: Throwable) {
                        parseError = "Gagal membaca .oiv: ${t.message}"
                    }
                }
            }
        )
    }

    if (showFolderPicker) {
        FileBrowserDialog(
            title = "Pilih Folder 'game' GTA V",
            startDir = File(gameRootPath).takeIf { it.isDirectory } ?: File("/storage/emulated/0"),
            pickFolder = true,
            extensionFilter = null,
            onDismiss = { showFolderPicker = false },
            onSelect = { dir ->
                showFolderPicker = false
                val chosen = dir
            if (chosen.name.equals("mods", ignoreCase = true) && chosen.parentFile != null) {
                gameRootPath = chosen.parentFile!!.absolutePath
                useModsFolder = true
            } else {
                gameRootPath = chosen.absolutePath
            }
            }
        )
    }
}

@Composable
private fun BackupTab() {
    val scope = rememberCoroutineScope()
    var masterInfo by remember { mutableStateOf(BackupManager.getMasterBackup()) }
    var installedMods by remember { mutableStateOf(BackupManager.listInstalledMods()) }
    var legacyCount by remember { mutableStateOf(BackupManager.listLegacyBackups().size) }
    var isWorking by remember { mutableStateOf(false) }
    val logs = remember { mutableStateListOf<String>() }

    var confirmUninstallMod by remember { mutableStateOf<InstalledModRecord?>(null) }
    var confirmRestoreAll by remember { mutableStateOf(false) }
    var confirmDeleteMaster by remember { mutableStateOf(false) }

    fun refreshAll() {
        masterInfo = BackupManager.getMasterBackup()
        installedMods = BackupManager.listInstalledMods()
        legacyCount = BackupManager.listLegacyBackups().size
    }

    fun appendLog(msg: String) {
        scope.launch(Dispatchers.Main) {
            logs.add(msg)
        }
    }

    // Dialog konfirmasi Uninstall Mod
    confirmUninstallMod?.let { targetMod ->
        AlertDialog(
            onDismissRequest = { if (!isWorking) confirmUninstallMod = null },
            containerColor = CardDark,
            title = { Text("Uninstall Mod?", color = TextMain, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Hapus '${targetMod.modName}' (${targetMod.createdPaths.size} file baru, ${targetMod.modifiedPaths.size} file diubah)? File ori yang tidak dipakai mod lain akan dikembalikan otomatis.",
                    color = TextMuted,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed),
                    onClick = {
                        val modToRun = targetMod
                        confirmUninstallMod = null
                        isWorking = true
                        logs.clear()
                        scope.launch(Dispatchers.IO) {
                            try {
                                BackupManager.uninstallMod(modToRun) { appendLog(it) }
                            } catch (e: Exception) {
                                appendLog("[ERROR] ${e.message}")
                            } finally {
                                withContext(Dispatchers.Main) {
                                    refreshAll()
                                    isWorking = false
                                }
                            }
                        }
                    }
                ) { Text("Uninstall", color = TextMain) }
            },
            dismissButton = {
                TextButton(onClick = { confirmUninstallMod = null }) {
                    Text("Batal", color = TextMuted)
                }
            }
        )
    }

    // Dialog konfirmasi Restore Semua ke Ori
    if (confirmRestoreAll) {
        AlertDialog(
            onDismissRequest = { if (!isWorking) confirmRestoreAll = false },
            containerColor = CardDark,
            title = { Text("Restore Semua ke Ori?", color = TextMain, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Semua file mod yang terpasang akan dihapus dan seluruh file ori dari Master Backup akan dikembalikan ke game.",
                    color = TextMuted,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald),
                    onClick = {
                        confirmRestoreAll = false
                        isWorking = true
                        logs.clear()
                        scope.launch(Dispatchers.IO) {
                            try {
                                BackupManager.restoreMasterAll { appendLog(it) }
                            } catch (e: Exception) {
                                appendLog("[ERROR] ${e.message}")
                            } finally {
                                withContext(Dispatchers.Main) {
                                    refreshAll()
                                    isWorking = false
                                }
                            }
                        }
                    }
                ) { Text("Restore Ori", color = Color(0xFF052017), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRestoreAll = false }) {
                    Text("Batal", color = TextMuted)
                }
            }
        )
    }

    // Dialog konfirmasi Hapus Master Backup
    if (confirmDeleteMaster) {
        AlertDialog(
            onDismissRequest = { confirmDeleteMaster = false },
            containerColor = CardDark,
            title = { Text("Hapus Master Backup?", color = TextMain, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Cadangan file ori di /DHET_OIV_Backups/master_ori akan dihapus permanen. Lanjutkan?",
                    color = TextMuted,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed),
                    onClick = {
                        confirmDeleteMaster = false
                        BackupManager.deleteMasterBackup()
                        logs.add("[INFO] Master Backup ori telah dihapus.")
                        refreshAll()
                    }
                ) { Text("Hapus", color = TextMain) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteMaster = false }) {
                    Text("Batal", color = TextMuted)
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("MOD TERPASANG & BACKUP", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AccentEmerald)
            OutlinedButton(
                enabled = !isWorking,
                onClick = { refreshAll() }
            ) { Text("Refresh", fontSize = 12.sp) }
        }

        // === KARTU 1: 1 MASTER BACKUP ORI ===
        Card(
            colors = CardDefaults.cardColors(containerColor = CardDark),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1 Master Backup Ori", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextMain)
                val info = masterInfo
                if (info == null) {
                    Text(
                        "Belum ada Master Backup. Cadangan ori akan dibuat otomatis 1 kali saat pertama kali memasang mod (file mod tidak akan ikut dicadangkan).",
                        fontSize = 12.sp,
                        color = TextMuted
                    )
                } else {
                    Text(
                        "Dibuat: ${info.createdDate} • ${info.fileCount} file ori • ${Rpf7Engine.formatBytes(info.totalSize)}",
                        fontSize = 12.sp,
                        color = AccentBlue
                    )
                    Text(
                        "Lokasi: /DHET_OIV_Backups/master_ori",
                        fontSize = 11.sp,
                        color = TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = !isWorking,
                            colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald),
                            onClick = { confirmRestoreAll = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Restore Semua ke Ori", fontSize = 12.sp, color = Color(0xFF052017), fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            enabled = !isWorking,
                            onClick = { confirmDeleteMaster = true }
                        ) {
                            Text("Hapus", fontSize = 12.sp, color = DangerRed)
                        }
                    }
                }

                if (legacyCount > 0) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(CardElevated))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Ditemukan $legacyCount folder backup lama",
                            fontSize = 11.sp,
                            color = TextMuted
                        )
                        TextButton(
                            enabled = !isWorking,
                            onClick = {
                                val n = BackupManager.deleteLegacyBackups()
                                logs.add("[BERSIH] $n folder backup lama dihapus.")
                                refreshAll()
                            }
                        ) {
                            Text("Bersihkan", fontSize = 12.sp, color = DangerRed)
                        }
                    }
                }
            }
        }

        // === KARTU 2: DAFTAR MOD TERPASANG (UNINSTALL) ===
        Text(
            "MOD TERPASANG (${installedMods.size})",
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = TextMuted
        )

        if (installedMods.isEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = CardDark),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "Belum ada mod yang tercatat. Mod yang dipasang lewat tab Installer akan muncul di sini lengkap dengan tombol Uninstall.",
                    fontSize = 12.sp,
                    color = TextMuted,
                    modifier = Modifier.padding(14.dp)
                )
            }
        } else {
            installedMods.forEach { mod ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = CardDark),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).padding(end = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                mod.modName,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = TextMain,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${mod.date} • +${mod.createdPaths.size} file baru, ${mod.modifiedPaths.size} diubah",
                                fontSize = 11.sp,
                                color = TextMuted
                            )
                        }
                        Button(
                            enabled = !isWorking,
                            colors = ButtonDefaults.buttonColors(containerColor = DangerRed),
                            onClick = { confirmUninstallMod = mod }
                        ) {
                            Text("Uninstall", fontSize = 12.sp, color = TextMain, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // === KARTU 3: LOG PROSES ===
        if (logs.isNotEmpty() || isWorking) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF090C10)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (isWorking) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = AccentEmerald)
                            Text("Sedang memproses...", fontSize = 12.sp, color = AccentEmerald)
                        }
                    }
                    logs.forEach { line ->
                        val col = when {
                            line.startsWith("[ERROR]") -> DangerRed
                            line.startsWith("[SELESAI]") || line.startsWith("[RESTORE") -> AccentEmerald
                            line.startsWith("[HAPUS") -> AccentBlue
                            else -> Color(0xFFD0D7DE)
                        }
                        Text(line, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = col)
                    }
                }
            }
        }
    }
}

@Composable
private fun AddonRoadmapTab() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.DirectionsCar, contentDescription = null, tint = AccentEmerald)
                    Spacer(Modifier.width(10.dp))
                    Text("Modul Add-On & Kendaraan (v1.1)", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextMain)
                }
                Text(
                    "Fitur yang sedang disiapkan untuk pembaruan berikutnya:",
                    fontSize = 13.sp,
                    color = TextMuted
                )
                Text("• Install dlc.rpf / ZIP / RAR kendaraan 1 klik + auto-daftar dlclist.xml", fontSize = 13.sp, color = TextMain)
                Text("• Auto-scan vehicles.meta & carvariations.meta (tanpa cek manual)", fontSize = 13.sp, color = TextMain)
                Text("• Mode Tanpa Spawn ID: suntik kendaraan ke lalu lintas NPC (popgroups.ymt) atau auto-convert Add-On ke Replace", fontSize = 13.sp, color = TextMain)
                Text("• Uninstall Add-On bersih beserta entri dlclist.xml", fontSize = 13.sp, color = TextMain)
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = CardDark), shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Info, contentDescription = null, tint = AccentBlue)
                    Spacer(Modifier.width(10.dp))
                    Text("Tentang DHET OIV Installer", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = TextMain)
                }
                Text("Versi: 1.0.0", fontSize = 13.sp, color = TextMuted)
                Text("Engine: Pure Kotlin RPF7 OPEN + OIV assembly.xml Parser", fontSize = 13.sp, color = TextMuted)
                Text(
                    "Mendukung auto-port x64 ke android, rebuild TOC + sorting otomatis, nested RPF, serta backup & restore aman.",
                    fontSize = 12.sp,
                    color = TextMuted
                )
            }
        }
    }
}

@Composable
private fun FileBrowserDialog(
    title: String,
    startDir: File,
    pickFolder: Boolean,
    extensionFilter: String?,
    onDismiss: () -> Unit,
    onSelect: (File) -> Unit
) {
    var currentDir by remember {
        mutableStateOf(if (startDir.isDirectory) startDir else File("/storage/emulated/0"))
    }
    val entries = remember(currentDir) {
        val all = currentDir.listFiles()?.toList() ?: emptyList()
        val dirs = all.filter { it.isDirectory && !it.name.startsWith(".") }.sortedBy { it.name.lowercase() }
        val files = if (pickFolder) emptyList() else all.filter {
            it.isFile && (extensionFilter == null || it.name.lowercase().endsWith(extensionFilter))
        }.sortedBy { it.name.lowercase() }
        dirs + files
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardDark,
        title = {
            Column {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextMain)
                Text(currentDir.absolutePath, fontSize = 11.sp, color = TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                val parent = currentDir.parentFile
                if (parent != null && currentDir.absolutePath != "/storage/emulated/0") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { currentDir = parent }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.ArrowUpward, contentDescription = "Naik", tint = AccentBlue, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(".. (Kembali)", color = AccentBlue, fontSize = 13.sp)
                    }
                }
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 340.dp)) {
                    if (entries.isEmpty()) {
                        item {
                            Text(
                                if (pickFolder) "Tidak ada subfolder di sini." else "Tidak ada file $extensionFilter di folder ini.",
                                color = TextMuted,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(vertical = 16.dp)
                            )
                        }
                    }
                    items(entries, key = { it.absolutePath }) { f ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (f.isDirectory) currentDir = f else onSelect(f)
                                }
                                .padding(vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                if (f.isDirectory) Icons.Filled.Folder else Icons.Filled.InsertDriveFile,
                                contentDescription = null,
                                tint = if (f.isDirectory) AccentBlue else AccentEmerald,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(f.name, color = TextMain, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (f.isFile) {
                                    Text(Rpf7Engine.formatBytes(f.length()), color = TextMuted, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (pickFolder) {
                Button(onClick = { onSelect(currentDir) }) {
                    Text("Pilih Folder Ini")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        }
    )
}
