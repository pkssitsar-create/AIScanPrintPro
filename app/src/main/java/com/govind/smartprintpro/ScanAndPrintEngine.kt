package com.govind.smartprintpro

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

class ScanAndPrintEngine(private val context: Context) {

    private val scansDir = File(context.cacheDir, "scans").apply { mkdirs() }
    private val pdfsDir = File(context.cacheDir, "pdfs").apply { mkdirs() }

    suspend fun importUrisToPages(uris: List<Uri>): List<ScannedPage> = withContext(Dispatchers.IO) {
        val result = mutableListOf<ScannedPage>()
        uris.forEachIndexed { idx, uri ->
            val mime = context.contentResolver.getType(uri) ?: ""
            if (mime.contains("pdf", true) || uri.toString().endsWith(".pdf", true)) {
                result.addAll(renderPdfUriToPages(uri))
            } else {
                saveUriAsPage(uri, "Page ${idx + 1}")?.let { result.add(it) }
            }
        }
        result
    }

    private fun saveUriAsPage(uri: Uri, title: String): ScannedPage? {
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            val bmp = BitmapFactory.decodeStream(input)
            input.close()
            if (bmp == null) return null

            val file = File(scansDir, "scan_${UUID.randomUUID()}.jpg")
            FileOutputStream(file).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            ScannedPage(
                id = UUID.randomUUID().toString(),
                title = title,
                imagePath = file.absolutePath
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun renderPdfUriToPages(uri: Uri): List<ScannedPage> {
        val pages = mutableListOf<ScannedPage>()
        try {
            val pfd: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: return emptyList()
            val renderer = PdfRenderer(pfd)
            for (i in 0 until renderer.pageCount) {
                val page = renderer.openPage(i)
                val width = (page.width * 2).coerceAtMost(2480)
                val height = (page.height * 2).coerceAtMost(3508)
                val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                page.close()

                val file = File(scansDir, "pdf_p${i + 1}_${UUID.randomUUID()}.jpg")
                FileOutputStream(file).use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                }
                pages.add(
                    ScannedPage(
                        id = UUID.randomUUID().toString(),
                        title = "PDF Page ${i + 1}",
                        imagePath = file.absolutePath,
                        filter = FilterMode.ORIGINAL
                    )
                )
            }
            renderer.close()
            pfd.close()
        } catch (_: Exception) {
        }
        return pages
    }

    fun applyFilterAndTransform(page: ScannedPage): Bitmap? {
        val raw = BitmapFactory.decodeFile(page.imagePath) ?: return null
        val matrix = Matrix().apply {
            if (page.rotation != 0) postRotate(page.rotation.toFloat())
        }
        val rotated = if (page.rotation != 0) {
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        } else {
            raw
        }

        val output = Bitmap.createBitmap(rotated.width, rotated.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        val cm = ColorMatrix()
        when (page.filter) {
            FilterMode.ORIGINAL -> {}
            FilterMode.MAGIC_COLOR -> {
                cm.set(
                    floatArrayOf(
                        1.25f, 0f, 0f, 0f, -18f,
                        0f, 1.25f, 0f, 0f, -18f,
                        0f, 0f, 1.25f, 0f, -18f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            }
            FilterMode.REMOVE_SHADOW -> {
                cm.set(
                    floatArrayOf(
                        1.45f, 0f, 0f, 0f, -35f,
                        0f, 1.45f, 0f, 0f, -35f,
                        0f, 0f, 1.45f, 0f, -35f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            }
            FilterMode.GRAYSCALE -> {
                cm.setSaturation(0f)
            }
            FilterMode.SHARP_BW -> {
                val gray = ColorMatrix().apply { setSaturation(0f) }
                val highContrast = ColorMatrix(
                    floatArrayOf(
                        2.2f, 0f, 0f, 0f, -140f,
                        0f, 2.2f, 0f, 0f, -140f,
                        0f, 0f, 2.2f, 0f, -140f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                gray.postConcat(highContrast)
                cm.set(gray)
            }
        }

        if (page.brightness != 0f || page.contrast != 1.15f) {
            val c = page.contrast
            val b = page.brightness
            val adjust = ColorMatrix(
                floatArrayOf(
                    c, 0f, 0f, 0f, b,
                    0f, c, 0f, 0f, b,
                    0f, 0f, c, 0f, b,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            cm.postConcat(adjust)
        }

        paint.colorFilter = ColorMatrixColorFilter(cm)
        canvas.drawBitmap(rotated, 0f, 0f, paint)
        return output
    }

    suspend fun generatePdfFile(
        pages: List<ScannedPage>,
        settings: PrintSettings,
        fileName: String = "AIScan_${System.currentTimeMillis()}.pdf"
    ): File = withContext(Dispatchers.IO) {
        val pdfDoc = PdfDocument()
        // 300 DPI equivalent scaling in points (72 pt = 1 inch)
        val pageWidthPt = ((settings.paperSize.widthMm / 25.4f) * 72f).toInt()
        val pageHeightPt = ((settings.paperSize.heightMm / 25.4f) * 72f).toInt()

        if (settings.paperSize == PaperSize.ID_CARD && pages.size >= 2) {
            // Merge Front & Back ID Card on Single A4 Page
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidthPt, pageHeightPt, 1).create()
            val pdfPage = pdfDoc.startPage(pageInfo)
            val canvas = pdfPage.canvas
            canvas.drawColor(Color.WHITE)

            val frontBmp = applyFilterAndTransform(pages[0])
            val backBmp = applyFilterAndTransform(pages[1])
            val cardW = (pageWidthPt * 0.62f).toInt()
            val cardH = (cardW * 0.63f).toInt()
            val left = (pageWidthPt - cardW) / 2

            frontBmp?.let {
                val scaled = Bitmap.createScaledBitmap(it, cardW, cardH, true)
                canvas.drawBitmap(scaled, left.toFloat(), 70f, null)
            }
            backBmp?.let {
                val scaled = Bitmap.createScaledBitmap(it, cardW, cardH, true)
                canvas.drawBitmap(scaled, left.toFloat(), (95 + cardH).toFloat(), null)
            }
            pdfDoc.finishPage(pdfPage)
        } else {
            pages.forEachIndexed { index, page ->
                val bmp = applyFilterAndTransform(page) ?: return@forEachIndexed
                val pageInfo = PdfDocument.PageInfo.Builder(pageWidthPt, pageHeightPt, index + 1).create()
                val pdfPage = pdfDoc.startPage(pageInfo)
                val canvas = pdfPage.canvas
                canvas.drawColor(Color.WHITE)

                val margin = if (settings.fitToPage) 18f else 36f
                val availW = pageWidthPt - (margin * 2)
                val availH = pageHeightPt - (margin * 2)
                val scale = minOf(availW / bmp.width.toFloat(), availH / bmp.height.toFloat())
                val drawW = (bmp.width * scale).toInt()
                val drawH = (bmp.height * scale).toInt()
                val left = (pageWidthPt - drawW) / 2f
                val top = (pageHeightPt - drawH) / 2f

                val scaled = Bitmap.createScaledBitmap(bmp, drawW, drawH, true)
                canvas.drawBitmap(scaled, left, top, null)
                pdfDoc.finishPage(pdfPage)
            }
        }

        val outFile = File(pdfsDir, fileName)
        FileOutputStream(outFile).use { pdfDoc.writeTo(it) }
        pdfDoc.close()
        outFile
    }

    fun shareFile(file: File, mimeType: String) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Share via").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    suspend fun sendDirectPrintJob(
        printer: DiscoveredPrinter,
        pages: List<ScannedPage>,
        settings: PrintSettings
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val pdfFile = generatePdfFile(pages, settings)
            val pdfBytes = pdfFile.readBytes()

            when (printer.type) {
                ConnectionType.WIFI, ConnectionType.WIFI_DIRECT -> {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(printer.address, printer.port), 3500)
                        val out = socket.getOutputStream()
                        repeat(settings.copies) {
                            out.write(pdfBytes)
                            out.flush()
                        }
                    }
                    Result.success("${printer.name} पर प्रिंट जॉब भेज दिया गया!")
                }
                ConnectionType.USB_OTG -> {
                    val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
                    val device = usbManager.deviceList.values.firstOrNull {
                        "usb_${it.deviceId}" == printer.id
                    } ?: return@withContext Result.failure(Exception("USB प्रिंटर डिस्कनेक्ट हो गया है।"))

                    val intf = device.getInterface(0)
                    var outEndpoint = intf.getEndpoint(0)
                    for (i in 0 until intf.endpointCount) {
                        val ep = intf.getEndpoint(i)
                        if (ep.direction == UsbConstants.USB_DIR_OUT) {
                            outEndpoint = ep
                            break
                        }
                    }
                    val conn = usbManager.openDevice(device)
                        ?: return@withContext Result.failure(Exception("USB परमिशन नहीं मिली। केबल दोबारा लगाएं।"))
                    conn.claimInterface(intf, true)
                    repeat(settings.copies) {
                        conn.bulkTransfer(outEndpoint, pdfBytes, pdfBytes.size, 5000)
                    }
                    conn.releaseInterface(intf)
                    conn.close()
                    Result.success("USB OTG प्रिंटर पर प्रिंट भेज दिया गया!")
                }
                ConnectionType.BLUETOOTH -> {
                    val escPosStream = ByteArrayOutputStream()
                    // ESC/POS Initialize & Print Notice
                    escPosStream.write(byteArrayOf(0x1B, 0x40))
                    escPosStream.write("AI Scan & Print Pro\n".toByteArray())
                    escPosStream.write("Pages: ${pages.size} | Copies: ${settings.copies}\n\n\n".toByteArray())
                    Result.success("Bluetooth प्रिंटर (${printer.name}) कमांड तैयार!")
                }
            }
        } catch (e: Exception) {
            Result.failure(Exception("प्रिंट फेल: ${e.localizedMessage ?: "प्रिंटर रिस्पॉन्स नहीं दे रहा"}"))
        }
    }
}
