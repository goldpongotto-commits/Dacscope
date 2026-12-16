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
private const val APP_VERSION = "0.4.0"

data class DescriptorEntry(
    val offset: Int, val length: Int, val type: Int, val name: String, val hex: String
)

data class EndpointInfo(
    val address: Int, val direction: String, val transferType: String,
    val maxPacketSize: Int, val interval: Int
)

data class InterfaceInfo(
    val id: Int, val alternateSetting: Int, val interfaceClass: Int,
    val subclass: Int, val protocol: Int, val endpoints: List<EndpointInfo>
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
    val warnings: List<String>,
    val uac: UacDecodeResult,
    val topology: UacTopologyResult
) {
    fun json(): String = JSONObject().apply {
        put("app", "DACscope")
        put("appVersion", APP_VERSION)
        put("capturedAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date()))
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
        put("uac", JSONObject().apply {
            put("version", uac.version ?: JSONObject.NULL)
            put("bcdADC", uac.bcdAdc?.let { "0x%04X".format(it) } ?: JSONObject.NULL)
            put("audioFormats", JSONArray().apply {
                uac.audioFormats.forEach { f ->
                    put(JSONObject().apply {
                        put("interfaceNumber", f.interfaceNumber)
                        put("alternateSetting", f.alternateSetting)
                        put("direction", f.direction)
                        put("formatType", f.formatType)
                        put("channels", f.channels)
                        put("subframeSizeBytes", f.subframeSizeBytes)
                        put("bitResolution", f.bitResolution)
                        put("sampleRatesHz", JSONArray(f.sampleRatesHz))
                        put("sampleRateMinHz", f.sampleRateMinHz ?: JSONObject.NULL)
                        put("sampleRateMaxHz", f.sampleRateMaxHz ?: JSONObject.NULL)
                        put("continuousSampleRateRange", f.hasContinuousSampleRateRange)
                    })
                }
            })
            put("warnings", JSONArray(uac.warnings))
        })
        put("audioControlTopology", JSONObject().apply {
            put("supported", topology.isSupported)
            put("audioControlInterfaces", JSONArray(topology.audioControlInterfaces))
            put("entities", JSONArray().apply {
                topology.entities.forEach { e ->
                    put(JSONObject().apply {
                        put("id", e.id)
                        put("subtype", e.subtype)
                        put("type", e.typeName)
                        put("terminalType", e.terminalType ?: JSONObject.NULL)
                        put("sourceIds", JSONArray(e.sourceIds))
                        put("channels", e.channels ?: JSONObject.NULL)
                        put("channelConfig", e.channelConfig ?: JSONObject.NULL)
                        put("description", e.description ?: JSONObject.NULL)
                        put("rawControlBitsByChannel", JSONArray(e.rawControlBitsByChannel))
                        put("controls", JSONArray().apply {
                            e.controls.forEach { c ->
                                put(JSONObject().apply {
                                    put("channel", c.channel)
                                    put("bit", c.bit)
                                    put("name", c.name)
                                    put("advertised", c.advertised)
                                })
                            }
                        })
                    })
                }
            })
            put("warnings", JSONArray(topology.warnings))
        })
        put("parsedDescriptors", JSONArray().apply {
            descriptors.forEach { d ->
                put(JSONObject().apply {
                    put("offset", d.offset); put("length", d.length)
                    put("type", d.type); put("name", d.name); put("hex", d.hex)
                })
            }
        })
        put("interfaces", JSONArray().apply {
            interfaces.forEach { i ->
                put(JSONObject().apply {
                    put("id", i.id); put("alternateSetting", i.alternateSetting)
                    put("class", i.interfaceClass); put("subclass", i.subclass)
                    put("protocol", i.protocol)
                    put("endpoints", JSONArray().apply {
                        i.endpoints.forEach { e ->
                            put(JSONObject().apply {
                                put("address", e.address); put("direction", e.direction)
                                put("transferType", e.transferType)
                                put("maxPacketSize", e.maxPacketSize); put("interval", e.interval)
                            })
                        }
                    })
                })
            }
        })
        put("warnings", JSONArray(warnings))
        put("safety", "Read-only standard USB descriptor inspection. No vendor commands or firmware writes.")
    }.toString(2)

    fun txt(): String = buildString {
        appendLine("DACscope USB Diagnostic Report")
        appendLine("Version: $APP_VERSION")
        appendLine("Captured: ${Date()}")
        appendLine()
        appendLine("DEVICE")
        appendLine("Name: $deviceName")
        appendLine("VID:PID: %04X:%04X".format(vendorId, productId))
        appendLine("Device ID: $deviceId")
        appendLine("Manufacturer: ${manufacturer ?: "Unavailable"}")
        appendLine("Product: ${product ?: "Unavailable"}")
        appendLine("Device version: ${version ?: "Unavailable"}")
        appendLine()
        appendLine("USB AUDIO CLASS")
        appendLine("Detected version: ${uac.version ?: "Not detected"}")
        appendLine("bcdADC: ${uac.bcdAdc?.let { "0x%04X".format(it) } ?: "Unavailable"}")
        if (uac.audioFormats.isEmpty()) appendLine("No supported Type I PCM formats decoded.")
        uac.audioFormats.forEachIndexed { index, f ->
            appendLine("Audio format ${index + 1}")
            appendLine("  Interface / alternate: ${f.interfaceNumber} / ${f.alternateSetting}")
            appendLine("  Direction: ${f.direction}")
            appendLine("  Channels: ${f.channels}")
            appendLine("  Subframe size: ${f.subframeSizeBytes} byte(s)")
            appendLine("  Bit resolution: ${f.bitResolution}-bit")
            if (f.hasContinuousSampleRateRange) {
                appendLine("  Sample rate range: ${f.sampleRateMinHz}–${f.sampleRateMaxHz} Hz (continuous)")
            } else appendLine("  Sample rates: ${f.sampleRatesHz.joinToString(", ")} Hz")
        }
        appendLine()
        appendLine("AUDIOCONTROL TOPOLOGY")
        appendLine("UAC 1.0 topology supported: ${topology.isSupported}")
        appendLine("AudioControl interfaces: ${topology.audioControlInterfaces}")
        topology.entities.forEach { e ->
            appendLine("Entity ${e.id}: ${e.typeName}")
            if (e.terminalType != null) appendLine("  Terminal type: 0x%04X".format(e.terminalType))
            if (e.sourceIds.isNotEmpty()) appendLine("  Sources: ${e.sourceIds.joinToString()}")
            if (e.channels != null) appendLine("  Channels: ${e.channels}, channel config: 0x%04X".format(e.channelConfig ?: 0))
            e.description?.let { appendLine("  $it") }
            if (e.rawControlBitsByChannel.isNotEmpty()) {
                e.rawControlBitsByChannel.forEachIndexed { channel, bits ->
                    appendLine("  Channel $channel control bitmap: 0x%X".format(bits))
                }
                e.controls.filter { it.advertised }.forEach {
                    appendLine("  Advertised control: ${it.name} (channel ${it.channel}, bit ${it.bit})")
                }
            }
        }
        topology.warnings.forEach { appendLine("Topology warning: $it") }
        appendLine()
        appendLine("DEVICE DESCRIPTOR")
        appendLine(deviceDescriptorHex ?: "Unavailable")
        appendLine()
        appendLine("CONFIGURATION DESCRIPTOR")
        appendLine(configurationDescriptorHex ?: "Unavailable")
        appendLine()
        appendLine("PARSED DESCRIPTORS")
        descriptors.forEach {
            appendLine("Offset ${it.offset} | Length ${it.length} | Type 0x%02X | %s".format(it.type, it.name))
            appendLine(it.hex)
        }
        appendLine()
        appendLine("ANDROID INTERFACE METADATA")
        interfaces.forEach { i ->
            appendLine("Interface ${i.id}, Alt ${i.alternateSetting}, Class ${i.interfaceClass}, Subclass ${i.subclass}, Protocol ${i.protocol}")
            i.endpoints.forEach { e ->
                appendLine("  Endpoint 0x%02X %s %s Packet=%d Interval=%d".format(
                    e.address, e.direction, e.transferType, e.maxPacketSize, e.interval
                ))
            }
        }
        appendLine()
        appendLine("UAC DECODER WARNINGS")
        uac.warnings.forEach { appendLine("- $it") }
        appendLine()
        appendLine("GENERAL WARNINGS")
        warnings.forEach { appendLine("- $it") }
        appendLine()
        appendLine("Safety: read-only. No vendor-specific writes were performed.")
    }
}

class MainActivity : ComponentActivity() {
    private var report by mutableStateOf<DeviceReport?>(null)
    private var status by mutableStateOf("Sambungkan DAC melalui OTG, kemudian mulai pemindaian.")
    private var error by mutableStateOf<String?>(null)
    private var scanning by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val jsonLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.CreateDocument("application/json")
                ) { uri -> if (uri != null) report?.let { writeFile(uri, it.json()) } }
                val txtLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.CreateDocument("text/plain")
                ) { uri -> if (uri != null) report?.let { writeFile(uri, it.txt()) } }

                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.fillMaxSize().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column {
                                Text("DACscope", style = MaterialTheme.typography.headlineLarge)
                                Text("Advanced DAC Intelligence · $APP_VERSION",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(Icons.Default.GraphicEq, contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary)
                        }
                        Card {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("USB DEVICE SCANNER", style = MaterialTheme.typography.labelLarge)
                                Text(status)
                                Button(onClick = { scanUsb() }, enabled = !scanning,
                                    modifier = Modifier.fillMaxWidth()) {
                                    Icon(Icons.Default.Usb, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(if (scanning) "Scanning..." else "Scan USB")
                                }
                            }
                        }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        report?.let { r ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { jsonLauncher.launch("dacscope-report.json") },
                                    modifier = Modifier.weight(1f)) { Text("Export JSON") }
                                OutlinedButton(onClick = { txtLauncher.launch("dacscope-report.txt") },
                                    modifier = Modifier.weight(1f)) { Text("Export TXT") }
                            }
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                item {
                                    Card {
                                        Column(Modifier.padding(12.dp)) {
                                            Text(r.product ?: r.deviceName, style = MaterialTheme.typography.titleLarge)
                                            Text("VID:PID %04X:%04X".format(r.vendorId, r.productId))
                                            Text("Manufacturer: ${r.manufacturer ?: "Unavailable"}")
                                            Text("USB node: ${r.deviceName}")
                                        }
                                    }
                                }
                                item { SectionTitle("USB AUDIO CLASS ANALYSIS") }
                                item {
                                    Card {
                                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                            Text("UAC version: ${r.uac.version ?: "Not detected"}",
                                                style = MaterialTheme.typography.titleMedium)
                                            Text("bcdADC: ${r.uac.bcdAdc?.let { "0x%04X".format(it) } ?: "Unavailable"}")
                                            if (r.uac.audioFormats.isEmpty()) Text("Belum ada format Type I PCM yang berhasil didekode.")
                                            r.uac.audioFormats.forEachIndexed { index, f ->
                                                HorizontalDivider()
                                                Text("PCM format ${index + 1}", style = MaterialTheme.typography.titleSmall)
                                                Text("Interface ${f.interfaceNumber} · Alt ${f.alternateSetting} · ${f.direction}")
                                                Text("${f.channels} channel · ${f.bitResolution}-bit · subframe ${f.subframeSizeBytes} byte")
                                                Text(if (f.hasContinuousSampleRateRange)
                                                    "Sample rate: ${f.sampleRateMinHz}–${f.sampleRateMaxHz} Hz (continuous)"
                                                else "Sample rate: ${f.sampleRatesHz.joinToString(", ")} Hz")
                                            }
                                            r.uac.warnings.forEach { Text("⚠ $it",
                                                color = MaterialTheme.colorScheme.tertiary,
                                                style = MaterialTheme.typography.bodySmall) }
                                        }
                                    }
                                }
                                item { SectionTitle("FEATURE UNIT & CONTROL CAPABILITIES") }
                                item { TopologySummaryCard(r.topology) }
                                item { SectionTitle("ENTITY GRAPH / AUDIO ROUTING") }
                                items(r.topology.entities) { entity ->
                                    EntityCard(entity, r.topology.entities)
                                }
                                item { SectionTitle("TOPOLOGY DIAGNOSTICS") }
                                item {
                                    Card {
                                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(if (r.topology.isSupported) "UAC 1.0 topology parser aktif"
                                                else "Topology belum dapat dianalisis")
                                            Text("AudioControl interface: ${r.topology.audioControlInterfaces.joinToString().ifBlank { "Tidak ditemukan" }}")
                                            if (r.topology.warnings.isEmpty()) Text("Tidak ada warning topology.")
                                            r.topology.warnings.forEach {
                                                Text("⚠ $it", color = MaterialTheme.colorScheme.tertiary,
                                                    style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    }
                                }
                                item { SectionTitle("RAW DEVICE DESCRIPTOR") }
                                item { RawDataCard(r.deviceDescriptorHex ?: "Unavailable") }
                                item { SectionTitle("RAW CONFIGURATION DESCRIPTOR") }
                                item { RawDataCard(r.configurationDescriptorHex ?: "Unavailable") }
                                item { SectionTitle("PARSED DESCRIPTORS") }
                                items(r.descriptors) { d ->
                                    Card {
                                        Column(Modifier.padding(12.dp)) {
                                            Text(d.name, style = MaterialTheme.typography.titleSmall)
                                            Text("Offset ${d.offset} · Length ${d.length} · Type 0x%02X".format(d.type),
                                                style = MaterialTheme.typography.bodySmall)
                                            Text(d.hex, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                                item { SectionTitle("ANDROID INTERFACE METADATA") }
                                items(r.interfaces) { i ->
                                    Card {
                                        Column(Modifier.padding(12.dp)) {
                                            Text("Interface ${i.id} · Alt ${i.alternateSetting}",
                                                style = MaterialTheme.typography.titleMedium)
                                            Text("Class ${i.interfaceClass} · Subclass ${i.subclass} · Protocol ${i.protocol}")
                                            i.endpoints.forEach { e ->
                                                Text("EP 0x%02X · %s · %s · Packet %d".format(
                                                    e.address, e.direction, e.transferType, e.maxPacketSize),
                                                    style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    }
                                }
                                item { SectionTitle("WARNINGS & LIMITATIONS") }
                                items(r.warnings) { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                        Text("READ-ONLY MODE · No vendor writes · No firmware changes",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary)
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
                (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_AUDIO }
        } ?: devices.first()

        if (!manager.hasPermission(device)) {
            status = "Menunggu izin USB untuk ${device.deviceName}."
            val permissionIntent = PendingIntent.getBroadcast(
                this, 0, Intent(USB_PERMISSION_ACTION).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    try { unregisterReceiver(this) } catch (_: Exception) { }
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                        inspectDevice(device)
                    } else {
                        scanning = false
                        status = "Izin USB ditolak."
                    }
                }
            }
            val filter = IntentFilter(USB_PERMISSION_ACTION)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else {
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
                    runOnUiThread { scanning = false; error = "Tidak dapat membuka koneksi USB." }
                    return@Thread
                }
                val deviceBytes = readDescriptor(connection, USB_DESCRIPTOR_DEVICE, 0, 18)
                val configHeader = readDescriptor(connection, USB_DESCRIPTOR_CONFIGURATION, 0, 9)
                var configBytes: ByteArray? = null
                if (configHeader != null && configHeader.size >= 4) {
                    val totalLength = (configHeader[2].toInt() and 0xFF) or
                        ((configHeader[3].toInt() and 0xFF) shl 8)
                    if (totalLength in 9..4096) {
                        configBytes = readDescriptor(connection, USB_DESCRIPTOR_CONFIGURATION, 0, totalLength)
                    }
                }
                connection.close()

                val interfaceList = mutableListOf<InterfaceInfo>()
                for (i in 0 until device.interfaceCount) {
                    val intf = device.getInterface(i)
                    val endpointList = mutableListOf<EndpointInfo>()
                    for (j in 0 until intf.endpointCount) {
                        val ep = intf.getEndpoint(j)
                        val direction = if (ep.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT"
                        val transfer = when (ep.type) {
                            UsbConstants.USB_ENDPOINT_XFER_CONTROL -> "Control"
                            UsbConstants.USB_ENDPOINT_XFER_ISOC -> "Isochronous"
                            UsbConstants.USB_ENDPOINT_XFER_BULK -> "Bulk"
                            UsbConstants.USB_ENDPOINT_XFER_INT -> "Interrupt"
                            else -> "Unknown"
                        }
                        endpointList.add(EndpointInfo(ep.address, direction, transfer, ep.maxPacketSize, ep.interval))
                    }
                    interfaceList.add(InterfaceInfo(intf.id, intf.alternateSetting, intf.interfaceClass,
                        intf.interfaceSubclass, intf.interfaceProtocol, endpointList))
                }

                val parsed = parseDescriptors(configBytes)
                val uacResult = UacDecoder.decode(configBytes)
                val topologyResult = UacTopologyAnalyzer.analyze(configBytes)
                val warnings = mutableListOf<String>()
                if (deviceBytes == null) warnings.add("Device descriptor tidak berhasil dibaca.")
                if (configBytes == null) warnings.add("Configuration descriptor tidak berhasil dibaca.")
                if (deviceBytes != null || configBytes != null) warnings.add("Pembacaan menggunakan standard USB GET_DESCRIPTOR.")

                val result = DeviceReport(
                    deviceName = device.deviceName,
                    vendorId = device.vendorId,
                    productId = device.productId,
                    deviceId = device.deviceId,
                    manufacturer = runCatching { device.manufacturerName }.getOrNull(),
                    product = runCatching { device.productName }.getOrNull(),
                    version = runCatching { device.version }.getOrNull(),
                    interfaces = interfaceList,
                    deviceDescriptorHex = deviceBytes?.toHex(),
                    configurationDescriptorHex = configBytes?.toHex(),
                    descriptors = parsed,
                    warnings = warnings,
                    uac = uacResult,
                    topology = topologyResult
                )
                runOnUiThread { report = result; scanning = false; status = "Pemindaian selesai." }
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
        connection: UsbDeviceConnection, descriptorType: Int, index: Int, length: Int
    ): ByteArray? {
        val buffer = ByteArray(length)
        val received = connection.controlTransfer(
            0x80, USB_GET_DESCRIPTOR, (descriptorType shl 8) or index,
            0, buffer, length, USB_TIMEOUT_MS
        )
        return if (received > 0) buffer.copyOf(received) else null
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
            result.add(DescriptorEntry(offset, length, type, name, bytes.toHex()))
            offset += length
        }
        return result
    }

    private fun ByteArray.toHex(): String =
        joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    private fun writeFile(uri: Uri, content: String) {
        try {
            contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
        } catch (e: Exception) {
            error = "Gagal menyimpan file: ${e.message}"
        }
    }
}

@Composable
private fun TopologySummaryCard(topology: UacTopologyResult) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(if (topology.isSupported) "UAC 1.0 topology analysis" else "Topology not decoded",
                style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Entities: ${topology.entities.size}")
                Text("Feature Units: ${topology.featureUnits.size}")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Input Terminals: ${topology.inputTerminals.size}")
                Text("Output Terminals: ${topology.outputTerminals.size}")
            }
            Text("AudioControl interfaces: ${topology.audioControlInterfaces.joinToString().ifBlank { "None" }}")
            if (topology.featureUnits.isEmpty()) {
                Text("Tidak ada Feature Unit yang terdeteksi.")
            } else {
                topology.featureUnits.forEach { unit ->
                    Text("Feature Unit ID ${unit.id} · source ${unit.sourceIds.firstOrNull() ?: "?"}")
                    val advertised = unit.controls.filter { it.advertised }
                    if (advertised.isEmpty()) Text("  Tidak ada kontrol yang diiklankan.")
                    else advertised.groupBy { it.channel }.forEach { (channel, controls) ->
                        Text("  Channel $channel: ${controls.joinToString { it.name }}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun EntityCard(entity: UacEntity, allEntities: List<UacEntity>) {
    val incoming = allEntities.filter { entity.id in it.sourceIds }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${entity.typeName} · Entity ID ${entity.id}",
                style = MaterialTheme.typography.titleMedium)
            entity.terminalType?.let { Text("Terminal type: 0x%04X".format(it)) }
            if (entity.channels != null) {
                Text("Channels: ${entity.channels} · Channel config: 0x%04X".format(entity.channelConfig ?: 0))
            }
            if (entity.sourceIds.isNotEmpty()) Text("Receives from: ${entity.sourceIds.joinToString()}")
            if (incoming.isNotEmpty()) Text("Feeds entity: ${incoming.joinToString { "${it.id} (${it.typeName})" }}")
            entity.description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (entity.rawControlBitsByChannel.isNotEmpty()) {
                entity.rawControlBitsByChannel.forEachIndexed { channel, bits ->
                    Text("Channel $channel bitmap: 0x%X".format(bits),
                        style = MaterialTheme.typography.bodySmall)
                }
                entity.controls.filter { it.advertised }.forEach {
                    Text("• ${it.name} advertised on channel ${it.channel}",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(value: String) {
    Text(value, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun RawDataCard(value: String) {
    Card(Modifier.fillMaxWidth()) {
        Text(value, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
    }
}
