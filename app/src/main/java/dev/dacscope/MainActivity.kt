
package dev.dacscope

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val USB_PERMISSION_ACTION = "dev.dacscope.USB_PERMISSION"
private const val USB_GET_DESCRIPTOR = 0x06
private const val USB_DESCRIPTOR_DEVICE = 0x01
private const val USB_DESCRIPTOR_CONFIGURATION = 0x02
private const val USB_TIMEOUT_MS = 1500

data class DescriptorEntry(
    val offset: Int,
    val length: Int,
    val type: Int,
    val name: String,
    val hex: String
)

data class EndpointInfo(
    val address: Int,
    val direction: String,
    val transferType: String,
    val maxPacketSize: Int,
    val interval: Int
)

data class InterfaceInfo(
    val id: Int,
    val alternateSetting: Int,
    val interfaceClass: Int,
    val subclass: Int,
    val protocol: Int,
    val endpoints: List<EndpointInfo>
)

data class DeviceReport(
    val deviceName: String,
    val vendorId: Int,
    val productId: Int,
    val deviceId: Int,
    val manufacturer: String?,
    val product: String?,
    val version: String?,
    val interfaces: List<InterfaceInfo>,
    val deviceDescriptorHex: String?,
    val configurationDescriptorHex: String?,
    val descriptors: List<DescriptorEntry>,
    val warnings: List<String>
) {
    fun json(): String = JSONObject().apply {
        put("app", "DACscope")
        put("appVersion", "0.2.0")
        put(
            "capturedAt",
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
                .format(Date())
        )

        put("device", JSONObject().apply {
            put("usbDeviceName", deviceName)
            put("deviceId", deviceId)
            put("vendorId", vendorId)
            put("productId", productId)
            put("manufacturer", manufacturer ?: JSONObject.NULL)
            put("product", product ?: JSONObject.NULL)
            put("version", version ?: JSONObject.NULL)
        })

        put("rawDescriptors", JSONObject().apply {
            put("device", deviceDescriptorHex ?: JSONObject.NULL)
            put("configuration", configurationDescriptorHex ?: JSONObject.NULL)
        })

        put("parsedDescriptors", JSONArray().apply {
            descriptors.forEach { d ->
                put(JSONObject().apply {
                    put("offset", d.offset)
                    put("length", d.length)
                    put("type", d.type)
                    put("name", d.name)
                    put("hex", d.hex)
                })
            }
        })

        put("interfaces", JSONArray().apply {
            interfaces.forEach { i ->
                put(JSONObject().apply {
                    put("id", i.id)
                    put("alternateSetting", i.alternateSetting)
                    put("class", i.interfaceClass)
                    put("subclass", i.subclass)
                    put("protocol", i.protocol)
                    put("endpoints", JSONArray().apply {
                        i.endpoints.forEach { e ->
                            put(JSONObject().apply {
                                put("address", e.address)
                                put("direction", e.direction)
                                put("transferType", e.transferType)
                                put("maxPacketSize", e.maxPacketSize)
                                put("interval", e.interval)
                            })
                        }
                    })
                })
            }
        })

        put("warnings", JSONArray(warnings))
        put(
            "safety",
            "Read-only standard USB descriptor inspection. No vendor commands or firmware writes."
        )
    }.toString(2)

    fun txt(): String = buildString {
        appendLine("DACscope USB Diagnostic Report")
        appendLine("Version: 0.2.0")
        appendLine("Captured: ${Date()}")
        appendLine()
        appendLine("DEVICE")
        appendLine("Name: $deviceName")
        appendLine("VID:PID: %04X:%04X".format(vendorId, productId))
        appendLine("Device ID: $deviceId")
        appendLine("Manufacturer: ${manufacturer ?: "Unavailable"}")
        appendLine("Product: ${product ?: "Unavailable"}")
        appendLine("Version: ${version ?: "Unavailable"}")
        appendLine()

        appendLine("DEVICE DESCRIPTOR")
        appendLine(deviceDescriptorHex ?: "Unavailable")
        appendLine()

        appendLine("CONFIGURATION DESCRIPTOR")
        appendLine(configurationDescriptorHex ?: "Unavailable")
        appendLine()

        appendLine("PARSED DESCRIPTORS")
        descriptors.forEach {
            appendLine(
                "Offset ${it.offset} | Length ${it.length} | " +
                    "Type 0x%02X | %s".format(it.type, it.name)
            )
            appendLine(it.hex)
        }

        appendLine()
        appendLine("ANDROID INTERFACE METADATA")
        interfaces.forEach { i ->
            appendLine(
                "Interface ${i.id}, Alt ${i.alternateSetting}, " +
                    "Class ${i.interfaceClass}, Subclass ${i.subclass}, " +
                    "Protocol ${i.protocol}"
            )
            i.endpoints.forEach { e ->
                appendLine(
                    "  Endpoint 0x%02X %s %s Packet=%d Interval=%d".format(
                        e.address,
                        e.direction,
                        e.transferType,
                        e.maxPacketSize,
                        e.interval
                    )
                )
            }
        }

        appendLine()
        appendLine("WARNINGS")
        warnings.forEach { appendLine("- $it") }
        appendLine()
        appendLine("Safety: read-only. No vendor-specific writes were performed.")
    }
}

class MainActivity : ComponentActivity() {

    private var report by mutableStateOf<DeviceReport?>(null)
    private var status by mutableStateOf(
        "Sambungkan DAC melalui OTG, kemudian mulai pemindaian."
    )
    private var error by mutableStateOf<String?>(null)
    private var scanning by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {

                val jsonLauncher =
                    rememberLauncherForActivityResult(
                        ActivityResultContracts.CreateDocument("application/json")
                    ) { uri ->
                        if (uri != null) {
                            report?.let { writeFile(uri, it.json()) }
                        }
                    }

                val txtLauncher =
                    rememberLauncherForActivityResult(
                        ActivityResultContracts.CreateDocument("text/plain")
                    ) { uri ->
                        if (uri != null) {
                            report?.let { writeFile(uri, it.txt()) }
                        }
                    }

                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(
                                    "DACscope",
                                    style = MaterialTheme.typography.headlineLarge
                                )
                                Text(
                                    "USB Descriptor Inspector · 0.2.0",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                Icons.Default.GraphicEq,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }

                        Card {
                            Column(
                                Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "USB DEVICE SCANNER",
                                    style = MaterialTheme.typography.labelLarge
                                )
                                Text(status)

                                Button(
                                    onClick = { scanUsb() },
                                    enabled = !scanning,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Default.Usb, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(if (scanning) "Scanning..." else "Scan USB")
                                }
                            }
                        }

                        error?.let {
                            Text(
                                it,
                                color = MaterialTheme.colorScheme.error
                            )
                        }

                        report?.let { r ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        jsonLauncher.launch("dacscope-report.json")
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Export JSON")
                                }

                                OutlinedButton(
                                    onClick = {
                                        txtLauncher.launch("dacscope-report.txt")
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Export TXT")
                                }
                            }

                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                item {
                                    Card {
                                        Column(Modifier.padding(12.dp)) {
                                            Text(
                                                r.product ?: r.deviceName,
                                                style = MaterialTheme.typography.titleLarge
                                            )
                                            Text(
                                                "VID:PID %04X:%04X".format(
                                                    r.vendorId,
                                                    r.productId
                                                )
                                            )
                                            Text("Manufacturer: ${r.manufacturer ?: "Unavailable"}")
                                            Text("USB node: ${r.deviceName}")
                                        }
                                    }
                                }

                                item {
                                    Text(
                                        "RAW DEVICE DESCRIPTOR",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }

                                item {
                                    RawDataCard(
                                        r.deviceDescriptorHex ?: "Unavailable"
                                    )
                                }

                                item {
                                    Text(
                                        "RAW CONFIGURATION DESCRIPTOR",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }

                                item {
                                    RawDataCard(
                                        r.configurationDescriptorHex ?: "Unavailable"
                                    )
                                }

                                item {
                                    Text(
                                        "PARSED DESCRIPTORS",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }

                                items(r.descriptors) { d ->
                                    Card {
                                        Column(Modifier.padding(12.dp)) {
                                            Text(
                                                d.name,
                                                style = MaterialTheme.typography.titleSmall
                                            )
                                            Text(
                                                "Offset ${d.offset} · Length ${d.length} · Type 0x%02X".format(
                                                    d.type
                                                ),
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                            Text(
                                                d.hex,
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                    }
                                }

                                item {
                                    Text(
                                        "ANDROID INTERFACE METADATA",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }

                                items(r.interfaces) { i ->
                                    Card {
                                        Column(Modifier.padding(12.dp)) {
                                            Text(
                                                "Interface ${i.id} · Alt ${i.alternateSetting}",
                                                style = MaterialTheme.typography.titleMedium
                                            )
                                            Text(
                                                "Class ${i.interfaceClass} · " +
                                                    "Subclass ${i.subclass} · " +
                                                    "Protocol ${i.protocol}"
                                            )
                                            i.endpoints.forEach { e ->
                                                Text(
                                                    "EP 0x%02X · %s · %s · Packet %d".format(
                                                        e.address,
                                                        e.direction,
                                                        e.transferType,
                                                        e.maxPacketSize
                                                    ),
                                                    style = MaterialTheme.typography.bodySmall
                                                )
                                            }
                                        }
                                    }
                                }

                                item {
                                    Text(
                                        "WARNINGS & LIMITATIONS",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }

                                items(r.warnings) { warning ->
                                    Text(
                                        "• $warning",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }

                        Text(
                            "READ-ONLY MODE · No vendor writes · No firmware changes",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
            }
        }
    }

    private fun scanUsb() {
        error = null
        report = null
        scanning = true

        val manager = getSystemService(Context.USB_SERVICE) as UsbManager
        val devices = manager.deviceList.values.toList()

        if (devices.isEmpty()) {
            scanning = false
            status = "Tidak ada perangkat USB. Periksa OTG, kabel, dan daya DAC."
            return
        }

        val device = devices.firstOrNull { d ->
            d.deviceClass == UsbConstants.USB_CLASS_AUDIO ||
                (0 until d.interfaceCount).any {
                    d.getInterface(it).interfaceClass ==
                        UsbConstants.USB_CLASS_AUDIO
                }
        } ?: devices.first()

        if (!manager.hasPermission(device)) {
            status = "Menunggu izin USB untuk ${device.deviceName}."

            val permissionIntent = PendingIntent.getBroadcast(
                this,
                0,
                Intent(USB_PERMISSION_ACTION).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )

            
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    try {
                        unregisterReceiver(this)
                    } catch (_: Exception) {
                        // Receiver mungkin sudah dilepas.
                    }

                    val granted = intent.getBooleanExtra(
                        UsbManager.EXTRA_PERMISSION_GRANTED,
                        false
                    )

                    if (granted) {
                        inspectDevice(device)
                    } else {
                        scanning = false
                        status = "Izin USB ditolak."
                    }
                }
            }

            val filter = IntentFilter(USB_PERMISSION_ACTION)

            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(receiver, filter)
            }

            manager.requestPermission(device, permissionIntent)
            return
        }

        inspectDevice(device)
    }

    private fun inspectDevice(device: UsbDevice) {
        scanning = true
        error = null
        status = "Membaca descriptor USB..."

        Thread {
            try {
                val manager = getSystemService(Context.USB_SERVICE) as UsbManager
                val connection = manager.openDevice(device)

                if (connection == null) {
                    runOnUiThread {
                        scanning = false
                        error = "Tidak dapat membuka koneksi USB."
                    }
                    return@Thread
                }

                val deviceBytes = readDescriptor(
                    connection,
                    USB_DESCRIPTOR_DEVICE,
                    0,
                    18
                )

                val configHeader = readDescriptor(
                    connection,
                    USB_DESCRIPTOR_CONFIGURATION,
                    0,
                    9
                )

                var configBytes: ByteArray? = null

                if (configHeader != null && configHeader.size >= 4) {
                    val totalLength =
                        (configHeader[2].toInt() and 0xFF) or
                        ((configHeader[3].toInt() and 0xFF) shl 8)

                    if (totalLength >= 9 && totalLength <= 4096) {
                        configBytes = readDescriptor(
                            connection,
                            USB_DESCRIPTOR_CONFIGURATION,
                            0,
                            totalLength
                        )
                    }
                }

                connection.close()

                val interfaces = mutableListOf<InterfaceInfo>()

                for (i in 0 until device.interfaceCount) {
                    val intf = device.getInterface(i)
                    val endpoints = mutableListOf<EndpointInfo>()

                    for (j in 0 until intf.endpointCount) {
                        val ep = intf.getEndpoint(j)

                        val direction = if (
                            ep.direction == UsbConstants.USB_DIR_IN
                        ) "IN" else "OUT"

                        val transfer = when (ep.type) {
                            UsbConstants.USB_ENDPOINT_XFER_CONTROL -> "Control"
                            UsbConstants.USB_ENDPOINT_XFER_ISOC -> "Isochronous"
                            UsbConstants.USB_ENDPOINT_XFER_BULK -> "Bulk"
                            UsbConstants.USB_ENDPOINT_XFER_INT -> "Interrupt"
                            else -> "Unknown"
                        }

                        endpoints.add(
                            EndpointInfo(
                                address = ep.address,
                                direction = direction,
                                transferType = transfer,
                                maxPacketSize = ep.maxPacketSize,
                                interval = ep.interval
                            )
                        )
                    }

                    interfaces.add(
                        InterfaceInfo(
                            id = intf.id,
                            alternateSetting = intf.alternateSetting,
                            interfaceClass = intf.interfaceClass,
                            subclass = intf.interfaceSubclass,
                            protocol = intf.interfaceProtocol,
                            endpoints = endpoints
                        )
                    )
                }

                val parsed = parseDescriptors(configBytes)
                val warnings = mutableListOf<String>()

                if (deviceBytes == null) {
                    warnings.add("Device descriptor tidak berhasil dibaca.")
                }

                if (configBytes == null) {
                    warnings.add("Configuration descriptor tidak berhasil dibaca.")
                }

                if (deviceBytes != null || configBytes != null) {
                    warnings.add(
                        "Pembacaan menggunakan standard USB GET_DESCRIPTOR."
                    )
                }

                val result = DeviceReport(
                    deviceName = device.deviceName,
                    vendorId = device.vendorId,
                    productId = device.productId,
                    deviceId = device.deviceId,
                    manufacturer = runCatching {
                        device.manufacturerName
                    }.getOrNull(),
                    product = runCatching {
                        device.productName
                    }.getOrNull(),
                    version = runCatching {
                        device.version
                    }.getOrNull(),
                    interfaces = interfaces,
                    deviceDescriptorHex = deviceBytes?.toHex(),
                    configurationDescriptorHex = configBytes?.toHex(),
                    descriptors = parsed,
                    warnings = warnings
                )

                runOnUiThread {
                    report = result
                    scanning = false
                    status = "Pemindaian selesai."
                }
            } catch (e: Exception) {
                runOnUiThread {
                    scanning = false
                    error = e.message ?: "Terjadi kesalahan saat membaca USB."
                    status = "Pemindaian gagal."
                }
            }
        }.start()
    }

    private fun readDescriptor(
        connection: UsbDeviceConnection,
        descriptorType: Int,
        index: Int,
        length: Int
    ): ByteArray? {
        val buffer = ByteArray(length)

        val received = connection.controlTransfer(
            0x80,
            USB_GET_DESCRIPTOR,
            (descriptorType shl 8) or index,
            0,
            buffer,
            length,
            USB_TIMEOUT_MS
        )

        return if (received > 0) {
            buffer.copyOf(received)
        } else {
            null
        }
    }

    private fun parseDescriptors(data: ByteArray?): List<DescriptorEntry> {
        if (data == null) return emptyList()

        val result = mutableListOf<DescriptorEntry>()
        var offset = 0

        while (offset + 2 <= data.size) {
            val length = data[offset].toInt() and 0xFF
            val type = data[offset + 1].toInt() and 0xFF

            if (length < 2 || offset + length > data.size) break

            val bytes = data.copyOfRange(offset, offset + length)

            val name = when (type) {
                0x02 -> "Configuration Descriptor"
                0x04 -> "Interface Descriptor"
                0x05 -> "Endpoint Descriptor"
                0x21 -> "HID Descriptor"
                0x24 -> "Class-specific Interface Descriptor"
                0x25 -> "Class-specific Endpoint Descriptor"
                else -> "Unknown Descriptor"
            }

            result.add(
                DescriptorEntry(
                    offset = offset,
                    length = length,
                    type = type,
                    name = name,
                    hex = bytes.toHex()
                )
            )

            offset += length
        }

        return result
    }

    private fun ByteArray.toHex(): String {
        return joinToString(" ") {
            "%02X".format(it.toInt() and 0xFF)
        }
    }

    private fun writeFile(uri: Uri, content: String) {
        try {
            contentResolver.openOutputStream(uri)?.use {
                it.write(content.toByteArray(Charsets.UTF_8))
            }
        } catch (e: Exception) {
            error = "Gagal menyimpan file: ${e.message}"
        }
    }
}

@Composable
private fun RawDataCard(value: String) {
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = value,
            modifier = Modifier.padding(12.dp),
            style = MaterialTheme.typography.bodySmall
        )
    }
}
