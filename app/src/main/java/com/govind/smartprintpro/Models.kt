package com.govind.smartprintpro

import android.net.Uri

enum class FilterMode(val label: String) {
    ORIGINAL("Original"),
    MAGIC_COLOR("Magic Color"),
    REMOVE_SHADOW("No Shadow"),
    SHARP_BW("Sharp B&W"),
    GRAYSCALE("Grayscale")
}

enum class ConnectionType(val label: String) {
    WIFI("Wi-Fi / IP"),
    WIFI_DIRECT("Wi-Fi Direct"),
    USB_OTG("USB OTG"),
    BLUETOOTH("Bluetooth")
}

enum class PaperSize(val label: String, val widthMm: Int, val heightMm: Int) {
    A4("A4 (210×297 mm)", 210, 297),
    LETTER("Letter (8.5×11 in)", 216, 279),
    LEGAL("Legal (8.5×14 in)", 216, 356),
    PHOTO_4X6("Photo 4×6 in", 102, 152),
    ID_CARD("ID Card (A4 Fit)", 210, 297)
}

data class ScannedPage(
    val id: String,
    val title: String,
    val imagePath: String,
    val filter: FilterMode = FilterMode.MAGIC_COLOR,
    val brightness: Float = 0f,
    val contrast: Float = 1.15f,
    val rotation: Int = 0,
    val timestamp: Long = System.currentTimeMillis()
)

data class DocumentFolder(
    val id: String,
    val name: String,
    val pages: List<ScannedPage>,
    val updatedAt: Long = System.currentTimeMillis()
)

data class DiscoveredPrinter(
    val id: String,
    val name: String,
    val address: String,
    val port: Int = 9100,
    val type: ConnectionType,
    val isOnline: Boolean = true,
    val isColorSupported: Boolean = true,
    val isDuplexSupported: Boolean = false
)

data class PrintSettings(
    val copies: Int = 1,
    val isColor: Boolean = true,
    val isDuplex: Boolean = false,
    val paperSize: PaperSize = PaperSize.A4,
    val fitToPage: Boolean = true,
    val pageRange: String = "All"
)

sealed class PrinterScanState {
    object Idle : PrinterScanState()
    object Scanning : PrinterScanState()
    data class Found(val printers: List<DiscoveredPrinter>) : PrinterScanState()
    data class Error(
        val message: String,
        val actionLabel: String? = null,
        val settingsAction: String? = null
    ) : PrinterScanState()
}

data class IncomingSharePayload(
    val uris: List<Uri>,
    val mimeType: String?
)
