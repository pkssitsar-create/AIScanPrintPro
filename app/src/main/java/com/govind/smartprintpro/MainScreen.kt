package com.govind.smartprintpro

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ScanModeType {
    NORMAL_DOC,
    BOOK_SPREAD,
    ID_CARD_2IN1
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    incomingUris: List<Uri>,
    onClearIncoming: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()

    val scanEngine = remember { ScanAndPrintEngine(context) }
    val printerEngine = remember { PrinterDiscoveryEngine(context) }
    val scanState by printerEngine.scanState.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) } // 0=Home, 1=My Docs (Folders), 2=Studio, 3=Print & Setup
    var folders by remember { mutableStateOf<List<DocumentFolder>>(emptyList()) }
    var activeFolder by remember { mutableStateOf<DocumentFolder?>(null) }
    var activePageIndex by remember { mutableIntStateOf(0) }
    var selectedPrinter by remember { mutableStateOf<DiscoveredPrinter?>(null) }
    var printSettings by remember { mutableStateOf(PrintSettings()) }
    var showPrinterSheet by remember { mutableStateOf(false) }
    var currentScanMode by remember { mutableStateOf(ScanModeType.NORMAL_DOC) }
    var appendToExistingFolderId by remember { mutableStateOf<String?>(null) }
    var renameDialogFolder by remember { mutableStateOf<DocumentFolder?>(null) }
    var renameText by remember { mutableStateOf("") }
    var manualIpInput by remember { mutableStateOf("") }
    var isPrinting by remember { mutableStateOf(false) }

    suspend fun refreshFolders(selectFolderId: String? = null) {
        val loaded = scanEngine.loadAllFolders()
        folders = loaded
        if (selectFolderId != null) {
            activeFolder = loaded.find { it.folderId == selectFolderId }
        } else if (activeFolder != null) {
            activeFolder = loaded.find { it.folderId == activeFolder?.folderId }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        scope.launch { printerEngine.startFullScan() }
    }

    LaunchedEffect(Unit) {
        val perms = buildList {
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }.toTypedArray()
        permissionLauncher.launch(perms)
        refreshFolders()
    }

    LaunchedEffect(incomingUris) {
        if (incomingUris.isNotEmpty()) {
            val imported = scanEngine.importUrisToPages(incomingUris)
            if (imported.isNotEmpty()) {
                val fId = "doc_${System.currentTimeMillis()}"
                val fTitle = "Import_${SimpleDateFormat("ddMMM_HHmm", Locale.getDefault()).format(Date())}"
                val saved = scanEngine.savePagesToFolder(fId, fTitle, imported)
                refreshFolders(saved.folderId)
                activePageIndex = 0
                selectedTab = 1
                Toast.makeText(context, "नए फ़ोल्डर में ${imported.size} पेज सेव हो गए!", Toast.LENGTH_SHORT).show()
            }
            onClearIncoming()
        }
    }

    val scannerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val scanResult = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
            val scannedUris = scanResult?.pages?.map { it.imageUri } ?: emptyList()
            if (scannedUris.isNotEmpty()) {
                scope.launch {
                    val processedPages = when (currentScanMode) {
                        ScanModeType.BOOK_SPREAD -> scanEngine.splitBookSpreadToTwoPages(scannedUris)
                        ScanModeType.ID_CARD_2IN1 -> scanEngine.importUrisToPages(scannedUris).mapIndexed { i, p ->
                            p.copy(title = if (i == 0) "ID Front" else "ID Back", filter = FilterMode.MAGIC_COLOR)
                        }
                        ScanModeType.NORMAL_DOC -> scanEngine.importUrisToPages(scannedUris)
                    }

                    val targetId = appendToExistingFolderId ?: "doc_${System.currentTimeMillis()}"
                    val targetTitle = activeFolder?.takeIf { it.folderId == targetId }?.title
                        ?: when (currentScanMode) {
                            ScanModeType.BOOK_SPREAD -> "Book_${SimpleDateFormat("ddMMM_HHmm", Locale.getDefault()).format(Date())}"
                            ScanModeType.ID_CARD_2IN1 -> "ID_Card_${SimpleDateFormat("ddMMM_HHmm", Locale.getDefault()).format(Date())}"
                            ScanModeType.NORMAL_DOC -> "Doc_${SimpleDateFormat("ddMMM_HHmm", Locale.getDefault()).format(Date())}"
                        }

                    val updatedFolder = scanEngine.savePagesToFolder(targetId, targetTitle, processedPages)
                    refreshFolders(updatedFolder.folderId)
                    if (currentScanMode == ScanModeType.ID_CARD_2IN1) {
                        printSettings = printSettings.copy(paperSize = PaperSize.ID_CARD)
                    }
                    appendToExistingFolderId = null
                    activePageIndex = (updatedFolder.pages.lastIndex).coerceAtLeast(0)
                    selectedTab = 1 // Open Folder View with Blank '+' Sheet ready!
                }
            }
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val imported = scanEngine.importUrisToPages(uris)
                if (imported.isNotEmpty()) {
                    val targetId = appendToExistingFolderId ?: "doc_${System.currentTimeMillis()}"
                    val targetTitle = activeFolder?.takeIf { it.folderId == targetId }?.title
                        ?: "Files_${SimpleDateFormat("ddMMM_HHmm", Locale.getDefault()).format(Date())}"
                    val updatedFolder = scanEngine.savePagesToFolder(targetId, targetTitle, imported)
                    refreshFolders(updatedFolder.folderId)
                    appendToExistingFolderId = null
                    selectedTab = 1
                }
            }
        }
    }

    fun launchScanner(mode: ScanModeType, existingFolderId: String? = null) {
        if (activity == null) return
        currentScanMode = mode
        appendToExistingFolderId = existingFolderId
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(if (mode == ScanModeType.ID_CARD_2IN1) 2 else 30)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()

        GmsDocumentScanning.getClient(options)
            .getStartScanIntent(activity)
            .addOnSuccessListener { intentSender ->
                scannerLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
            }
            .addOnFailureListener {
                filePickerLauncher.launch(arrayOf("image/*", "application/pdf"))
            }
    }

    val bgDark = Color(0xFF090D16)
    val cardDark = Color(0xFF131B2E)
    val accentBlue = Color(0xFF38BDF8)
    val accentGold = Color(0xFFF59E0B)

    Scaffold(
        containerColor = bgDark,
        topBar = {
            Surface(color = cardDark, shadowElevation = 4.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF1E3A8A),
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.DocumentScanner,
                                    contentDescription = null,
                                    tint = accentBlue,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "AI Scan & Print",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 17.sp,
                                    maxLines = 1
                                )
                                Spacer(Modifier.width(6.dp))
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = accentGold
                                ) {
                                    Text(
                                        "PRO",
                                        color = Color(0xFF0F172A),
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 10.sp,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = selectedPrinter?.name ?: "Select Printer (Wi-Fi / OTG / BT / Remote)",
                                fontSize = 11.sp,
                                color = if (selectedPrinter != null) Color(0xFF4ADE80) else Color(0xFF94A3B8),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable {
                                    showPrinterSheet = true
                                    scope.launch { printerEngine.startFullScan() }
                                }
                            )
                        }
                    }
                    FilledTonalIconButton(
                        onClick = {
                            showPrinterSheet = true
                            scope.launch { printerEngine.startFullScan() }
                        },
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = Color(0xFF1E293B)
                        )
                    ) {
                        Icon(
                            Icons.Rounded.Print,
                            contentDescription = "Select Printer",
                            tint = if (selectedPrinter != null) Color(0xFF4ADE80) else accentBlue
                        )
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar(containerColor = cardDark, tonalElevation = 8.dp) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                    label = { Text("Home", fontSize = 11.sp, maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = accentBlue,
                        selectedTextColor = accentBlue,
                        unselectedIconColor = Color(0xFF94A3B8),
                        unselectedTextColor = Color(0xFF94A3B8),
                        indicatorColor = Color(0xFF1E293B)
                    )
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.Folder, contentDescription = null) },
                    label = { Text("My Docs (${folders.size})", fontSize = 11.sp, maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = accentBlue,
                        selectedTextColor = accentBlue,
                        unselectedIconColor = Color(0xFF94A3B8),
                        unselectedTextColor = Color(0xFF94A3B8),
                        indicatorColor = Color(0xFF1E293B)
                    )
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Rounded.AutoFixHigh, contentDescription = null) },
                    label = { Text("Studio", fontSize = 11.sp, maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = accentBlue,
                        selectedTextColor = accentBlue,
                        unselectedIconColor = Color(0xFF94A3B8),
                        unselectedTextColor = Color(0xFF94A3B8),
                        indicatorColor = Color(0xFF1E293B)
                    )
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = {
                        selectedTab = 3
                        scope.launch { printerEngine.startFullScan() }
                    },
                    icon = { Icon(Icons.Rounded.Print, contentDescription = null) },
                    label = { Text("Print & Setup", fontSize = 11.sp, maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = accentBlue,
                        selectedTextColor = accentBlue,
                        unselectedIconColor = Color(0xFF94A3B8),
                        unselectedTextColor = Color(0xFF94A3B8),
                        indicatorColor = Color(0xFF1E293B)
                    )
                )
            }
        }
    ) { padding ->
        val currentPages = activeFolder?.pages ?: emptyList()

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (selectedTab) {
                0 -> HomeDashboardTab(
                    foldersCount = folders.size,
                    selectedPrinter = selectedPrinter,
                    onScanDoc = { launchScanner(ScanModeType.NORMAL_DOC, null) },
                    onScanBook = { launchScanner(ScanModeType.BOOK_SPREAD, null) },
                    onScanIdCard = { launchScanner(ScanModeType.ID_CARD_2IN1, null) },
                    onImportFiles = {
                        appendToExistingFolderId = null
                        filePickerLauncher.launch(arrayOf("image/*", "application/pdf"))
                    },
                    onOpenPrinters = {
                        showPrinterSheet = true
                        scope.launch { printerEngine.startFullScan() }
                    },
                    onOpenLibrary = {
                        activeFolder = null
                        selectedTab = 1
                    }
                )

                1 -> DocumentLibraryTab(
                    folders = folders,
                    openedFolder = activeFolder,
                    onOpenFolder = { folder ->
                        activeFolder = folder
                        activePageIndex = 0
                    },
                    onBackToFolderList = { activeFolder = null },
                    onNewFolderScan = { launchScanner(ScanModeType.NORMAL_DOC, null) },
                    onTapBlankSheetAddPage = { folderId ->
                        launchScanner(ScanModeType.NORMAL_DOC, folderId)
                    },
                    onTapPageOpenStudio = { idx ->
                        activePageIndex = idx
                        selectedTab = 2
                    },
                    onRenameFolder = { folder ->
                        renameDialogFolder = folder
                        renameText = folder.title
                    },
                    onDeleteFolder = { folder ->
                        scope.launch {
                            scanEngine.deleteFolder(folder.folderId)
                            if (activeFolder?.folderId == folder.folderId) activeFolder = null
                            refreshFolders()
                        }
                    },
                    onShareFolderPdf = { folder ->
                        scope.launch {
                            val pdf = scanEngine.generatePdfFile(folder.pages, printSettings)
                            scanEngine.shareFile(pdf, "application/pdf")
                        }
                    },
                    onPrintFolder = { folder ->
                        activeFolder = folder
                        selectedTab = 3
                    }
                )

                2 -> StudioEditorTab(
                    pages = currentPages,
                    activeIndex = activePageIndex,
                    scanEngine = scanEngine,
                    onSelectIndex = { activePageIndex = it },
                    onUpdatePage = { idx, updated ->
                        val folder = activeFolder ?: return@StudioEditorTab
                        val updatedList = folder.pages.toMutableList().apply { set(idx, updated) }
                        activeFolder = folder.copy(pages = updatedList)
                    },
                    onDeletePage = { idx ->
                        val folder = activeFolder ?: return@StudioEditorTab
                        val pageToRemove = folder.pages.getOrNull(idx) ?: return@StudioEditorTab
                        scope.launch {
                            scanEngine.deleteSinglePageFromFolder(pageToRemove)
                            refreshFolders(folder.folderId)
                            activePageIndex = 0
                        }
                    },
                    onAddMoreToThisFolder = {
                        launchScanner(ScanModeType.NORMAL_DOC, activeFolder?.folderId)
                    },
                    onSaveJpgToGallery = { page ->
                        scope.launch {
                            val ok = scanEngine.saveImageToGallery(page)
                            if (ok) Toast.makeText(context, "Gallery में JPG सेव हो गया!", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onExportPdf = {
                        scope.launch {
                            val pdf = scanEngine.generatePdfFile(currentPages, printSettings)
                            scanEngine.shareFile(pdf, "application/pdf")
                        }
                    },
                    onGoToPrint = {
                        selectedTab = 3
                        scope.launch { printerEngine.startFullScan() }
                    }
                )

                3 -> PrintCenterTab(
                    pages = currentPages,
                    folderTitle = activeFolder?.title ?: "No Folder Selected",
                    selectedPrinter = selectedPrinter,
                    settings = printSettings,
                    isPrinting = isPrinting,
                    onUpdateSettings = { printSettings = it },
                    onOpenAllPrinterModes = { showPrinterSheet = true },
                    onExecutePrint = {
                        val target = selectedPrinter
                        if (target == null) {
                            showPrinterSheet = true
                        } else if (currentPages.isEmpty()) {
                            Toast.makeText(context, "पहले My Docs में जाकर कोई डॉक्यूमेंट फ़ोल्डर खोलें", Toast.LENGTH_SHORT).show()
                        } else if (target.id == "system_print" || target.id == "remote_print") {
                            scope.launch {
                                val pdf = scanEngine.generatePdfFile(currentPages, printSettings)
                                if (target.id == "remote_print") {
                                    scanEngine.shareFile(pdf, "application/pdf")
                                } else {
                                    launchAndroidSystemPrint(context, pdf)
                                }
                            }
                        } else {
                            scope.launch {
                                isPrinting = true
                                val res = scanEngine.sendDirectPrintJob(target, currentPages, printSettings)
                                isPrinting = false
                                res.onSuccess { msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }.onFailure { err ->
                                    Toast.makeText(context, err.message, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                )
            }
        }
    }

    // Rename Folder Dialog
    renameDialogFolder?.let { folder ->
        AlertDialog(
            onDismissRequest = { renameDialogFolder = null },
            containerColor = cardDark,
            title = { Text("Rename Document Folder", color = Color.White, fontSize = 16.sp) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    )
                )
            },
            confirmButton = {
                Button(onClick = {
                    val clean = renameText.trim()
                    if (clean.isNotEmpty()) {
                        scope.launch {
                            scanEngine.renameFolder(folder.folderId, clean)
                            refreshFolders(folder.folderId)
                        }
                    }
                    renameDialogFolder = null
                }) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameDialogFolder = null }) {
                    Text("Cancel", color = Color(0xFF94A3B8))
                }
            }
        )
    }

    // Full PrinterShare-Style Connection Sheet
    if (showPrinterSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPrinterSheet = false },
            containerColor = cardDark
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 28.dp)
            ) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Select Printer Connection",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp
                        )
                        IconButton(onClick = { scope.launch { printerEngine.startFullScan() } }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Scan Again", tint = accentBlue)
                        }
                    }
                }

                item {
                    ConnectionOptionCard(
                        title = "Nearby Wi-Fi Printers",
                        subtitle = "HP LaserJet, Epson EcoTank, Canon नेटवर्क स्कैन",
                        icon = Icons.Rounded.Wifi,
                        tint = Color(0xFF38BDF8),
                        onClick = {
                            scope.launch { printerEngine.startFullScan() }
                            Toast.makeText(context, "Wi-Fi प्रिंटर खोजे जा रहे हैं...", Toast.LENGTH_SHORT).show()
                        }
                    )
                }

                item {
                    ConnectionOptionCard(
                        title = "USB OTG Direct Cable",
                        subtitle = "OTG केबल से सीधे जुड़े प्रिंटर को खोजें",
                        icon = Icons.Rounded.Usb,
                        tint = Color(0xFF4ADE80),
                        onClick = {
                            scope.launch { printerEngine.startFullScan() }
                            Toast.makeText(context, "USB OTG पोर्ट चेक किया जा रहा है...", Toast.LENGTH_SHORT).show()
                        }
                    )
                }

                item {
                    ConnectionOptionCard(
                        title = "Bluetooth Printers",
                        subtitle = "पेयर्ड थर्मल / पोर्टेबल ब्लूटूथ प्रिंटर चुनें",
                        icon = Icons.Rounded.Bluetooth,
                        tint = Color(0xFFF59E0B),
                        onClick = {
                            scope.launch { printerEngine.startFullScan() }
                            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            })
                        }
                    )
                }

                item {
                    ConnectionOptionCard(
                        title = "Wi-Fi Direct / Printer Hotspot",
                        subtitle = "बिना राउटर के सीधे प्रिंटर के Wi-Fi से जुड़ें",
                        icon = Icons.Rounded.WifiTethering,
                        tint = Color(0xFFC084FC),
                        onClick = {
                            context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            })
                        }
                    )
                }

                item {
                    ConnectionOptionCard(
                        title = "Remote Share (PC / दूर से प्रिंट)",
                        subtitle = "ऑफिस के कंप्यूटर / WhatsApp / Email पर भेजकर प्रिंट करें",
                        icon = Icons.Rounded.CloudUpload,
                        tint = Color(0xFFF472B6),
                        onClick = {
                            selectedPrinter = DiscoveredPrinter(
                                id = "remote_print",
                                name = "Remote Share (PC / Cloud)",
                                address = "Remote Device",
                                type = ConnectionType.WIFI,
                                port = 0
                            )
                            showPrinterSheet = false
                        }
                    )
                }

                item {
                    ConnectionOptionCard(
                        title = "System Print Service (HP / Epson / Mopria)",
                        subtitle = "फोन की इन-बिल्ट प्रिंट सर्विस से सभी प्रिंटर चलाएं",
                        icon = Icons.Rounded.Print,
                        tint = Color(0xFF2DD4BF),
                        onClick = {
                            selectedPrinter = DiscoveredPrinter(
                                id = "system_print",
                                name = "Android System Print Service",
                                address = "System Spooler",
                                type = ConnectionType.WIFI,
                                port = 0
                            )
                            showPrinterSheet = false
                        }
                    )
                }

                item {
                    HorizontalDivider(color = Color(0xFF1E293B), modifier = Modifier.padding(vertical = 4.dp))
                    PrinterListSection(
                        scanState = scanState,
                        selectedPrinter = selectedPrinter,
                        manualIp = manualIpInput,
                        onManualIpChange = { manualIpInput = it },
                        onScanIp = { ip -> scope.launch { printerEngine.startFullScan(ip) } },
                        onSelect = {
                            selectedPrinter = it
                            showPrinterSheet = false
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun DocumentLibraryTab(
    folders: List<DocumentFolder>,
    openedFolder: DocumentFolder?,
    onOpenFolder: (DocumentFolder) -> Unit,
    onBackToFolderList: () -> Unit,
    onNewFolderScan: () -> Unit,
    onTapBlankSheetAddPage: (String) -> Unit,
    onTapPageOpenStudio: (Int) -> Unit,
    onRenameFolder: (DocumentFolder) -> Unit,
    onDeleteFolder: (DocumentFolder) -> Unit,
    onShareFolderPdf: (DocumentFolder) -> Unit,
    onPrintFolder: (DocumentFolder) -> Unit
) {
    if (openedFolder == null) {
        // Level 1: List of Saved Document Folders
        Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("My Saved Folders (${folders.size})", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Button(
                    onClick = onNewFolderScan,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New Scan", fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(10.dp))

            if (folders.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = Color(0xFF475569), modifier = Modifier.size(64.dp))
                        Spacer(Modifier.height(10.dp))
                        Text("अभी कोई डॉक्यूमेंट फ़ोल्डर सेव नहीं है", color = Color(0xFF94A3B8))
                        Spacer(Modifier.height(14.dp))
                        Button(onClick = onNewFolderScan, shape = RoundedCornerShape(10.dp)) {
                            Text("पहला डॉक्यूमेंट स्कैन करें")
                        }
                    }
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(folders) { folder ->
                        Card(
                            onClick = { onOpenFolder(folder) },
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF131B2E)),
                            border = BorderStroke(1.dp, Color(0xFF1E293B)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = Color(0xFF1E3A8A),
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Rounded.Folder, contentDescription = null, tint = Color(0xFF38BDF8))
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(folder.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                                    Text("${folder.pages.size} Page(s) • Tap to open", color = Color(0xFF94A3B8), fontSize = 12.sp)
                                }
                                IconButton(onClick = { onRenameFolder(folder) }) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "Rename", tint = Color(0xFF94A3B8), modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { onDeleteFolder(folder) }) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Delete", tint = Color(0xFFF87171), modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    } else {
        // Level 2: Inside a Document Folder (Scanned Pages + Blank '+' Sheet for Continuous Scan!)
        Column(modifier = Modifier.fillMaxSize().padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    IconButton(onClick = onBackToFolderList) {
                        Icon(Icons.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                    Column {
                        Text(openedFolder.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1)
                        Text("${openedFolder.pages.size} Pages inside folder", color = Color(0xFF94A3B8), fontSize = 12.sp)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        onClick = { onShareFolderPdf(openedFolder) },
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF1E293B)
                    ) {
                        Text("PDF", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp))
                    }
                    Surface(
                        onClick = { onPrintFolder(openedFolder) },
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF2563EB)
                    ) {
                        Text("Print", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp))
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Grid of Pages + Final Blank Sheet Card ('+ Add Next Page')
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(openedFolder.pages.size) { idx ->
                    val page = openedFolder.pages[idx]
                    Card(
                        onClick = { onTapPageOpenStudio(idx) },
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF131B2E)),
                        border = BorderStroke(1.dp, Color(0xFF1E293B)),
                        modifier = Modifier.height(195.dp)
                    ) {
                        Column(modifier = Modifier.fillMaxSize().padding(8.dp)) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .background(Color(0xFF090D16), RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                val thumb by produceState<Bitmap?>(initialValue = null, page) {
                                    value = android.graphics.BitmapFactory.decodeFile(page.uri.path)
                                }
                                thumb?.let {
                                    Image(
                                        bitmap = it.asImageBitmap(),
                                        contentDescription = page.title,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize().padding(4.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Page ${idx + 1}",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                // Blank Sheet Card ('+ Add Next Page') for Continuous Scanning!
                item {
                    Card(
                        onClick = { onTapBlankSheetAddPage(openedFolder.folderId) },
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                        border = BorderStroke(2.dp, Color(0xFF38BDF8)),
                        modifier = Modifier.height(195.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(12.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = Color(0xFF1E3A8A),
                                modifier = Modifier.size(50.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.Add, contentDescription = "Add Page", tint = Color(0xFF38BDF8), modifier = Modifier.size(30.dp))
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "+ Scan Next Page",
                                color = Color(0xFF38BDF8),
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                "खाली शीट पर टैप करें",
                                color = Color(0xFF94A3B8),
                                fontSize = 11.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionOptionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    tint: Color,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = tint.copy(alpha = 0.16f),
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
                Text(subtitle, color = Color(0xFF94A3B8), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Color(0xFF64748B))
        }
    }
}

private fun launchAndroidSystemPrint(context: Context, pdfFile: File) {
    val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
    val jobName = "AI_Scan_Print_${System.currentTimeMillis()}"
    printManager.print(
        jobName,
        object : android.print.PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes?,
                cancellationSignal: android.os.CancellationSignal?,
                callback: LayoutResultCallback?,
                extras: android.os.Bundle?
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback?.onLayoutCancelled()
                    return
                }
                val info = android.print.PrintDocumentInfo.Builder(pdfFile.name)
                    .setContentType(android.print.PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .build()
                callback?.onLayoutFinished(info, true)
            }

            override fun onWrite(
                pages: Array<out android.print.PageRange>?,
                destination: android.os.ParcelFileDescriptor?,
                cancellationSignal: android.os.CancellationSignal?,
                callback: WriteResultCallback?
            ) {
                try {
                    pdfFile.inputStream().use { input ->
                        java.io.FileOutputStream(destination?.fileDescriptor).use { output ->
                            input.copyTo(output)
                        }
                    }
                    callback?.onWriteFinished(arrayOf(android.print.PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    callback?.onWriteFailed(e.message)
                }
            }
        },
        null
    )
}

@Composable
private fun HomeDashboardTab(
    foldersCount: Int,
    selectedPrinter: DiscoveredPrinter?,
    onScanDoc: () -> Unit,
    onScanBook: () -> Unit,
    onScanIdCard: () -> Unit,
    onImportFiles: () -> Unit,
    onOpenPrinters: () -> Unit,
    onOpenLibrary: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF1E40AF), Color(0xFF0369A1))
                            )
                        )
                        .padding(18.dp)
                ) {
                    Column {
                        Text(
                            "Smart Document, Book & ID Scanner",
                            color = Color.White,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "ऑटो एज क्रॉप, बुक 2-पेज स्प्लिट, फोल्डर सेव और सीधे Wi-Fi / USB OTG / Bluetooth / Remote प्रिंट।",
                            color = Color(0xFFDBEAFE),
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = onScanDoc,
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                        ) {
                            Icon(Icons.Rounded.CameraAlt, contentDescription = null, tint = Color(0xFF1E40AF))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Start Document Scan",
                                color = Color(0xFF1E40AF),
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 15.sp,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                QuickActionTile(
                    title = "Book Mode (2-Page)",
                    subtitle = "बायाँ + दायाँ पेज अलग",
                    icon = Icons.Rounded.MenuBook,
                    tint = Color(0xFF38BDF8),
                    modifier = Modifier.weight(1f),
                    onClick = onScanBook
                )
                QuickActionTile(
                    title = "ID Card (2-in-1)",
                    subtitle = "Front + Back on A4",
                    icon = Icons.Rounded.Badge,
                    tint = Color(0xFFF59E0B),
                    modifier = Modifier.weight(1f),
                    onClick = onScanIdCard
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                QuickActionTile(
                    title = "My Docs ($foldersCount)",
                    subtitle = "Saved Folders & +Sheet",
                    icon = Icons.Rounded.Folder,
                    tint = Color(0xFFC084FC),
                    modifier = Modifier.weight(1f),
                    onClick = onOpenLibrary
                )
                QuickActionTile(
                    title = "Select Printer",
                    subtitle = selectedPrinter?.name ?: "Wi-Fi, OTG, BT, Remote",
                    icon = Icons.Rounded.Print,
                    tint = Color(0xFF4ADE80),
                    modifier = Modifier.weight(1f),
                    onClick = onOpenPrinters
                )
            }
        }

        item {
            QuickActionTile(
                title = "Import PDF or Photo",
                subtitle = "फोन की फाइलों से PDF या फोटो इम्पोर्ट करें",
                icon = Icons.Rounded.UploadFile,
                tint = Color(0xFF2DD4BF),
                modifier = Modifier.fillMaxWidth(),
                onClick = onImportFiles
            )
        }
    }
}

@Composable
private fun QuickActionTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF131B2E)),
        border = BorderStroke(1.dp, Color(0xFF1E293B)),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = tint.copy(alpha = 0.15f),
                modifier = Modifier.size(38.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                title,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                color = Color(0xFF94A3B8),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StudioEditorTab(
    pages: List<ScannedPage>,
    activeIndex: Int,
    scanEngine: ScanAndPrintEngine,
    onSelectIndex: (Int) -> Unit,
    onUpdatePage: (Int, ScannedPage) -> Unit,
    onDeletePage: (Int) -> Unit,
    onAddMoreToThisFolder: () -> Unit,
    onSaveJpgToGallery: (ScannedPage) -> Unit,
    onExportPdf: () -> Unit,
    onGoToPrint: () -> Unit
) {
    if (pages.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                Icon(Icons.Rounded.DocumentScanner, contentDescription = null, tint = Color(0xFF475569), modifier = Modifier.size(64.dp))
                Spacer(Modifier.height(12.dp))
                Text("पहले My Docs से कोई फ़ोल्डर खोलें या नया स्कैन करें", color = Color(0xFF94A3B8))
                Spacer(Modifier.height(16.dp))
                Button(onClick = onAddMoreToThisFolder, shape = RoundedCornerShape(12.dp)) {
                    Text("Scan Now", maxLines = 1)
                }
            }
        }
        return
    }

    val safeIndex = activeIndex.coerceIn(0, pages.lastIndex)
    val currentPage = pages[safeIndex]
    val previewBitmap by produceState<Bitmap?>(initialValue = null, currentPage) {
        value = scanEngine.applyFilterAndTransform(currentPage)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF131B2E)),
            border = BorderStroke(1.dp, Color(0xFF1E293B)),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                previewBitmap?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = currentPage.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp)
                    )
                } ?: CircularProgressIndicator(color = Color(0xFF38BDF8))

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF090D16).copy(alpha = 0.85f),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                ) {
                    Text(
                        "Page ${safeIndex + 1}/${pages.size} • ${currentPage.filter.label}",
                        color = Color.White,
                        fontSize = 11.sp,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                ) {
                    Surface(
                        onClick = {
                            onUpdatePage(safeIndex, currentPage.copy(rotation = (currentPage.rotation + 90) % 360))
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF090D16).copy(alpha = 0.85f)
                    ) {
                        Icon(
                            Icons.Rounded.RotateRight,
                            contentDescription = "Rotate",
                            tint = Color.White,
                            modifier = Modifier.padding(7.dp).size(18.dp)
                        )
                    }
                    Surface(
                        onClick = { onDeletePage(safeIndex) },
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF090D16).copy(alpha = 0.85f)
                    ) {
                        Icon(
                            Icons.Rounded.Delete,
                            contentDescription = "Delete",
                            tint = Color(0xFFF87171),
                            modifier = Modifier.padding(7.dp).size(18.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(FilterMode.entries) { mode ->
                val isSelected = currentPage.filter == mode
                Surface(
                    onClick = { onUpdatePage(safeIndex, currentPage.copy(filter = mode)) },
                    shape = RoundedCornerShape(8.dp),
                    color = if (isSelected) Color(0xFF38BDF8) else Color(0xFF1E293B)
                ) {
                    Text(
                        mode.label,
                        color = if (isSelected) Color(0xFF090D16) else Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            }
        }

        if (pages.size > 1) {
            Spacer(Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(pages.size) { idx ->
                    val isSel = idx == safeIndex
                    Surface(
                        onClick = { onSelectIndex(idx) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (isSel) Color(0xFF2563EB) else Color(0xFF1E293B)
                    ) {
                        Text(
                            "P${idx + 1}",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                onClick = onAddMoreToThisFolder,
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF1E293B),
                border = BorderStroke(1.dp, Color(0xFF334155)),
                modifier = Modifier.weight(0.9f).height(44.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Add", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }

            Surface(
                onClick = { onSaveJpgToGallery(currentPage) },
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF1E293B),
                border = BorderStroke(1.dp, Color(0xFF334155)),
                modifier = Modifier.weight(1f).height(44.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp)
                ) {
                    Icon(Icons.Rounded.Image, contentDescription = null, tint = Color(0xFF4ADE80), modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("JPG", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }

            Surface(
                onClick = onExportPdf,
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF1E293B),
                border = BorderStroke(1.dp, Color(0xFF334155)),
                modifier = Modifier.weight(1f).height(44.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp)
                ) {
                    Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, tint = Color(0xFF38BDF8), modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("PDF", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }

            Surface(
                onClick = onGoToPrint,
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF2563EB),
                modifier = Modifier.weight(1.1f).height(44.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp)
                ) {
                    Icon(Icons.Rounded.Print, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Print", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun PrintCenterTab(
    pages: List<ScannedPage>,
    folderTitle: String,
    selectedPrinter: DiscoveredPrinter?,
    settings: PrintSettings,
    isPrinting: Boolean,
    onUpdateSettings: (PrintSettings) -> Unit,
    onOpenAllPrinterModes: () -> Unit,
    onExecutePrint: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("1. Selected Printer", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Button(
                    onClick = onOpenAllPrinterModes,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text("Change / All Modes", fontSize = 12.sp, maxLines = 1)
                }
            }
            Spacer(Modifier.height(8.dp))
            Card(
                onClick = onOpenAllPrinterModes,
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Rounded.Print,
                        contentDescription = null,
                        tint = if (selectedPrinter != null) Color(0xFF4ADE80) else Color(0xFF38BDF8)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            selectedPrinter?.name ?: "Tap to choose Wi-Fi / USB OTG / Bluetooth / Remote",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            "Active Folder: $folderTitle (${pages.size} Pages)",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp
                        )
                    }
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Color(0xFF94A3B8))
                }
            }
        }

        item {
            Text("2. Page Setup & Alignment (पेज सेटिंग)", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.height(8.dp))
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF131B2E)),
                border = BorderStroke(1.dp, Color(0xFF1E293B))
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Copies (कॉपी)", color = Color.White, fontSize = 14.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = {
                                if (settings.copies > 1) onUpdateSettings(settings.copy(copies = settings.copies - 1))
                            }) {
                                Icon(Icons.Rounded.RemoveCircleOutline, contentDescription = null, tint = Color.White)
                            }
                            Text("${settings.copies}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            IconButton(onClick = {
                                onUpdateSettings(settings.copy(copies = settings.copies + 1))
                            }) {
                                Icon(Icons.Rounded.AddCircleOutline, contentDescription = null, tint = Color.White)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Color Mode", color = Color.White, fontSize = 14.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ChoiceChipPill("Color", settings.isColor) { onUpdateSettings(settings.copy(isColor = true)) }
                            ChoiceChipPill("B&W", !settings.isColor) { onUpdateSettings(settings.copy(isColor = false)) }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Orientation", color = Color.White, fontSize = 14.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PageOrientation.entries.forEach { ori ->
                                ChoiceChipPill(ori.label, settings.orientation == ori) {
                                    onUpdateSettings(settings.copy(orientation = ori))
                                }
                            }
                        }
                    }

                    Text("Paper Size (पेज साइज़)", color = Color.White, fontSize = 14.sp)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(PaperSize.entries) { size ->
                            ChoiceChipPill(size.label, settings.paperSize == size) {
                                onUpdateSettings(settings.copy(paperSize = size))
                            }
                        }
                    }

                    Text("Scaling & Margins", color = Color.White, fontSize = 14.sp)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(PageScaling.entries) { scale ->
                            ChoiceChipPill(scale.label, settings.scaling == scale) {
                                onUpdateSettings(settings.copy(scaling = scale))
                            }
                        }
                    }

                    Text(
                        "Page Alignment (${settings.alignment.label})",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    val rows = listOf(
                        listOf(PageAlignment.TOP_LEFT, PageAlignment.TOP_CENTER, PageAlignment.TOP_RIGHT),
                        listOf(PageAlignment.CENTER_LEFT, PageAlignment.CENTER, PageAlignment.CENTER_RIGHT),
                        listOf(PageAlignment.BOTTOM_LEFT, PageAlignment.BOTTOM_CENTER, PageAlignment.BOTTOM_RIGHT)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        rows.forEach { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                rowItems.forEach { alignOpt ->
                                    val isSel = settings.alignment == alignOpt
                                    Surface(
                                        onClick = { onUpdateSettings(settings.copy(alignment = alignOpt)) },
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (isSel) Color(0xFF38BDF8) else Color(0xFF1E293B),
                                        border = BorderStroke(1.dp, if (isSel) Color(0xFF38BDF8) else Color(0xFF334155)),
                                        modifier = Modifier.weight(1f).height(38.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                alignOpt.shortLabel,
                                                color = if (isSel) Color(0xFF090D16) else Color.White,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 11.sp,
                                                textAlign = TextAlign.Center,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Button(
                onClick = onExecutePrint,
                enabled = !isPrinting,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
            ) {
                if (isPrinting) {
                    CircularProgressIndicator(color = Color.White, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Sending to Printer...", fontWeight = FontWeight.Bold, maxLines = 1)
                } else {
                    Icon(Icons.Rounded.Print, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "PRINT ${pages.size} PAGE(S) NOW",
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 16.sp,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun ChoiceChipPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(9.dp),
        color = if (selected) Color(0xFF38BDF8) else Color(0xFF1E293B)
    ) {
        Text(
            label,
            color = if (selected) Color(0xFF090D16) else Color.White,
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun PrinterListSection(
    scanState: PrinterScanState,
    selectedPrinter: DiscoveredPrinter?,
    manualIp: String,
    onManualIpChange: (String) -> Unit,
    onScanIp: (String) -> Unit,
    onSelect: (DiscoveredPrinter) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (scanState) {
            is PrinterScanState.Scanning -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Color(0xFF38BDF8))
                    Spacer(Modifier.width(10.dp))
                    Text("Wi-Fi, mDNS, OTG और Bluetooth प्रिंटर खोजे जा रहे हैं...", color = Color(0xFFCBD5E1), fontSize = 12.sp)
                }
            }
            is PrinterScanState.Found -> {
                scanState.printers.forEach { printer ->
                    val isSelected = selectedPrinter?.id == printer.id
                    Card(
                        onClick = { onSelect(printer) },
                        shape = RoundedCornerShape(12.dp),
                        border = if (isSelected) BorderStroke(2.dp, Color(0xFF4ADE80)) else null,
                        colors = CardDefaults.cardColors(
                            containerColor = if (isSelected) Color(0xFF1E3A8A) else Color(0xFF1E293B)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                when (printer.type) {
                                    ConnectionType.WIFI, ConnectionType.WIFI_DIRECT -> Icons.Rounded.Wifi
                                    ConnectionType.USB_OTG -> Icons.Rounded.Usb
                                    ConnectionType.BLUETOOTH -> Icons.Rounded.Bluetooth
                                },
                                contentDescription = null,
                                tint = Color(0xFF38BDF8)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(printer.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
                                Text(
                                    "${printer.type.label} • ${printer.address}",
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp,
                                    maxLines = 1
                                )
                            }
                            if (isSelected) {
                                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = Color(0xFF4ADE80))
                            }
                        }
                    }
                }
            }
            else -> {}
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = manualIp,
                onValueChange = onManualIpChange,
                placeholder = { Text("Manual IP: 192.168.1.50", fontSize = 13.sp, maxLines = 1) },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color(0xFF38BDF8),
                    unfocusedBorderColor = Color(0xFF334155)
                ),
                modifier = Modifier.weight(1f)
            )
            Surface(
                onClick = { if (manualIp.isNotBlank()) onScanIp(manualIp) },
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF2563EB),
                modifier = Modifier.height(52.dp)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 16.dp)) {
                    Text("Connect", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
                }
            }
        }
    }
}
