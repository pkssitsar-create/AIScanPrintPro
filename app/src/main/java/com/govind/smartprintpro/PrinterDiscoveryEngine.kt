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
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Collections

class PrinterDiscoveryEngine(private val context: Context) {

    private val _scanState = MutableStateFlow<PrinterScanState>(PrinterScanState.Idle)
    val scanState: StateFlow<PrinterScanState> = _scanState

    suspend fun startFullScan(manualIp: String? = null) = withContext(Dispatchers.IO) {
        _scanState.value = PrinterScanState.Scanning
        val found = Collections.synchronizedList(mutableListOf<DiscoveredPrinter>())

        // 1. USB OTG Connected Printers
        found.addAll(scanUsbPrinters())

        // 2. Paired Bluetooth Printers
        found.addAll(scanBluetoothPrinters())

        // 3. Manual IP Check
        if (!manualIp.isNullOrBlank()) {
            val cleanIp = manualIp.trim()
            if (isPortOpen(cleanIp, 9100, 1500) || isPortOpen(cleanIp, 631, 1500) || isPortOpen(cleanIp, 80, 1500)) {
                found.add(
                    DiscoveredPrinter(
                        id = "manual_$cleanIp",
                        name = "Network Printer ($cleanIp)",
                        address = cleanIp,
                        type = ConnectionType.WIFI,
                        port = 9100
                    )
                )
            }
        }

        // 4. Real mDNS / NSD Discovery + Local Subnet Scan
        if (isWifiConnected()) {
            val nsdJob = async { discoverViaNsd(found) }
            val subnetJob = async { found.addAll(scanWifiSubnet()) }
            nsdJob.await()
            subnetJob.await()
        } else {
            delay(1500)
        }

        val unique = found.distinctBy { it.address }
        if (unique.isNotEmpty()) {
            _scanState.value = PrinterScanState.Found(unique)
        } else {
            if (!isWifiConnected()) {
                _scanState.value = PrinterScanState.Error(
                    message = "कोई USB या Bluetooth प्रिंटर जुड़ा नहीं मिला। Wi-Fi प्रिंटर खोजने के लिए Wi-Fi चालू करें या नीचे IP डालें।",
                    settingsAction = Settings.ACTION_WIFI_SETTINGS,
                    actionLabel = "Wi-Fi Settings खोलें"
                )
            } else {
                _scanState.value = PrinterScanState.Error(
                    message = "नेटवर्क पर प्रिंटर नहीं मिला। प्रिंटर का IP (जैसे 192.168.1.50 या Wi-Fi Direct 192.168.223.1) डालकर Connect दबाएं।"
                )
            }
        }
    }

    private suspend fun discoverViaNsd(targetList: MutableList<DiscoveredPrinter>) = withContext(Dispatchers.Main) {
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return@withContext
        val serviceTypes = listOf("_ipp._tcp.", "_pdl-datastream._tcp.", "_printer._tcp.")
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()

        serviceTypes.forEach { serviceType ->
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(service: NsdServiceInfo) {
                    try {
                        @Suppress("DEPRECATION")
                        nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                            override fun onServiceResolved(resolved: NsdServiceInfo) {
                                @Suppress("DEPRECATION")
                                val hostIp = resolved.host?.hostAddress ?: return
                                targetList.add(
                                    DiscoveredPrinter(
                                        id = "nsd_$hostIp",
                                        name = resolved.serviceName.ifBlank { "Wi-Fi Printer ($hostIp)" },
                                        address = hostIp,
                                        type = ConnectionType.WIFI,
                                        port = if (resolved.port > 0) resolved.port else 9100
                                    )
                                )
                            }
                        })
                    } catch (_: Exception) {
                    }
                }
                override fun onServiceLost(service: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            try {
                nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
                listeners.add(listener)
            } catch (_: Exception) {
            }
        }

        delay(3500)
        listeners.forEach {
            try {
                nsdManager.stopServiceDiscovery(it)
            } catch (_: Exception) {
            }
        }
    }

    private fun scanUsbPrinters(): List<DiscoveredPrinter> {
        val list = mutableListOf<DiscoveredPrinter>()
        try {
            val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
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
                if (isPrinter || usbManager.deviceList.size == 1) {
                    val label = device.productName?.takeIf { it.isNotBlank() }
                        ?: "USB OTG Printer (${device.vendorId}:${device.productId})"
                    list.add(
                        DiscoveredPrinter(
                            id = "usb_${device.deviceId}",
                            name = label,
                            address = "USB-OTG-${device.deviceId}",
                            type = ConnectionType.USB_OTG,
                            port = 0
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    @SuppressLint("MissingPermission")
    private fun scanBluetoothPrinters(): List<DiscoveredPrinter> {
        val list = mutableListOf<DiscoveredPrinter>()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_CONNECT
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return emptyList()
            }
            val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter: BluetoothAdapter? = btManager?.adapter
            if (adapter != null && adapter.isEnabled) {
                adapter.bondedDevices?.forEach { dev ->
                    list.add(
                        DiscoveredPrinter(
                            id = "bt_${dev.address}",
                            name = dev.name ?: "Bluetooth Printer",
                            address = dev.address,
                            type = ConnectionType.BLUETOOTH,
                            port = 0
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    private suspend fun scanWifiSubnet(): List<DiscoveredPrinter> = withContext(Dispatchers.IO) {
        val results = mutableListOf<DiscoveredPrinter>()
        try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val ipInt = wifiManager?.connectionInfo?.ipAddress ?: 0
            if (ipInt == 0) return@withContext emptyList()

            val prefix = "${ipInt and 0xff}.${ipInt shr 8 and 0xff}.${ipInt shr 16 and 0xff}"
            val selfLast = ipInt shr 24 and 0xff

            val specialIps = listOf("192.168.223.1", "192.168.192.168", "192.168.0.1")
            val allTargets = (1..254).filter { it != selfLast }.map { "$prefix.$it" } + specialIps

            val checks = allTargets.distinct().map { targetIp ->
                async {
                    if (isPortOpen(targetIp, 9100, 220) || isPortOpen(targetIp, 631, 220)) {
                        DiscoveredPrinter(
                            id = "wifi_$targetIp",
                            name = "Wi-Fi Printer ($targetIp)",
                            address = targetIp,
                            type = ConnectionType.WIFI,
                            port = 9100
                        )
                    } else null
                }
            }
            results.addAll(checks.awaitAll().filterNotNull())
        } catch (_: Exception) {
        }
        results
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
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }
}
