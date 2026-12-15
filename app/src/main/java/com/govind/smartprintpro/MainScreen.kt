package com.govind.smartprintpro

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import kotlinx.coroutines.launch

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

    var selectedTab by remember { mutableIntStateOf(0) }
    var pages by remember { mutableStateOf<List<ScannedPage>>(emptyList()) }
    var activePageIndex by remember { mutableIntStateOf(0) }
    var selectedPrinter by remember { mutableStateOf<DiscoveredPrinter?>(null) }
    var printSettings by remember { mutableStateOf(PrintSettings()) }
    var showPrinterSheet by remember { mutableStateOf(false) }
    var showIdCardMode by remember { mutableStateOf(false) }
    var manualIpInput by remember { mutableStateOf("") }
    var isPrinting by remember { mutableStateOf(false) }

    // Handle Incoming Share / Open With Files immediately
    LaunchedEffect(incomingUris) {
        if (incomingUris.isNotEmpty()) {
            val imported = scanEngine.importUrisToPages(incomingUris)
            if (imported.isNotEmpty()) {
                pages = pages + imported
                activePageIndex = pages.lastIndex
                selectedTab = 1
                Toast.makeText(context, "${imported.size} पेज लोड हो गए!", Toast.LENGTH_SHORT).show()
            }
            onClearIncoming()
        }
    }

    // ML Kit Document Scanner Launcher (Auto Crop, Perspective & Multi-page)
    val scannerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val scanResult = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
            val scannedUris = scanResult?.pages?.map { it.imageUri } ?: emptyList()
            if (scannedUris.isNotEmpty()) {
                scope.launch {
                    val newPages = scanEngine.importUrisToPages(scannedUris).mapIndexed { i, p ->
                        p.copy(
                            title = if (showIdCardMode) {
                                if (i == 0) "ID Card Front" else "ID Card Back"
                            } else {
                                "Scan ${pages.size + i + 1}"
                            },
                            filter = FilterMode.MAGIC_COLOR
                        )
                    }
                    pages = pages + newPages
                    if (showIdCardMode) {
                        printSettings = printSettings.copy(paperSize = PaperSize.ID_CARD)
                        showIdCardMode = false
                    }
                    activePageIndex = pages.lastIndex
                    selectedTab = 1
                }
            }
        }
    }

    // Gallery / PDF File Picker
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                val imported = scanEngine.importUrisToPages(uris)
                if (imported.isNotEmpty()) {
                    pages = pages + imported
                    activePageIndex = pages.lastIndex
                    selectedTab = 1
                }
            }
        }
    }

    fun launchAiScanner(isIdMode: Boolean) {
        if (activity == null) return
        showIdCardMode = isIdMode
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(if (isIdMode) 2 else 30)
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

    val bgDark = Color(0xFF0A0F1E)
    val cardDark = Color(0xFF131C31)
    val accentBlue = Color(0xFF38BDF8)
    val accentGold = Color(0xFFF59E0B)

    Scaffold(
        containerColor = bgDark,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = bgDark,
                    titleContentColor = Color.White
                ),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF1E3A8A),
                            modifier = Modifier.size(36.dp)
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
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "AI Scan & Print",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp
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
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                    )
                                }
                            }
                            Text(
                                text = selectedPrinter?.name ?: "No Printer Selected (Tap to Connect)",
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
                },
                actions = {
                    IconButton(onClick = {
                        showPrinterSheet = true
                        scope.launch { printerEngine.startFullScan() }
                    }) {
                        Icon(
                            Icons.Rounded.Print,
                            contentDescription = "Printers",
                            tint = if (selectedPrinter != null) Color(0xFF4ADE80) else accentBlue
                        )
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = cardDark) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Dashboard, contentDescription = null) },
                    label = { Text("Home") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = accentBlue,
                        selectedTextColor = accentBlue,
                        unselectedIconColor = Color.Gray,
                        unselectedTextColor = Color.Gray,
                        indicatorColor = Color(0xFF1E293B)
                    )
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.AutoFixHigh, contentDescription = null) },
                    label = { Text("Studio (${pages.size})") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = accentBlue,
                        selectedTextColor = accentBlue,
                        unselectedIconColor = Color.Gray,
                        unselectedTextColor = Color.Gray,
                        indicatorColor = Color(0xFF1E293B)
                    )
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = {
                        selectedTab = 2
                        scope.launch { printerEngine.startFullScan() }
                    },
                    icon = { Icon(Icons.Rounded.Print, contentDescription = null) },
                    label = { Text("Print") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = accentBlue,
                        selectedTextColor = accentBlue,
                        unselectedIconColor = Color.Gray,
                        unselectedTextColor = Color.Gray,
                        indicatorColor = Color(0xFF1E293B)
                    )
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (selectedTab) {
                0 -> HomeDashboardTab(
                    pagesCount = pages.size,
                    selectedPrinter = selectedPrinter,
                    onScanDoc = { launchAiScanner(isIdMode = false) },
                    onScanIdCard = { launchAiScanner(isIdMode = true) },
                    onImportFiles = { filePickerLauncher.launch(arrayOf("image/*", "application/pdf")) },
                    onOpenPrinters = {
                        selectedTab = 2
                        scope.launch { printerEngine.startFullScan() }
                    },
                    onOpenStudio = { selectedTab = 1 }
                )

                1 -> StudioEditorTab(
                    pages = pages,
                    activeIndex = activePageIndex,
                    scanEngine = scanEngine,
                    onSelectIndex = { activePageIndex = it },
                    onUpdatePage = { idx, updated ->
                        pages = pages.toMutableList().apply { set(idx, updated) }
                    },
                    onDeletePage = { idx ->
                        pages = pages.toMutableList().apply { removeAt(idx) }
                        activePageIndex = (pages.lastIndex).coerceAtLeast(0)
                    },
                    onAddMore = { launchAiScanner(isIdMode = false) },
                    onExportPdf = {
                        scope.launch {
                            val pdf = scanEngine.generatePdfFile(pages, printSettings)
                            scanEngine.shareFile(pdf, "application/pdf")
                        }
                    },
                    onGoToPrint = {
                        selectedTab = 2
                        scope.launch { printerEngine.startFullScan() }
                    }
                )

                2 -> PrintCenterTab(
                    pages = pages,
                    selectedPrinter = selectedPrinter,
                    scanState = scanState,
                    settings = printSettings,
                    manualIp = manualIpInput,
                    isPrinting = isPrinting,
                    onManualIpChange = { manualIpInput = it },
                    onScanPrinters = { ip -> scope.launch { printerEngine.startFullScan(ip) } },
                    onSelectPrinter = { selectedPrinter = it },
                    onUpdateSettings = { printSettings = it },
                    onExecutePrint = {
                        val target = selectedPrinter
                        if (target == null) {
                            Toast.makeText(context, "पहले ऊपर से कोई प्रिंटर चुनें", Toast.LENGTH_SHORT).show()
                        } else if (pages.isEmpty()) {
                            Toast.makeText(context, "प्रिंट करने के लिए पहले कोई डॉक्यूमेंट या फोटो चुनें", Toast.LENGTH_SHORT).show()
                        } else {
                            scope.launch {
                                isPrinting = true
                                val res = scanEngine.sendDirectPrintJob(target, pages, printSettings)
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

    if (showPrinterSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPrinterSheet = false },
            containerColor = cardDark
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Connect Printer (Wi-Fi / OTG / BT)",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp
                    )
                    IconButton(onClick = { scope.launch { printerEngine.startFullScan() } }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = accentBlue)
                    }
                }
                Spacer(Modifier.height(8.dp))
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
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun HomeDashboardTab(
    pagesCount: Int,
    selectedPrinter: DiscoveredPrinter?,
    onScanDoc: () -> Unit,
    onScanIdCard: () -> Unit,
    onImportFiles: () -> Unit,
    onOpenPrinters: () -> Unit,
    onOpenStudio: () -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF1D4ED8), Color(0xFF0284C7))
                            )
                        )
                        .padding(20.dp)
                ) {
                    Column {
                        Text(
                            "Zero Ads • 100% Offline • Instant Print",
                            color = Color(0xFFBAE6FD),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "AI Document & ID Scanner",
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "ऑटो एज क्रॉप, शैडो रिमूवल और सीधे Wi-Fi / USB OTG / Bluetooth प्रिंटर पर प्रिंट करें।",
                            color = Color(0xFFE0F2FE),
                            fontSize = 13.sp
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = onScanDoc,
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.CameraAlt, contentDescription = null, tint = Color(0xFF1D4ED8))
                            Spacer(Modifier.width(8.dp))
                            Text("Start Smart Scan", color = Color(0xFF1D4ED8), fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                QuickActionTile(
                    title = "ID Card (2-in-1)",
                    subtitle = "Front + Back on 1 A4",
                    icon = Icons.Rounded.Badge,
                    tint = Color(0xFFF59E0B),
                    modifier = Modifier.weight(1f),
                    onClick = onScanIdCard
                )
                QuickActionTile(
                    title = "Import PDF / Photo",
                    subtitle = "Gallery & Files",
                    icon = Icons.Rounded.UploadFile,
                    tint = Color(0xFF38BDF8),
                    modifier = Modifier.weight(1f),
                    onClick = onImportFiles
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                QuickActionTile(
                    title = "Find Printers",
                    subtitle = selectedPrinter?.name ?: "Wi-Fi, OTG & BT",
                    icon = Icons.Rounded.Print,
                    tint = Color(0xFF4ADE80),
                    modifier = Modifier.weight(1f),
                    onClick = onOpenPrinters
                )
                QuickActionTile(
                    title = "Active Workspace",
                    subtitle = "$pagesCount Pages Ready",
                    icon = Icons.Rounded.FolderOpen,
                    tint = Color(0xFFC084FC),
                    modifier = Modifier.weight(1f),
                    onClick = onOpenStudio
                )
            }
        }
    }
}

@Composable
private fun QuickActionTile(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF131C31)),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Surface(
                shape = CircleShape,
                color = tint.copy(alpha = 0.16f),
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = tint)
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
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
    onAddMore: () -> Unit,
    onExportPdf: () -> Unit,
    onGoToPrint: () -> Unit
) {
    if (pages.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Rounded.DocumentScanner,
                    contentDescription = null,
                    tint = Color(0xFF475569),
                    modifier = Modifier.size(64.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text("अभी कोई पेज स्कैन या इम्पोर्ट नहीं किया गया है", color = Color(0xFF94A3B8))
                Spacer(Modifier.height(16.dp))
                Button(onClick = onAddMore) {
                    Text("Scan or Import Now")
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
            .padding(12.dp)
    ) {
        // Preview Card
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF131C31)),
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

                // Page Badge
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color.Black.copy(alpha = 0.65f),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                ) {
                    Text(
                        "Page ${safeIndex + 1} / ${pages.size} • ${currentPage.filter.label}",
                        color = Color.White,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }

                // Rotate & Delete Quick Buttons
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                ) {
                    IconButton(onClick = {
                        onUpdatePage(safeIndex, currentPage.copy(rotation = (currentPage.rotation + 90) % 360))
                    }) {
                        Icon(Icons.Rounded.RotateRight, contentDescription = "Rotate", tint = Color.White)
                    }
                    IconButton(onClick = { onDeletePage(safeIndex) }) {
                        Icon(Icons.Rounded.Delete, contentDescription = "Delete", tint = Color(0xFFF87171))
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // AI Filter Chips
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(FilterMode.entries) { mode ->
                FilterChip(
                    selected = currentPage.filter == mode,
                    onClick = { onUpdatePage(safeIndex, currentPage.copy(filter = mode)) },
                    label = { Text(mode.label) }
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        // Page Switcher Strip
        if (pages.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // Bottom Action Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onAddMore,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add")
            }
            OutlinedButton(
                onClick = onExportPdf,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("PDF")
            }
            Button(
                onClick = onGoToPrint,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
                modifier = Modifier.weight(1.2f)
            ) {
                Icon(Icons.Rounded.Print, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Print Now")
            }
        }
    }
}

@Composable
private fun PrintCenterTab(
    pages: List<ScannedPage>,
    selectedPrinter: DiscoveredPrinter?,
    scanState: PrinterScanState,
    settings: PrintSettings,
    manualIp: String,
    isPrinting: Boolean,
    onManualIpChange: (String) -> Unit,
    onScanPrinters: (String?) -> Unit,
    onSelectPrinter: (DiscoveredPrinter) -> Unit,
    onUpdateSettings: (PrintSettings) -> Unit,
    onExecutePrint: () -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("1. Select Printer", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                TextButton(onClick = { onScanPrinters(null) }) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Scan Again")
                }
            }
            PrinterListSection(
                scanState = scanState,
                selectedPrinter = selectedPrinter,
                manualIp = manualIp,
                onManualIpChange = onManualIpChange,
                onScanIp = { onScanPrinters(it) },
                onSelect = onSelectPrinter
            )
        }

        item {
            Text("2. Print Settings", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.height(8.dp))
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF131C31))
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Copies Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Copies (कॉपी)", color = Color.White)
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

                    // Color vs B&W
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Color Mode", color = Color.White)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = settings.isColor,
                                onClick = { onUpdateSettings(settings.copy(isColor = true)) },
                                label = { Text("Color") }
                            )
                            FilterChip(
                                selected = !settings.isColor,
                                onClick = { onUpdateSettings(settings.copy(isColor = false)) },
                                label = { Text("B&W") }
                            )
                        }
                    }

                    // Paper Size
                    Text("Paper Size", color = Color.White)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(PaperSize.entries) { size ->
                            FilterChip(
                                selected = settings.paperSize == size,
                                onClick = { onUpdateSettings(settings.copy(paperSize = size)) },
                                label = { Text(size.label) }
                            )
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
                    Text("Sending to Printer...", fontWeight = FontWeight.Bold)
                } else {
                    Icon(Icons.Rounded.Print, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "PRINT ${pages.size} PAGE(S) NOW",
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 16.sp
                    )
                }
            }
        }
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
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (scanState) {
            is PrinterScanState.Scanning -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color(0xFF38BDF8))
                    Spacer(Modifier.width(10.dp))
                    Text("Wi-Fi, OTG और Bluetooth प्रिंटर खोजे जा रहे हैं...", color = Color(0xFFCBD5E1), fontSize = 13.sp)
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
                            modifier = Modifier.padding(14.dp),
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
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(printer.name, color = Color.White, fontWeight = FontWeight.Bold)
                                Text(
                                    "${printer.type.label} • ${printer.address}",
                                    color = Color(0xFF94A3B8),
                                    fontSize = 12.sp
                                )
                            }
                            if (isSelected) {
                                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = Color(0xFF4ADE80))
                            }
                        }
                    }
                }
            }
            is PrinterScanState.Error -> {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF2D1B22)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(scanState.message, color = Color(0xFFFCA5A5), fontSize = 13.sp)
                        scanState.settingsAction?.let { action ->
                            Spacer(Modifier.height(6.dp))
                            TextButton(onClick = {
                                context.startActivity(Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                            }) {
                                Text(scanState.actionLabel ?: "Open Settings", color = Color(0xFF38BDF8))
                            }
                        }
                    }
                }
            }
            else -> {}
        }

        // Direct Manual IP Box (HP / Epson / Canon Wi-Fi Direct)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = manualIp,
                onValueChange = onManualIpChange,
                placeholder = { Text("Manual Printer IP (e.g. 192.168.1.50)", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(onClick = { if (manualIp.isNotBlank()) onScanIp(manualIp) }) {
                Text("Connect")
            }
        }
    }
}
