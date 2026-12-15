package com.govind.smartprintpro

import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.print.PrintAttributes
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.FileInputStream
import java.net.InetSocketAddress
import java.net.Socket

class SmartPrintService : PrintService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession {
        val engine = PrinterDiscoveryEngine(this)
        return object : PrinterDiscoverySession() {
            override fun onStartPrinterDiscovery(priorityList: MutableList<PrinterId>) {
                serviceScope.launch {
                    engine.startFullScan()
                    val state = engine.scanState.value
                    if (state is PrinterScanState.Found) {
                        val infos = state.printers.map { p ->
                            val pid = generatePrinterId(p.id)
                            val caps = PrinterCapabilitiesInfo.Builder(pid)
                                .addMediaSize(PrintAttributes.MediaSize.ISO_A4, true)
                                .addMediaSize(PrintAttributes.MediaSize.NA_LETTER, false)
                                .addResolution(
                                    PrintAttributes.Resolution("300dpi", "300 DPI", 300, 300),
                                    true
                                )
                                .setColorModes(
                                    PrintAttributes.COLOR_MODE_COLOR or PrintAttributes.COLOR_MODE_MONOCHROME,
                                    PrintAttributes.COLOR_MODE_COLOR
                                )
                                .build()

                            PrinterInfo.Builder(pid, p.name, PrinterInfo.STATUS_IDLE)
                                .setDescription(p.address)
                                .setCapabilities(caps)
                                .build()
                        }
                        addPrinters(infos)
                    }
                }
            }

            override fun onStopPrinterDiscovery() {}
            override fun onValidatePrinters(printerIds: MutableList<PrinterId>) {}
            override fun onStartPrinterStateTracking(printerId: PrinterId) {}
            override fun onStopPrinterStateTracking(printerId: PrinterId) {}
            override fun onDestroy() {}
        }
    }

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        printJob.cancel()
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        printJob.start()
        serviceScope.launch {
            try {
                val desc = printJob.info.printerId?.localId ?: ""
                val ip = desc.removePrefix("wifi_").removePrefix("manual_")
                val pfd = printJob.document.data
                if (pfd != null && ip.contains(".")) {
                    val bytes = FileInputStream(pfd.fileDescriptor).readBytes()
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(ip, 9100), 3000)
                        socket.getOutputStream().write(bytes)
                        socket.getOutputStream().flush()
                    }
                    pfd.close()
                }
                printJob.complete()
            } catch (e: Exception) {
                printJob.fail(e.message ?: "Print failed")
            }
        }
    }
}
