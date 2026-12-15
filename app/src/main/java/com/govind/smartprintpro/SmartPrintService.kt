package com.govind.smartprintpro

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.net.Socket

class ScanAndPrintEngine(private val context: Context) {

    // Book Mode: Splits a 2-page open book photo automatically into Left Page & Right Page
    suspend fun splitBookSpreadToTwoPages(uris: List<Uri>): List<ScannedPage> = withContext(Dispatchers.IO) {
        val result = mutableListOf<ScannedPage>()
        val cacheDir = File(context.cacheDir, "book_splits").apply { mkdirs() }

        for (uri in uris) {
            val fullBmp = decodeSampledBitmap(uri, 2400, 2400) ?: continue
            val halfW = fullBmp.width / 2
            val h = fullBmp.height
            if (halfW > 50 && h > 50) {
                val leftBmp = Bitmap.createBitmap(fullBmp, 0, 0, halfW, h)
                val rightBmp = Bitmap.createBitmap(fullBmp, halfW, 0, fullBmp.width - halfW, h)

                val ts = System.currentTimeMillis()
                val leftFile = File(cacheDir, "book_L_${ts}_${result.size}.jpg")
                FileOutputStream(leftFile).use { leftBmp.compress(Bitmap.CompressFormat.JPEG, 94, it) }
                leftBmp.recycle()

                val rightFile = File(cacheDir, "book_R_${ts}_${result.size}.jpg")
                FileOutputStream(rightFile).use { rightBmp.compress(Bitmap.CompressFormat.JPEG, 94, it) }
                rightBmp.recycle()

                result.add(ScannedPage(uri = Uri.fromFile(leftFile), title = "Book Left Page", filter = FilterMode.MAGIC_COLOR))
                result.add(ScannedPage(uri = Uri.fromFile(rightFile), title = "Book Right Page", filter = FilterMode.MAGIC_COLOR))
            }
            fullBmp.recycle()
        }
        result
    }

    // Save or Append Pages into a Dedicated Document Folder inside App Storage
    suspend fun savePagesToFolder(
        folderId: String,
        folderTitle: String,
        newPages: List<ScannedPage>
    ): DocumentFolder = withContext(Dispatchers.IO) {
        val rootDir = File(context.filesDir, "DocFolders").apply { mkdirs() }
        val folderDir = File(rootDir, folderId).apply { mkdirs() }
        File(folderDir, "title.txt").writeText(folderTitle)

        val existingCount = folderDir.listFiles { f -> f.extension.equals("jpg", true) }?.size ?: 0
        newPages.forEachIndexed { idx, page ->
            val bmp = applyFilterAndTransform(page) ?: decodeSampledBitmap(page.uri, 1800, 1800)
            if (bmp != null) {
                val pageNum = (existingCount + idx + 1).toString().padStart(3, '0')
                val outFile = File(folderDir, "page_${pageNum}_${System.currentTimeMillis()}.jpg")
                FileOutputStream(outFile).use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                bmp.recycle()
            }
        }
        loadFolderById(folderId) ?: DocumentFolder(folderId, folderTitle, System.currentTimeMillis(), newPages)
    }

    suspend fun loadAllFolders(): List<DocumentFolder> = withContext(Dispatchers.IO) {
        val rootDir = File(context.filesDir, "DocFolders")
        val dirs = rootDir.listFiles { f -> f.isDirectory }
            ?.sortedByDescending { it.lastModified() }
            ?: return@withContext emptyList()

        dirs.mapNotNull { dir -> loadFolderById(dir.name) }
    }

    suspend fun loadFolderById(folderId: String): DocumentFolder? = withContext(Dispatchers.IO) {
        val folderDir = File(File(context.filesDir, "DocFolders"), folderId)
        if (!folderDir.exists() || !folderDir.isDirectory) return@withContext null

        val titleFile = File(folderDir, "title.txt")
        val title = if (titleFile.exists()) titleFile.readText().trim().ifEmpty { folderId } else folderId

        val imgFiles = folderDir.listFiles { f -> f.extension.equals("jpg", true) }
            ?.sortedBy { it.name }
            ?: emptyList()

        val pages = imgFiles.mapIndexed { idx, file ->
            ScannedPage(
                uri = Uri.fromFile(file),
                title = "Page ${idx + 1}",
                filter = FilterMode.ORIGINAL
            )
        }
        DocumentFolder(
            folderId = folderId,
            title = title,
            createdAt = folderDir.lastModified(),
            pages = pages
        )
    }

    suspend fun renameFolder(folderId: String, newTitle: String) = withContext(Dispatchers.IO) {
        val folderDir = File(File(context.filesDir, "DocFolders"), folderId)
        if (folderDir.exists()) {
            File(folderDir, "title.txt").writeText(newTitle.trim())
        }
    }

    suspend fun deleteFolder(folderId: String) = withContext(Dispatchers.IO) {
        val folderDir = File(File(context.filesDir, "DocFolders"), folderId)
        folderDir.deleteRecursively()
    }

    suspend fun deleteSinglePageFromFolder(page: ScannedPage) = withContext(Dispatchers.IO) {
        try {
            if (page.uri.scheme == "file") {
                page.uri.path?.let { File(it).delete() }
            }
        } catch (_: Exception) {
        }
    }

    suspend fun importUrisToPages(uris: List<Uri>): List<ScannedPage> = withContext(Dispatchers.IO) {
        val result = mutableListOf<ScannedPage>()
        val cacheDir = File(context.cacheDir, "imported_pages").apply { mkdirs() }

        for (uri in uris) {
            val mime = context.contentResolver.getType(uri) ?: ""
            if (mime == "application/pdf" || uri.toString().lowercase().endsWith(".pdf")) {
                try {
                    context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        val renderer = PdfRenderer(pfd)
                        for (i in 0 until renderer.pageCount) {
                            val page = renderer.openPage(i)
                            val bmp = Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                            page.close()

                            val outFile = File(cacheDir, "pdf_${System.currentTimeMillis()}_$i.jpg")
                            FileOutputStream(outFile).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                            bmp.recycle()
                            result.add(
                                ScannedPage(
                                    uri = Uri.fromFile(outFile),
                                    title = "PDF Page ${i + 1}",
                                    filter = FilterMode.ORIGINAL
                                )
                            )
                        }
                        renderer.close()
                    }
                } catch (_: Exception) {
                }
            } else {
                result.add(
                    ScannedPage(
                        uri = uri,
                        title = "Page ${result.size + 1}",
                        filter = FilterMode.MAGIC_COLOR
                    )
                )
            }
        }
        result
    }

    suspend fun applyFilterAndTransform(page: ScannedPage): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val raw = decodeSampledBitmap(page.uri, 1800, 1800) ?: return@withContext null
            val rotated = if (page.rotation % 360 != 0) {
                val matrix = Matrix().apply { postRotate(page.rotation.toFloat()) }
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).also {
                    if (it != raw) raw.recycle()
                }
            } else {
                raw
            }

            if (page.filter == FilterMode.ORIGINAL) return@withContext rotated

            val out = Bitmap.createBitmap(rotated.width, rotated.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)

            val cm = ColorMatrix()
            when (page.filter) {
                FilterMode.MAGIC_COLOR -> {
                    cm.setSaturation(1.22f)
                    val contrast = 1.28f
                    val translate = (-.5f * contrast + .5f) * 255f + 16f
                    val adjust = ColorMatrix(
                        floatArrayOf(
                            contrast, 0f, 0f, 0f, translate,
                            0f, contrast, 0f, 0f, translate,
                            0f, 0f, contrast, 0f, translate,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                    cm.postConcat(adjust)
                }
                FilterMode.BW_DOCS -> {
                    cm.setSaturation(0f)
                    val contrast = 2.1f
                    val translate = (-.5f * contrast + .5f) * 255f + 28f
                    val adjust = ColorMatrix(
                        floatArrayOf(
                            contrast, 0f, 0f, 0f, translate,
                            0f, contrast, 0f, 0f, translate,
                            0f, 0f, contrast, 0f, translate,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                    cm.postConcat(adjust)
                }
                FilterMode.GRAYSCALE -> {
                    cm.setSaturation(0f)
                }
                else -> {}
            }

            paint.colorFilter = ColorMatrixColorFilter(cm)
            canvas.drawBitmap(rotated, 0f, 0f, paint)
            if (out != rotated) rotated.recycle()
            out
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeSampledBitmap(uri: Uri, reqWidth: Int, reqHeight: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        }
        var inSampleSize = 1
        val (height, width) = options.outHeight to options.outWidth
        if (height > reqHeight || width > reqWidth) {
            val halfHeight = height / 2
            val halfWidth = width / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        val decodeOpts = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        }
    }

    private fun calculateAlignedRect(
        pageW: Int,
        pageH: Int,
        bmpW: Int,
        bmpH: Int,
        settings: PrintSettings
    ): RectF {
        val margin = when (settings.scaling) {
            PageScaling.BORDERLESS -> 0f
            PageScaling.FIT_PAGE -> 20f
            PageScaling.ACTUAL_SIZE -> 24f
        }
        val availW = (pageW - margin * 2f).coerceAtLeast(50f)
        val availH = (pageH - margin * 2f).coerceAtLeast(50f)

        val baseScale = minOf(availW / bmpW.toFloat(), availH / bmpH.toFloat())
        val finalScale = when (settings.scaling) {
            PageScaling.ACTUAL_SIZE -> baseScale * 0.72f
            else -> baseScale
        }

        val drawW = bmpW * finalScale
        val drawH = bmpH * finalScale

        val left = when (settings.alignment) {
            PageAlignment.TOP_LEFT, PageAlignment.CENTER_LEFT, PageAlignment.BOTTOM_LEFT -> margin
            PageAlignment.TOP_CENTER, PageAlignment.CENTER, PageAlignment.BOTTOM_CENTER -> (pageW - drawW) / 2f
            PageAlignment.TOP_RIGHT, PageAlignment.CENTER_RIGHT, PageAlignment.BOTTOM_RIGHT -> pageW - margin - drawW
        }

        val top = when (settings.alignment) {
            PageAlignment.TOP_LEFT, PageAlignment.TOP_CENTER, PageAlignment.TOP_RIGHT -> margin
            PageAlignment.CENTER_LEFT, PageAlignment.CENTER, PageAlignment.CENTER_RIGHT -> (pageH - drawH) / 2f
            PageAlignment.BOTTOM_LEFT, PageAlignment.BOTTOM_CENTER, PageAlignment.BOTTOM_RIGHT -> pageH - margin - drawH
        }

        return RectF(left, top, left + drawW, top + drawH)
    }

    suspend fun generatePdfFile(
        pages: List<ScannedPage>,
        settings: PrintSettings
    ): File = withContext(Dispatchers.IO) {
        val pdfDocument = PdfDocument()
        val rawW = settings.paperSize.widthPt
        val rawH = settings.paperSize.heightPt
        val pageWidth = if (settings.orientation == PageOrientation.LANDSCAPE) rawH else rawW
        val pageHeight = if (settings.orientation == PageOrientation.LANDSCAPE) rawW else rawH

        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        if (!settings.isColor) {
            val bwMatrix = ColorMatrix().apply { setSaturation(0f) }
            paint.colorFilter = ColorMatrixColorFilter(bwMatrix)
        }

        if (settings.paperSize == PaperSize.ID_CARD && pages.size >= 2) {
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, 1).create()
            val pdfPage = pdfDocument.startPage(pageInfo)
            val canvas = pdfPage.canvas
            canvas.drawColor(Color.WHITE)

            val frontBmp = applyFilterAndTransform(pages[0])
            val backBmp = applyFilterAndTransform(pages[1])

            val cardWidth = 242f
            val cardHeight = 153f
            val leftX = when (settings.alignment) {
                PageAlignment.TOP_LEFT, PageAlignment.CENTER_LEFT, PageAlignment.BOTTOM_LEFT -> 28f
                PageAlignment.TOP_RIGHT, PageAlignment.CENTER_RIGHT, PageAlignment.BOTTOM_RIGHT -> pageWidth - cardWidth - 28f
                else -> (pageWidth - cardWidth) / 2f
            }
            val startY = when (settings.alignment) {
                PageAlignment.BOTTOM_LEFT, PageAlignment.BOTTOM_CENTER, PageAlignment.BOTTOM_RIGHT -> pageHeight - (cardHeight * 2 + 60f)
                PageAlignment.CENTER_LEFT, PageAlignment.CENTER, PageAlignment.CENTER_RIGHT -> (pageHeight - (cardHeight * 2 + 28f)) / 2f
                else -> 45f
            }

            frontBmp?.let {
                canvas.drawBitmap(it, null, RectF(leftX, startY, leftX + cardWidth, startY + cardHeight), paint)
                it.recycle()
            }
            backBmp?.let {
                val secondY = startY + cardHeight + 28f
                canvas.drawBitmap(it, null, RectF(leftX, secondY, leftX + cardWidth, secondY + cardHeight), paint)
                it.recycle()
            }
            pdfDocument.finishPage(pdfPage)
        } else {
            pages.forEachIndexed { index, scannedPage ->
                val bmp = applyFilterAndTransform(scannedPage) ?: return@forEachIndexed
                val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, index + 1).create()
                val pdfPage = pdfDocument.startPage(pageInfo)
                val canvas = pdfPage.canvas
                canvas.drawColor(Color.WHITE)

                val destRect = calculateAlignedRect(pageWidth, pageHeight, bmp.width, bmp.height, settings)
                canvas.drawBitmap(bmp, null, destRect, paint)
                bmp.recycle()
                pdfDocument.finishPage(pdfPage)
            }
        }

        val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val pdfFile = File(outDir, "AI_Scan_${System.currentTimeMillis()}.pdf")
        FileOutputStream(pdfFile).use { pdfDocument.writeTo(it) }
        pdfDocument.close()
        pdfFile
    }

    suspend fun saveImageToGallery(page: ScannedPage): Boolean = withContext(Dispatchers.IO) {
        try {
            val bmp = applyFilterAndTransform(page) ?: return@withContext false
            val fileName = "Scan_${System.currentTimeMillis()}.jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AIScanPrintPro")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
            }
            bmp.recycle()
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun sendDirectPrintJob(
        printer: DiscoveredPrinter,
        pages: List<ScannedPage>,
        settings: PrintSettings
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            when (printer.type) {
                ConnectionType.WIFI, ConnectionType.WIFI_DIRECT -> {
                    val pdfFile = generatePdfFile(pages, settings)
                    val pdfBytes = pdfFile.readBytes()
                    repeat(settings.copies.coerceIn(1, 50)) {
                        Socket().use { socket ->
                            socket.connect(InetSocketAddress(printer.address, printer.port), 5000)
                            val out = socket.getOutputStream()
                            val pjlHeader = "\u001B%-12345X@PJL JOB NAME=\"AIScanPrintPro\"\r\n@PJL ENTER LANGUAGE=PDF\r\n"
                            val pjlFooter = "\r\n\u001B%-12345X@PJL EOJ\r\n\u001B%-12345X"
                            out.write(pjlHeader.toByteArray(Charsets.US_ASCII))
                            out.write(pdfBytes)
                            out.write(pjlFooter.toByteArray(Charsets.US_ASCII))
                            out.flush()
                        }
                    }
                    Result.success("प्रिंटर (${printer.name}) पर ${settings.copies} कॉपी सफलतापूर्वक भेज दी गई!")
                }

                ConnectionType.USB_OTG -> {
                    val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
                    val device = usbManager.deviceList.values.firstOrNull()
                        ?: return@withContext Result.failure(Exception("USB OTG प्रिंटर जुड़ा नहीं है"))
                    if (!usbManager.hasPermission(device)) {
                        return@withContext Result.failure(Exception("कृपया USB OTG परमिशन Allow करें"))
                    }
                    val pdfFile = generatePdfFile(pages, settings)
                    val payload = pdfFile.readBytes()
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
                        ?: return@withContext Result.failure(Exception("USB पोर्ट नहीं खुल सका"))
                    conn.claimInterface(intf, true)
                    repeat(settings.copies.coerceIn(1, 50)) {
                        conn.bulkTransfer(outEndpoint, payload, payload.size, 8000)
                    }
                    conn.releaseInterface(intf)
                    conn.close()
                    Result.success("USB OTG केबल से सीधा प्रिंट भेज दिया गया!")
                }

                ConnectionType.BLUETOOTH -> {
                    val firstBmp = applyFilterAndTransform(pages.first())
                        ?: return@withContext Result.failure(Exception("इमेज प्रोसेस नहीं हो पाई"))
                    val escPosBytes = convertBitmapToEscPosRaster(firstBmp)
                    firstBmp.recycle()

                    val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager
                    val btDevice = btManager.adapter?.getRemoteDevice(printer.address)
                        ?: return@withContext Result.failure(Exception("Bluetooth प्रिंटर नहीं मिला"))

                    val sppUuid = java.util.UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
                    @Suppress("MissingPermission")
                    val btSocket = btDevice.createRfcommSocketToServiceRecord(sppUuid)
                    @Suppress("MissingPermission")
                    btSocket.connect()
                    val out = btSocket.outputStream
                    repeat(settings.copies.coerceIn(1, 50)) {
                        out.write(escPosBytes)
                        out.write(byteArrayOf(0x1B, 0x64, 0x04))
                    }
                    out.flush()
                    btSocket.close()
                    Result.success("Bluetooth प्रिंटर पर प्रिंट पूरा हुआ!")
                }
            }
        } catch (e: Exception) {
            Result.failure(Exception("प्रिंट त्रुटि: ${e.message ?: "कनेक्शन विफल"}"))
        }
    }

    private fun convertBitmapToEscPosRaster(src: Bitmap): ByteArray {
        val targetWidth = 384
        val scale = targetWidth.toFloat() / src.width.toFloat()
        val targetHeight = (src.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, targetWidth, targetHeight, true)

        val widthBytes = (targetWidth + 7) / 8
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x1B, 0x40))
        out.write(
            byteArrayOf(
                0x1D, 0x76, 0x30, 0x00,
                (widthBytes and 0xFF).toByte(),
                ((widthBytes shr 8) and 0xFF).toByte(),
                (targetHeight and 0xFF).toByte(),
                ((targetHeight shr 8) and 0xFF).toByte()
            )
        )

        for (y in 0 until targetHeight) {
            for (xByte in 0 until widthBytes) {
                var slice: Int = 0
                for (bit in 0 until 8) {
                    val x = xByte * 8 + bit
                    if (x < targetWidth) {
                        val pixel = scaled.getPixel(x, y)
                        val r = Color.red(pixel)
                        val g = Color.green(pixel)
                        val b = Color.blue(pixel)
                        val lum = (0.299 * r + 0.587 * g + 0.114 * b).toInt()
                        if (lum < 140) {
                            slice = slice or (1 shl (7 - bit))
                        }
                    }
                }
                out.write(slice)
            }
        }
        scaled.recycle()
        return out.toByteArray()
    }

    fun shareFile(file: File, mimeType: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, "Share Document").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
