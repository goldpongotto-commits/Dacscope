package dev.dacscope

import android.app.PendingIntent
import android.content.*
import android.hardware.usb.*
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
import java.util.Date

private const val USB_PERMISSION_ACTION = "dev.dacscope.USB_PERMISSION"
private const val APP_VERSION = "0.4.1"
private const val USB_TIMEOUT_MS = 1500

data class DescriptorEntry(val offset: Int, val length: Int, val type: Int, val name: String, val hex: String)
data class EndpointInfo(val address: Int, val direction: String, val transferType: String, val maxPacketSize: Int, val interval: Int)
data class InterfaceInfo(val id: Int, val alternateSetting: Int, val interfaceClass: Int, val subclass: Int, val protocol: Int, val endpoints: List<EndpointInfo>)

data class DeviceReport(
    val deviceName: String, val vendorId: Int, val productId: Int, val deviceId: Int,
    val manufacturer: String?, val product: String?, val version: String?,
    val interfaces: List<InterfaceInfo>, val deviceDescriptorHex: String?,
    val configurationDescriptorHex: String?, val descriptors: List<DescriptorEntry>,
    val warnings: List<String>, val uac: UacDecodeResult, val topology: UacTopologyResult
) {
    fun json(): String = JSONObject().apply {
        put("app", "DACscope"); put("appVersion", APP_VERSION); put("capturedAt", Date().toString())
        put("device", JSONObject().apply {
            put("usbDeviceName", deviceName); put("deviceId", deviceId); put("vendorId", vendorId)
            put("productId", productId); put("manufacturer", manufacturer ?: JSONObject.NULL)
            put("product", product ?: JSONObject.NULL); put("version", version ?: JSONObject.NULL)
        })
        put("rawDescriptors", JSONObject().apply {
            put("device", deviceDescriptorHex ?: JSONObject.NULL)
            put("configuration", configurationDescriptorHex ?: JSONObject.NULL)
        })
        put("uac", JSONObject().apply {
            put("version", uac.version ?: JSONObject.NULL); put("bcdADC", uac.bcdAdc ?: JSONObject.NULL)
            put("audioFormats", JSONArray().apply { uac.audioFormats.forEach { f ->
                put(JSONObject().apply {
                    put("interfaceNumber", f.interfaceNumber); put("alternateSetting", f.alternateSetting)
                    put("direction", f.direction); put("formatType", f.formatType); put("channels", f.channels)
                    put("subframeSizeBytes", f.subframeSizeBytes); put("bitResolution", f.bitResolution)
                    put("sampleRatesHz", JSONArray(f.sampleRatesHz)); put("sampleRateMinHz", f.sampleRateMinHz ?: JSONObject.NULL)
                    put("sampleRateMaxHz", f.sampleRateMaxHz ?: JSONObject.NULL)
                    put("continuousSampleRateRange", f.hasContinuousSampleRateRange)
                })
            } })
            put("warnings", JSONArray(uac.warnings))
        })
        put("audioControlTopology", JSONObject().apply {
            put("supported", topology.isSupported)
            put("audioControlInterfaceCount", topology.audioControlInterfaces.size)
            put("audioControlInterfaceIds", JSONArray(topology.audioControlInterfaces))
            put("entities", JSONArray().apply { topology.entities.forEach { e ->
                put(JSONObject().apply {
                    put("id", e.id); put("subtype", e.subtype); put("type", e.typeName)
                    put("terminalType", e.terminalType ?: JSONObject.NULL); put("sourceIds", JSONArray(e.sourceIds))
                    put("channels", e.channels ?: JSONObject.NULL); put("channelConfig", e.channelConfig ?: JSONObject.NULL)
                    put("description", e.description ?: JSONObject.NULL)
                    put("rawControlBitsByChannel", JSONArray(e.rawControlBitsByChannel))
                    put("controls", JSONArray().apply { e.controls.forEach { c ->
                        put(JSONObject().apply {
                            put("channel", c.channel); put("bit", c.bit); put("name", c.name); put("advertised", c.advertised)
                        })
                    } })
                })
            } })
            put("warnings", JSONArray(topology.warnings))
        })
        put("parsedDescriptors", JSONArray().apply { descriptors.forEach { d ->
            put(JSONObject().apply {
                put("offset", d.offset); put("length", d.length); put("type", d.type); put("name", d.name); put("hex", d.hex)
            })
        } })
        put("interfaces", JSONArray().apply { interfaces.forEach { i ->
            put(JSONObject().apply {
                put("id", i.id); put("alternateSetting", i.alternateSetting); put("class", i.interfaceClass)
                put("subclass", i.subclass); put("protocol", i.protocol)
                put("endpoints", JSONArray().apply { i.endpoints.forEach { e ->
                    put(JSONObject().apply {
                        put("address", e.address); put("direction", e.direction); put("transferType", e.transferType)
                        put("maxPacketSize", e.maxPacketSize); put("interval", e.interval)
                    })
                } })
            })
        } })
        put("warnings", JSONArray(warnings))
        put("safety", "Read-only standard USB descriptor inspection. No vendor commands or firmware writes.")
    }.toString(2)

    fun txt(): String = buildString {
        appendLine("DACscope USB Diagnostic Report"); appendLine("Version: $APP_VERSION")
        appendLine("Captured: ${Date()}"); appendLine()
        appendLine("DEVICE"); appendLine("Name: $deviceName")
        appendLine("VID:PID: %04X:%04X".format(vendorId, productId)); appendLine("Device ID: $deviceId")
        appendLine("Manufacturer: ${manufacturer ?: "Unavailable"}"); appendLine("Product: ${product ?: "Unavailable"}")
        appendLine("Device version: ${version ?: "Unavailable"}"); appendLine()
        appendLine("USB AUDIO CLASS"); appendLine("Detected version: ${uac.version ?: "Not detected"}")
        appendLine("bcdADC: ${uac.bcdAdc?.let { "0x%04X".format(it) } ?: "Unavailable"}")
        if (uac.audioFormats.isEmpty()) appendLine("No supported Type I PCM formats decoded.")
        uac.audioFormats.forEachIndexed { i, f ->
            appendLine("Audio format ${i + 1}: Interface ${f.interfaceNumber}, Alt ${f.alternateSetting}, ${f.direction}")
            appendLine("  ${f.channels} channel · ${f.bitResolution}-bit · subframe ${f.subframeSizeBytes} byte")
            appendLine(if (f.hasContinuousSampleRateRange) "  Rate: ${f.sampleRateMinHz}–${f.sampleRateMaxHz} Hz continuous"
                else "  Rates: ${f.sampleRatesHz.joinToString()} Hz")
        }
        appendLine(); appendLine("AUDIOCONTROL TOPOLOGY")
        appendLine("UAC 1.0 supported: ${topology.isSupported}")
        appendLine("AudioControl interface count: ${topology.audioControlInterfaces.size}")
        appendLine("AudioControl interface IDs: ${topology.audioControlInterfaces.joinToString().ifBlank { "None" }}")
        topology.entities.forEach { e ->
            appendLine("Entity ${e.id}: ${e.typeName}")
            if (e.sourceIds.isNotEmpty()) appendLine("  Sources: ${e.sourceIds.joinToString()}")
            if (e.channels != null) appendLine("  Channels: ${e.channels}; config 0x%04X".format(e.channelConfig ?: 0))
            e.description?.let { appendLine("  $it") }
            e.rawControlBitsByChannel.forEachIndexed { ch, bits ->
                appendLine("  ${channelLabel(ch)} control bitmap: 0x%X".format(bits))
            }
            e.controls.filter { it.advertised }.forEach {
                appendLine("  Advertised: ${it.name} (${channelLabel(it.channel)}, bit ${it.bit})")
            }
        }
        topology.warnings.forEach { appendLine("Topology warning: $it") }
        appendLine(); appendLine("DEVICE DESCRIPTOR"); appendLine(deviceDescriptorHex ?: "Unavailable")
        appendLine(); appendLine("CONFIGURATION DESCRIPTOR"); appendLine(configurationDescriptorHex ?: "Unavailable")
        appendLine(); appendLine("PARSED DESCRIPTORS")
        descriptors.forEach { appendLine("Offset ${it.offset} | Length ${it.length} | ${it.name}\n${it.hex}") }
        appendLine(); appendLine("ANDROID INTERFACE METADATA")
        interfaces.forEach { i ->
            appendLine("Interface ${i.id}, Alt ${i.alternateSetting}, Class ${i.interfaceClass}, Subclass ${i.subclass}")
            i.endpoints.forEach { appendLine("  EP 0x%02X %s %s Packet=%d".format(it.address, it.direction, it.transferType, it.maxPacketSize)) }
        }
        appendLine(); appendLine("UAC WARNINGS"); uac.warnings.forEach { appendLine("- $it") }
        appendLine(); appendLine("GENERAL WARNINGS"); warnings.forEach { appendLine("- $it") }
        appendLine(); appendLine("Safety: read-only. No vendor-specific writes were performed.")
    }
}

private fun channelLabel(channel: Int) = if (channel == 0) "Master" else "Channel $channel"

class MainActivity : ComponentActivity() {
    private var report by mutableStateOf<DeviceReport?>(null)
    private var status by mutableStateOf("Sambungkan DAC melalui OTG, kemudian mulai pemindaian.")
    private var error by mutableStateOf<String?>(null)
    private var scanning by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val jsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
                    uri -> if (uri != null) report?.let { writeFile(uri, it.json()) }
                }
                val txtLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
                    uri -> if (uri != null) report?.let { writeFile(uri, it.txt()) }
                }
                Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column {
                            Text("DACscope", style = MaterialTheme.typography.headlineLarge)
                            Text("Advanced DAC Intelligence · $APP_VERSION", style = MaterialTheme.typography.bodySmall)
                        }
                        Icon(Icons.Default.GraphicEq, contentDescription = null)
                    }
                    Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("USB DEVICE SCANNER"); Text(status)
                        Button(onClick = { scanUsb() }, enabled = !scanning, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Usb, contentDescription = null); Spacer(Modifier.width(8.dp))
                            Text(if (scanning) "Scanning..." else "Scan USB")
                        }
                    } }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    report?.let { r ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { jsonLauncher.launch("dacscope-report.json") }, modifier = Modifier.weight(1f)) { Text("Export JSON") }
                            OutlinedButton(onClick = { txtLauncher.launch("dacscope-report.txt") }, modifier = Modifier.weight(1f)) { Text("Export TXT") }
                        }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            item { Card { Column(Modifier.padding(12.dp)) {
                                Text(r.product ?: r.deviceName, style = MaterialTheme.typography.titleLarge)
                                Text("VID:PID %04X:%04X".format(r.vendorId, r.productId))
                                Text("Manufacturer: ${r.manufacturer ?: "Unavailable"}")
                            } } }
                            item { SectionTitle("USB AUDIO CLASS ANALYSIS") }
                            item { Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text("UAC version: ${r.uac.version ?: "Not detected"}")
                                Text("bcdADC: ${r.uac.bcdAdc?.let { "0x%04X".format(it) } ?: "Unavailable"}")
                                if (r.uac.audioFormats.isEmpty()) Text("Belum ada format Type I PCM yang berhasil didekode.")
                                r.uac.audioFormats.forEachIndexed { i, f ->
                                    HorizontalDivider(); Text("PCM format ${i + 1}")
                                    Text("Interface ${f.interfaceNumber} · Alt ${f.alternateSetting} · ${f.direction}")
                                    Text("${f.channels} channel · ${f.bitResolution}-bit · subframe ${f.subframeSizeBytes} byte")
                                    Text(if (f.hasContinuousSampleRateRange) "${f.sampleRateMinHz}–${f.sampleRateMaxHz} Hz continuous"
                                        else "${f.sampleRatesHz.joinToString()} Hz")
                                }
                                r.uac.warnings.forEach { Text("⚠ $it", color = MaterialTheme.colorScheme.tertiary) }
                            } } }
                            item { SectionTitle("FEATURE UNIT & CONTROL CAPABILITIES") }
                            item { TopologyCard(r.topology) }
                            item { SectionTitle("ENTITY GRAPH / AUDIO ROUTING") }
                            items(r.topology.entities) { EntityCard(it, r.topology.entities) }
                            item { SectionTitle("TOPOLOGY DIAGNOSTICS") }
                            item { Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(if (r.topology.isSupported) "UAC 1.0 topology parser aktif" else "Topology belum dapat dianalisis")
                                Text("AudioControl interfaces: ${r.topology.audioControlInterfaces.size}")
                                Text("Interface IDs: ${r.topology.audioControlInterfaces.joinToString().ifBlank { "Tidak ditemukan" }}")
                                if (r.topology.warnings.isEmpty()) Text("Tidak ada warning topology.")
                                r.topology.warnings.forEach { Text("⚠ $it", color = MaterialTheme.colorScheme.tertiary) }
                            } } }
                            item { SectionTitle("RAW DEVICE DESCRIPTOR") }; item { RawCard(r.deviceDescriptorHex ?: "Unavailable") }
                            item { SectionTitle("RAW CONFIGURATION DESCRIPTOR") }; item { RawCard(r.configurationDescriptorHex ?: "Unavailable") }
                            item { SectionTitle("PARSED DESCRIPTORS") }
                            items(r.descriptors) { d -> Card { Column(Modifier.padding(10.dp)) {
                                Text(d.name); Text("Offset ${d.offset} · Length ${d.length} · Type 0x%02X".format(d.type))
                                Text(d.hex, style = MaterialTheme.typography.bodySmall)
                            } } }
                            item { SectionTitle("ANDROID INTERFACE METADATA") }
                            items(r.interfaces) { i -> Card { Column(Modifier.padding(10.dp)) {
                                Text("Interface ${i.id} · Alt ${i.alternateSetting}")
                                Text("Class ${i.interfaceClass} · Subclass ${i.subclass} · Protocol ${i.protocol}")
                                i.endpoints.forEach { Text("EP 0x%02X · %s · %s · Packet %d".format(it.address, it.direction, it.transferType, it.maxPacketSize)) }
                            } } }
                            item { SectionTitle("WARNINGS & LIMITATIONS") }
                            items(r.warnings) { Text("• $it") }
                        }
                    }
                    Text("READ-ONLY MODE · No vendor writes · No firmware changes", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }

    private fun scanUsb() {
        error = null; report = null; scanning = true
        val manager = getSystemService(Context.USB_SERVICE) as UsbManager
        val devices = manager.deviceList.values.toList()
        if (devices.isEmpty()) { scanning = false; status = "Tidak ada perangkat USB. Periksa OTG, kabel, dan daya DAC."; return }
        val device = devices.firstOrNull { d ->
            d.deviceClass == UsbConstants.USB_CLASS_AUDIO ||
                (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_AUDIO }
        } ?: devices.first()
        if (!manager.hasPermission(device)) {
            status = "Menunggu izin USB untuk ${device.deviceName}."
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val permissionIntent = PendingIntent.getBroadcast(this, 0,
                Intent(USB_PERMISSION_ACTION).setPackage(packageName), flags)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    try { unregisterReceiver(this) } catch (_: Exception) {}
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) inspectDevice(device)
                    else { scanning = false; status = "Izin USB ditolak." }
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
        scanning = true; error = null; status = "Membaca descriptor USB..."
        Thread {
            try {
                val manager = getSystemService(Context.USB_SERVICE) as UsbManager
                val connection = manager.openDevice(device)
                if (connection == null) {
                    runOnUiThread { scanning = false; error = "Tidak dapat membuka koneksi USB." }
                    return@Thread
                }
                var deviceBytes: ByteArray? = null
                var configBytes: ByteArray? = null
                try {
                    deviceBytes = readDescriptor(connection, 1, 0, 18)
                    val header = readDescriptor(connection, 2, 0, 9)
                    val total = if (header != null && header.size >= 4)
                        (header[2].toInt() and 255) or ((header[3].toInt() and 255) shl 8) else 0
                    configBytes = if (total in 9..4096) readDescriptor(connection, 2, 0, total) else null
                } finally {
                    connection.close()
                }
                val intfs = mutableListOf<InterfaceInfo>()
                for (i in 0 until device.interfaceCount) {
                    val intf = device.getInterface(i)
                    val eps = (0 until intf.endpointCount).map { j ->
                        val ep = intf.getEndpoint(j)
                        val dir = if (ep.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT"
                        val transfer = when (ep.type) {
                            UsbConstants.USB_ENDPOINT_XFER_CONTROL -> "Control"
                            UsbConstants.USB_ENDPOINT_XFER_ISOC -> "Isochronous"
                            UsbConstants.USB_ENDPOINT_XFER_BULK -> "Bulk"
                            UsbConstants.USB_ENDPOINT_XFER_INT -> "Interrupt"
                            else -> "Unknown"
                        }
                        EndpointInfo(ep.address, dir, transfer, ep.maxPacketSize, ep.interval)
                    }
                    intfs += InterfaceInfo(intf.id, intf.alternateSetting, intf.interfaceClass, intf.interfaceSubclass, intf.interfaceProtocol, eps)
                }
                val parsed = parseDescriptors(configBytes)
                val warnings = mutableListOf<String>()
                if (deviceBytes == null) warnings += "Device descriptor tidak berhasil dibaca."
                if (configBytes == null) warnings += "Configuration descriptor tidak berhasil dibaca."
                if (deviceBytes != null || configBytes != null) warnings += "Pembacaan menggunakan standard USB GET_DESCRIPTOR."
                val result = DeviceReport(
                    device.deviceName, device.vendorId, device.productId, device.deviceId,
                    runCatching { device.manufacturerName }.getOrNull(),
                    runCatching { device.productName }.getOrNull(),
                    runCatching { device.version }.getOrNull(),
                    intfs, deviceBytes?.toHex(), configBytes?.toHex(), parsed, warnings,
                    UacDecoder.decode(configBytes), UacTopologyAnalyzer.analyze(configBytes)
                )
                runOnUiThread { report = result; scanning = false; status = "Pemindaian selesai." }
            } catch (e: Exception) {
                runOnUiThread { scanning = false; error = e.message ?: "Terjadi kesalahan saat membaca USB."; status = "Pemindaian gagal." }
            }
        }.start()
    }

    private fun readDescriptor(c: UsbDeviceConnection, type: Int, index: Int, length: Int): ByteArray? {
        val buffer = ByteArray(length)
        val got = c.controlTransfer(0x80, 0x06, (type shl 8) or index, 0, buffer, length, USB_TIMEOUT_MS)
        return if (got > 0) buffer.copyOf(got) else null
    }

    private fun parseDescriptors(data: ByteArray?): List<DescriptorEntry> {
        if (data == null) return emptyList()
        val out = mutableListOf<DescriptorEntry>()
        var p = 0
        while (p + 2 <= data.size) {
            val len = data[p].toInt() and 255
            val type = data[p + 1].toInt() and 255
            if (len < 2 || p + len > data.size) break
            val name = when (type) {
                0x02 -> "Configuration Descriptor"; 0x04 -> "Interface Descriptor"
                0x05 -> "Endpoint Descriptor"; 0x21 -> "HID Descriptor"
                0x24 -> "Class-specific Interface Descriptor"; 0x25 -> "Class-specific Endpoint Descriptor"
                else -> "Unknown Descriptor"
            }
            out += DescriptorEntry(p, len, type, name, data.copyOfRange(p, p + len).toHex())
            p += len
        }
        return out
    }

    private fun ByteArray.toHex() = joinToString(" ") { "%02X".format(it.toInt() and 255) }
    private fun writeFile(uri: Uri, content: String) {
        try { contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) } }
        catch (e: Exception) { error = "Gagal menyimpan file: ${e.message}" }
    }
}

@Composable private fun SectionTitle(value: String) {
    Text(value, style = MaterialTheme.typography.labelLarge)
}
@Composable private fun RawCard(value: String) {
    Card(Modifier.fillMaxWidth()) { Text(value, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall) }
}
@Composable private fun TopologyCard(t: UacTopologyResult) {
    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(if (t.isSupported) "UAC 1.0 topology analysis" else "Topology not decoded", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Entities: ${t.entities.size}"); Text("Feature Units: ${t.featureUnits.size}")
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Input Terminals: ${t.inputTerminals.size}"); Text("Output Terminals: ${t.outputTerminals.size}")
        }
        Text("AudioControl interfaces: ${t.audioControlInterfaces.size}")
        Text("Interface IDs: ${t.audioControlInterfaces.joinToString().ifBlank { "None" }}")
        if (t.featureUnits.isEmpty()) Text("Tidak ada Feature Unit yang terdeteksi.")
        t.featureUnits.forEach { unit ->
            Text("Feature Unit ID ${unit.id} · source ${unit.sourceIds.firstOrNull() ?: "?"}")
            val advertised = unit.controls.filter { it.advertised }
            if (advertised.isEmpty()) Text("  Tidak ada kontrol yang diiklankan.")
            else advertised.groupBy { it.channel }.forEach { (channel, controls) ->
                Text("  ${channelLabel(channel)}: ${controls.joinToString { it.name }}", style = MaterialTheme.typography.bodySmall)
            }
        }
    } }
}
@Composable private fun EntityCard(entity: UacEntity, all: List<UacEntity>) {
    val incoming = all.filter { entity.id in it.sourceIds }
    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${entity.typeName} · Entity ID ${entity.id}", style = MaterialTheme.typography.titleMedium)
        entity.terminalType?.let { Text("Terminal type: 0x%04X".format(it)) }
        entity.channels?.let { Text("Channels: $it · Channel config: 0x%04X".format(entity.channelConfig ?: 0)) }
        if (entity.sourceIds.isNotEmpty()) Text("Receives from: ${entity.sourceIds.joinToString()}")
        if (incoming.isNotEmpty()) Text("Feeds entity: ${incoming.joinToString { "${it.id} (${it.typeName})" }}")
        entity.description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        entity.rawControlBitsByChannel.forEachIndexed { ch, bits ->
            Text("${channelLabel(ch)} bitmap: 0x%X".format(bits), style = MaterialTheme.typography.bodySmall)
        }
        entity.controls.filter { it.advertised }.forEach {
            Text("• ${it.name} advertised on ${channelLabel(it.channel)}", style = MaterialTheme.typography.bodySmall)
        }
    } }
}
