package dev.dacscope

import android.app.Activity
import android.hardware.usb.*
import android.os.Bundle
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class EndpointInfo(val address: Int, val direction: String, val type: String, val maxPacket: Int, val interval: Int)
data class InterfaceInfo(val id: Int, val alt: Int, val cls: Int, val sub: Int, val protocol: Int, val endpoints: List<EndpointInfo>)
data class DeviceReport(
    val name: String, val vendorId: Int, val productId: Int, val deviceId: Int,
    val deviceName: String, val manufacturer: String?, val product: String?, val version: String?,
    val interfaces: List<InterfaceInfo>, val notes: List<String>
) {
    fun json(): String = JSONObject().apply {
        put("app", "DACscope"); put("appVersion", "0.1.0")
        put("capturedAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date()))
        put("device", JSONObject().apply {
            put("displayName", name); put("usbDeviceName", deviceName)
            put("vendorId", vendorId); put("productId", productId); put("deviceId", deviceId)
            put("manufacturer", manufacturer ?: JSONObject.NULL); put("product", product ?: JSONObject.NULL)
            put("deviceVersion", version ?: JSONObject.NULL)
        })
        put("interfaces", JSONArray().apply {
            interfaces.forEach { i -> put(JSONObject().apply {
                put("id", i.id); put("alternateSetting", i.alt); put("class", i.cls)
                put("subclass", i.sub); put("protocol", i.protocol)
                put("endpoints", JSONArray().apply { i.endpoints.forEach { e -> put(JSONObject().apply {
                    put("address", e.address); put("direction", e.direction); put("transferType", e.type)
                    put("maxPacketSize", e.maxPacket); put("interval", e.interval)
                }) } })
            }) }
        })
        put("analysisNotes", JSONArray(notes))
        put("safety", "Read-only inventory and standard descriptor requests only; no vendor commands or firmware writes.")
    }.toString(2)
    fun txt(): String = buildString {
        appendLine("DACscope report")
        appendLine("Captured: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date()))
        appendLine("Device: $name")
        appendLine("USB name: $deviceName")
        appendLine("VID:PID: %04X:%04X".format(vendorId, productId))
        appendLine("Device ID: $deviceId")
        appendLine("Manufacturer: ${manufacturer ?: "Unavailable"}")
        appendLine("Product: ${product ?: "Unavailable"}")
        appendLine("Version: ${version ?: "Unavailable"}")
        appendLine()
        interfaces.forEach { i ->
            appendLine("Interface ${i.id}, alt ${i.alt}, class ${i.cls}, subclass ${i.sub}, protocol ${i.protocol}")
            i.endpoints.forEach { e -> appendLine("  Endpoint 0x%02X %s %s maxPacket=%d interval=%d".format(e.address,e.direction,e.type,e.maxPacket,e.interval)) }
        }
        appendLine()
        notes.forEach { appendLine("- $it") }
        appendLine()
        appendLine("Safety: read-only inventory; no vendor commands, DSP writes, or firmware changes were performed.")
    }
}

class MainActivity : ComponentActivity() {
    private var report by mutableStateOf<DeviceReport?>(null)
    private var status by mutableStateOf("Sambungkan DAC melalui OTG, lalu pindai perangkat USB.")
    private var error by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
                    if (uri != null) writeReport(uri, report?.json().orEmpty())
                }
                val exportTxtLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
                    if (uri != null) writeReport(uri, report?.txt().orEmpty())
                }
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Column {
                                Text("DACscope", style = MaterialTheme.typography.headlineLarge)
                                Text("USB DAC Diagnostic Toolkit · 0.1.0", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(Icons.Default.GraphicEq, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                        Card {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("DEVICE SCANNER", style = MaterialTheme.typography.labelLarge)
                                Text(status)
                                Button(onClick = { scanUsb() }, modifier = Modifier.fillMaxWidth()) {
                                    Icon(Icons.Default.Usb, null); Spacer(Modifier.width(8.dp)); Text("Scan USB devices")
                                }
                            }
                        }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        report?.let { r ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(onClick = { exportLauncher.launch("dacscope-report.json") }, modifier = Modifier.weight(1f)) { Text("Export JSON") }
                                OutlinedButton(onClick = { exportTxtLauncher.launch("dacscope-report.txt") }, modifier = Modifier.weight(1f)) { Text("Export TXT") }
                            }
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                item {
                                    Card { Column(Modifier.padding(12.dp)) {
                                        Text(r.name, style = MaterialTheme.typography.titleLarge)
                                        Text("VID:PID  %04X:%04X".format(r.vendorId,r.productId))
                                        Text("Manufacturer: ${r.manufacturer ?: "Unavailable"}")
                                        Text("Product: ${r.product ?: "Unavailable"}")
                                        Text("USB node: ${r.deviceName}", style = MaterialTheme.typography.bodySmall)
                                    } }
                                }
                                item { Text("INTERFACES & ENDPOINTS", style = MaterialTheme.typography.labelLarge) }
                                items(r.interfaces) { i ->
                                    Card { Column(Modifier.padding(12.dp)) {
                                        Text("Interface ${i.id} · Alt ${i.alt}", style = MaterialTheme.typography.titleMedium)
                                        Text("Class ${i.cls} / Subclass ${i.sub} / Protocol ${i.protocol}")
                                        i.endpoints.forEach { e -> Text("EP 0x%02X · %s · %s · packet %d".format(e.address,e.direction,e.type,e.maxPacket)) }
                                    } }
                                }
                                item { Text("ANALYSIS NOTES", style = MaterialTheme.typography.labelLarge) }
                                items(r.notes) { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                        Text("Safety mode: read-only. No vendor-specific writes, DSP changes, or firmware flashing.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                }
            }
        }
    }

    private fun scanUsb() {
        error = null
        val manager = getSystemService(Context.USB_SERVICE) as UsbManager
        val devices = manager.deviceList.values.toList()
        if (devices.isEmpty()) { report = null; status = "Tidak ada perangkat USB yang terdeteksi. Periksa OTG, kabel, dan daya DAC."; return }
        val d = devices.firstOrNull { it.deviceClass == UsbConstants.USB_CLASS_AUDIO || (0 until it.interfaceCount).any { n -> it.getInterface(n).interfaceClass == UsbConstants.USB_CLASS_AUDIO } } ?: devices.first()
        if (!manager.hasPermission(d)) {
            status = "Meminta izin USB untuk ${d.deviceName}."
            val permissionIntent = android.app.PendingIntent.getBroadcast(this, 0, Intent("dev.dacscope.USB_PERMISSION").setPackage(packageName), android.app.PendingIntent.FLAG_MUTABLE)
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    unregisterReceiver(this)
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) scanUsb()
                    else { status = "Izin USB ditolak."; error = "Izinkan DACscope mengakses perangkat USB." }
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, android.content.IntentFilter("dev.dacscope.USB_PERMISSION"), Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("DEPRECATION") registerReceiver(receiver, android.content.IntentFilter("dev.dacscope.USB_PERMISSION"))
            manager.requestPermission(d, permissionIntent)
            return
        }
        val conn = manager.openDevice(d)
        if (conn == null) { error = "Gagal membuka perangkat USB."; return }
        try {
            val ifaces = mutableListOf<InterfaceInfo>()
            for (n in 0 until d.interfaceCount) {
                val intf = d.getInterface(n)
                val eps = (0 until intf.endpointCount).map { x ->
                    val ep = intf.getEndpoint(x)
                    EndpointInfo(ep.address, if (ep.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT",
                        when (ep.type) { UsbConstants.USB_ENDPOINT_XFER_CONTROL -> "CONTROL"; UsbConstants.USB_ENDPOINT_XFER_ISOC -> "ISOCHRONOUS"; UsbConstants.USB_ENDPOINT_XFER_BULK -> "BULK"; UsbConstants.USB_ENDPOINT_XFER_INT -> "INTERRUPT"; else -> "UNKNOWN" },
                        ep.maxPacketSize, ep.interval)
                }
                ifaces += InterfaceInfo(intf.id,intf.alternateSetting,intf.interfaceClass,intf.interfaceSubclass,intf.interfaceProtocol,eps)
            }
            val notes = listOf(
                "Android exposed ${d.interfaceCount} interface(s) and their endpoint metadata.",
                "Manufacturer/product strings may be unavailable if the device does not provide them.",
                "USB Audio class identification does not prove that a vendor DSP control protocol exists.",
                "Android public USB Host API does not expose every raw descriptor field directly.",
                "No vendor-specific control transfer, bulk write, firmware operation, or DSP modification was attempted."
            )
            report = DeviceReport(d.deviceName, d.vendorId, d.productId, d.deviceId, d.deviceName,
                runCatching { d.manufacturerName }.getOrNull(), runCatching { d.productName }.getOrNull(),
                runCatching { d.version }.getOrNull(), ifaces, notes)
            status = "Scan selesai. Ditemukan ${ifaces.size} interface pada ${d.deviceName}."
        } catch (t: Throwable) {
            error = "Scan gagal: ${t.javaClass.simpleName}: ${t.message}"
        } finally { conn.close() }
    }

    private fun writeReport(uri: Uri, content: String) {
        try { contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(content) }; status = "Laporan berhasil diekspor." }
        catch (t: Throwable) { error = "Ekspor gagal: ${t.message}" }
    }
}
