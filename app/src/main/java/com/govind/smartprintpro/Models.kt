package com.govind.smartprintpro

import android.net.Uri
import java.util.UUID

enum class FilterMode(val label: String) {
    ORIGINAL("Original"),
    MAGIC_COLOR("Magic Color"),
    BW_DOCS("B&W Crisp"),
    GRAYSCALE("Grayscale")
}

enum class ConnectionType(val label: String) {
    WIFI("Wi-Fi"),
    WIFI_DIRECT("Wi-Fi Direct"),
    USB_OTG("USB OTG"),
    BLUETOOTH("Bluetooth")
}

enum class PaperSize(val label: String, val widthPt: Int, val heightPt: Int) {
    A4("A4", 595, 842),
    LEGAL("Legal", 612, 1008),
    LETTER("Letter", 612, 792),
    A5("A5", 420, 595),
    PHOTO_4X6("4x6 Photo", 288, 432),
    ID_CARD("ID Card (2-in-1)", 595, 842)
}

enum class PageOrientation(val label: String) {
    PORTRAIT("Portrait"),
    LANDSCAPE("Landscape")
}

enum class PageScaling(val label: String) {
    FIT_PAGE("Fit to Page"),
    ACTUAL_SIZE("Actual Size (100%)"),
    BORDERLESS("Borderless (0 Margin)")
}

enum class PageAlignment(val label: String, val shortLabel: String) {
    TOP_LEFT("Top Left", "↖ Top-L"),
    TOP_CENTER("Top Center", "↑ Top-C"),
    TOP_RIGHT("Top Right", "↗ Top-R"),
    CENTER_LEFT("Center Left", "← Mid-L"),
    CENTER("Center", "⏺ Center"),
    CENTER_RIGHT("Center Right", "→ Mid-R"),
    BOTTOM_LEFT("Bottom Left", "↙ Bot-L"),
    BOTTOM_CENTER("Bottom Center", "↓ Bot-C"),
    BOTTOM_RIGHT("Bottom Right", "↘ Bot-R")
}

data class ScannedPage(
    val id: String = UUID.randomUUID().toString(),
    val uri: Uri,
    val title: String = "Page",
    val filter: FilterMode = FilterMode.MAGIC_COLOR,
    val rotation: Int = 0
)

data class DocumentFolder(
    val folderId: String,
    val title: String,
    val createdAt: Long,
    val pages: List<ScannedPage>
)

data class DiscoveredPrinter(
    val id: String,
    val name: String,
    val address: String,
    val type: ConnectionType,
    val port: Int = 9100
)

data class PrintSettings(
    val copies: Int = 1,
    val isColor: Boolean = true,
    val paperSize: PaperSize = PaperSize.A4,
    val orientation: PageOrientation = PageOrientation.PORTRAIT,
    val scaling: PageScaling = PageScaling.FIT_PAGE,
    val alignment: PageAlignment = PageAlignment.TOP_LEFT
)

sealed class PrinterScanState {
    object Idle : PrinterScanState()
    object Scanning : PrinterScanState()
    data class Found(val printers: List<DiscoveredPrinter>) : PrinterScanState()
    data class Error(
        val message: String,
        val settingsAction: String? = null,
        val actionLabel: String? = null
    ) : PrinterScanState()
}
