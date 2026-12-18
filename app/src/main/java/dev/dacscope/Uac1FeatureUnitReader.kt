
package dev.dacscope

import android.hardware.usb.UsbDeviceConnection
import java.util.Locale

data class UsbControlRead(
    val entityId: Int,
    val controlName: String,
    val channel: Int,
    val requestName: String,
    val requestCode: Int,
    val successful: Boolean,
    val rawHex: String?,
    val decodedValue: String?,
    val detail: String?
)

data class UsbControlScanResult(
    val reads: List<UsbControlRead>,
    val warnings: List<String>
) {
    val successfulReads: List<UsbControlRead>
        get() = reads.filter { it.successful }

    val failedReads: List<UsbControlRead>
        get() = reads.filterNot { it.successful }
}

/**
 * Read-only USB Audio Class 1.0 Feature Unit reader.
 *
 * Only standard GET requests are issued:
 * GET_CUR, GET_MIN, GET_MAX and GET_RES.
 *
 * No SET request is implemented in this class.
 */
object Uac1FeatureUnitReader {

    private const val REQUEST_TYPE_IN_CLASS_INTERFACE = 0xA1

    private const val GET_CUR = 0x81
    private const val GET_MIN = 0x82
    private const val GET_MAX = 0x83
    private const val GET_RES = 0x84

    private const val MUTE_CONTROL_SELECTOR = 0x01
    private const val VOLUME_CONTROL_SELECTOR = 0x02

    private const val MUTE_CONTROL_BIT = 0
    private const val VOLUME_CONTROL_BIT = 1

    private const val DEFAULT_TIMEOUT_MS = 1500

    private data class RequestSpec(
        val name: String,
        val code: Int,
        val length: Int
    )

    private val muteRequests = listOf(
        RequestSpec("GET_CUR", GET_CUR, 1)
    )

    private val volumeRequests = listOf(
        RequestSpec("GET_CUR", GET_CUR, 2),
        RequestSpec("GET_MIN", GET_MIN, 2),
        RequestSpec("GET_MAX", GET_MAX, 2),
        RequestSpec("GET_RES", GET_RES, 2)
    )

    fun read(
        connection: UsbDeviceConnection,
        topology: UacTopologyResult,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS
    ): UsbControlScanResult {

        val reads = mutableListOf<UsbControlRead>()
        val warnings = mutableListOf<String>()

        if (!topology.isSupported) {
            return UsbControlScanResult(
                emptyList(),
                listOf("Pembacaan kontrol dihentikan: topology UAC 1.0 tidak tersedia.")
            )
        }

        /*
         * Current topology model stores AC interface IDs globally,
         * not per entity. Until that mapping is implemented, only
         * scan when exactly one AudioControl interface exists.
         */
        if (topology.audioControlInterfaces.size != 1) {
            return UsbControlScanResult(
                emptyList(),
                listOf(
                    "Pembacaan kontrol dilewati: dibutuhkan tepat satu " +
                    "AudioControl interface, ditemukan " +
                    "${topology.audioControlInterfaces.size}."
                )
            )
        }

        val acInterfaceId = topology.audioControlInterfaces.single()

        val featureUnits = topology.featureUnits

        if (featureUnits.isEmpty()) {
            return UsbControlScanResult(
                emptyList(),
                listOf("Tidak ada Feature Unit untuk diperiksa.")
            )
        }

        for (unit in featureUnits) {

            val advertisedControls = unit.controls
                .filter { it.advertised }
                .distinctBy { it.channel to it.bit }

            for (control in advertisedControls) {

                val selector: Int
                val requests: List<RequestSpec>

                when (control.bit) {

                    MUTE_CONTROL_BIT -> {
                        selector = MUTE_CONTROL_SELECTOR
                        requests = muteRequests
                    }

                    VOLUME_CONTROL_BIT -> {
                        selector = VOLUME_CONTROL_SELECTOR
                        requests = volumeRequests
                    }

                    else -> {
                        warnings +=
                            "Feature Unit ${unit.id}: kontrol ${control.name} " +
                            "belum termasuk tahap pembacaan."
                        continue
                    }
                }

                for (request in requests) {
                    reads += executeRead(
                        connection = connection,
                        interfaceId = acInterfaceId,
                        entityId = unit.id,
                        channel = control.channel,
                        selector = selector,
                        controlName = control.name,
                        request = request,
                        timeoutMs = timeoutMs
                    )
                }
            }
        }

        if (reads.isEmpty() && warnings.isEmpty()) {
            warnings += "Tidak ada kontrol Mute atau Volume yang diiklankan."
        }

        return UsbControlScanResult(
            reads = reads,
            warnings = warnings.distinct()
        )
    }

    private fun executeRead(
        connection: UsbDeviceConnection,
        interfaceId: Int,
        entityId: Int,
        channel: Int,
        selector: Int,
        controlName: String,
        request: RequestSpec,
        timeoutMs: Int
    ): UsbControlRead {

        /*
         * UAC 1.0 Feature Unit request layout:
         *
         * bmRequestType = 0xA1
         * bRequest      = GET request code
         * wValue        = Control Selector | Channel Number
         * wIndex        = Feature Unit ID | AC Interface Number
         * wLength       = parameter block size
         */

        val wValue =
            ((selector and 0xFF) shl 8) or (channel and 0xFF)

        val wIndex =
            ((entityId and 0xFF) shl 8) or (interfaceId and 0xFF)

        val buffer = ByteArray(request.length)

        return try {
            val transferred = connection.controlTransfer(
                REQUEST_TYPE_IN_CLASS_INTERFACE,
                request.code,
                wValue,
                wIndex,
                buffer,
                request.length,
                timeoutMs
            )

            if (transferred != request.length) {
                val detail = when {
                    transferred < 0 ->
                        "Request gagal atau ditolak perangkat (controlTransfer=$transferred)."

                    transferred == 0 ->
                        "Perangkat tidak mengembalikan data."

                    else ->
                        "Data tidak lengkap: $transferred dari ${request.length} byte."
                }

                UsbControlRead(
                    entityId = entityId,
                    controlName = controlName,
                    channel = channel,
                    requestName = request.name,
                    requestCode = request.code,
                    successful = false,
                    rawHex = if (transferred > 0) {
                        buffer.copyOf(transferred.coerceAtMost(buffer.size)).toHex()
                    } else {
                        null
                    },
                    decodedValue = null,
                    detail = detail
                )
            } else {
                UsbControlRead(
                    entityId = entityId,
                    controlName = controlName,
                    channel = channel,
                    requestName = request.name,
                    requestCode = request.code,
                    successful = true,
                    rawHex = buffer.toHex(),
                    decodedValue = decodeValue(
                        controlName = controlName,
                        requestCode = request.code,
                        data = buffer
                    ),
                    detail = null
                )
            }
        } catch (e: Exception) {
            UsbControlRead(
                entityId = entityId,
                controlName = controlName,
                channel = channel,
                requestName = request.name,
                requestCode = request.code,
                successful = false,
                rawHex = null,
                decodedValue = null,
                detail = e.message ?: e.javaClass.simpleName
            )
        }
    }

    private fun decodeValue(
        controlName: String,
        requestCode: Int,
        data: ByteArray
    ): String {

        return when (controlName) {

            "Mute" -> {
                when (data[0].toInt() and 0xFF) {
                    0 -> "Unmuted"
                    1 -> "Muted"
                    else -> "Unknown mute value"
                }
            }

            "Volume" -> {
                val unsigned =
                    (data[0].toInt() and 0xFF) or
                    ((data[1].toInt() and 0xFF) shl 8)

                val signed = unsigned.toShort().toInt()

                if (requestCode == GET_CUR && unsigned == 0x8000) {
                    "-∞ dB (silence)"
                } else {
                    val db = signed / 256.0
                    String.format(Locale.US, "%.4f dB", db)
                }
            }

            else -> "Raw value"
        }
    }

    private fun ByteArray.toHex(): String =
        joinToString(" ") {
            "%02X".format(it.toInt() and 0xFF)
        }
}
