package com.govind.smartprintpro

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

class PrinterDiscoveryEngine(private val context: Context) {

    private val _scanState = MutableStateFlow<PrinterScanState>(PrinterScanState.Idle)
    val scanState: StateFlow<PrinterScanState> = _scanState

    private val foundMap = linkedMapOf<String, DiscoveredPrinter>()
    private var nsdManager: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    suspend fun startFullScan(manualIp: String? = null) = withContext(Dispatchers.IO) {
        _scanState.value = PrinterScanState.Scanning
        foundMap.clear()

        if (!manualIp.isNullOrBlank()) {
            val cleanIp = manualIp.trim()
            if (isPortOpen(cleanIp, 9100, 600) || isPortOpen(cleanIp, 631, 600)) {
                val p = DiscoveredPrinter(
                    id = "manual_$cleanIp",
                    name = "Network Printer ($cleanIp)",
                    address = cleanIp,
                    port = 9100,
                    type = ConnectionType.WIFI
                )
                foundMap[p.id] = p
                _scanState.value = PrinterScanState.Found(foundMap.values.toList())
                return@withContext
            } else {
                _scanState.value = PrinterScanState.Error(
                    message = "IP $cleanIp पर कोई प्रिंटर रिस्पॉन्स नहीं मिला। प्रिंटर ऑन और सेम Wi-Fi पर होना ज़रूरी है।"
                )
                return@withContext
            }
        }

        // 1. Scan USB OTG Printers
        scanUsbPrinters()

        // 2. Scan Paired Bluetooth Printers
        scanBluetoothPrinters()

        // 3. Check Wi-Fi & Scan mDNS + Port 9100 Subnet in parallel
        val wifiConnected = isWifiConnected()
        if (wifiConnected) {
            startNsdDiscovery()
            scanSubnetPort9100()
            delay(1400)
            stopNsdDiscovery()
        }

        val results = foundMap.values.toList()
        if (results.isNotEmpty()) {
            _scanState.value = PrinterScanState.Found(results)
        } else if (!wifiConnected) {
            _scanState.value = PrinterScanState.Error(
                message = "Wi-Fi बंद है और कोई USB/Bluetooth प्रिंटर जुड़ा नहीं है।",
                actionLabel = "Wi-Fi ऑन करें",
                settingsAction = Settings.ACTION_WIFI_SETTINGS
            )
        } else {
            _scanState.value = PrinterScanState.Error(
                message = "कोई प्रिंटर नहीं मिला। प्रिंटर ऑन करें या नीचे Manual IP डालें।",
                actionLabel = "Wi-Fi सेटिंग्स",
                settingsAction = Settings.ACTION_WIFI_SETTINGS
            )
        }
    }

    private fun scanUsbPrinters() {
        try {
            val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
            usbManager.deviceList.values.forEach { device ->
                var isPrinter = device.deviceClass == UsbConstants.USB_CLASS_PRINTER
                if (!isPrinter) {
                    for (i in 0 until device.interfaceCount) {
                        if (device.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_PRINTER) {
                            isPrinter = true
                            break
                        }
                    }
                }
                if (isPrinter) {
                    val label = device.productName ?: "USB OTG Printer (${device.vendorId})"
                    val p = DiscoveredPrinter(
                        id = "usb_${device.deviceId}",
                        name = label,
                        address = device.deviceName,
                        type = ConnectionType.USB_OTG
                    )
                    foundMap[p.id] = p
                }
            }
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun scanBluetoothPrinters() {
        try {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter: BluetoothAdapter = bm?.adapter ?: return
            if (!adapter.isEnabled) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.BLUETOOTH_CONNECT
                    ) != PackageManager.PERMISSION_GRANTED
                ) return
            }

            adapter.bondedDevices?.forEach { dev ->
                val majorClass = dev.bluetoothClass?.majorDeviceClass
                val name = dev.name ?: "Bluetooth Printer"
                val looksLikePrinter = majorClass == 1536 ||
                        name.contains("print", true) ||
                        name.contains("pos", true) ||
                        name.contains("thermal", true) ||
                        name.contains("hp", true) ||
                        name.contains("epson", true) ||
                        name.contains("canon", true) ||
                        name.contains("brother", true)

                if (looksLikePrinter) {
                    val p = DiscoveredPrinter(
                        id = "bt_${dev.address}",
                        name = name,
                        address = dev.address,
                        type = ConnectionType.BLUETOOTH,
                        isColorSupported = false
                    )
                    foundMap[p.id] = p
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun startNsdDiscovery() {
        try {
            nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
            discoveryListener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(service: NsdServiceInfo) {
                    nsdManager?.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            val host = serviceInfo.host?.hostAddress ?: return
                            val port = if (serviceInfo.port > 0) serviceInfo.port else 9100
                            val cleanName = serviceInfo.serviceName
                                .replace("\\032", " ")
                                .trim()
                            val p = DiscoveredPrinter(
                                id = "wifi_$host",
                                name = cleanName,
                                address = host,
                                port = port,
                                type = ConnectionType.WIFI
                            )
                            foundMap[p.id] = p
                            _scanState.value = PrinterScanState.Found(foundMap.values.toList())
                        }
                    })
                }
                override fun onServiceLost(service: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            nsdManager?.discoverServices(
                "_ipp._tcp.",
                NsdManager.PROTOCOL_DNS_SD,
                discoveryListener
            )
        } catch (_: Exception) {
        }
    }

    private fun stopNsdDiscovery() {
        try {
            discoveryListener?.let { nsdManager?.stopServiceDiscovery(it) }
        } catch (_: Exception) {
        }
    }

    private suspend fun scanSubnetPort9100() = coroutineScope {
        val localIp = getLocalIpv4Address() ?: return@coroutineScope
        val prefix = localIp.substringBeforeLast(".")
        val jobs = (1..254).map { host ->
            async(Dispatchers.IO) {
                val targetIp = "$prefix.$host"
                if (targetIp != localIp && isPortOpen(targetIp, 9100, 180)) {
                    val existing = foundMap["wifi_$targetIp"]
                    if (existing == null) {
                        val p = DiscoveredPrinter(
                            id = "wifi_$targetIp",
                            name = "Wi-Fi Direct/LAN Printer ($targetIp)",
                            address = targetIp,
                            port = 9100,
                            type = ConnectionType.WIFI
                        )
                        foundMap[p.id] = p
                        _scanState.value = PrinterScanState.Found(foundMap.values.toList())
                    }
                }
            }
        }
        jobs.awaitAll()
    }

    private fun isPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun isWifiConnected(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun getLocalIpv4Address(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (_: Exception) {
        }
        return null
    }
}
