package dev.dacscope

/**
 * Read-only USB Audio Class descriptor decoder.
 *
 * Supports UAC 1.0 AudioControl version detection and Type I PCM
 * AudioStreaming format descriptors. It does not issue USB requests.
 */
data class UacAudioFormat(
    val interfaceNumber: Int,
    val alternateSetting: Int,
    val direction: String,
    val formatType: Int,
    val channels: Int,
    val subframeSizeBytes: Int,
    val bitResolution: Int,
    val sampleRatesHz: List<Int>
)

data class UacDecodeResult(
    val version: String?,
    val bcdAdc: Int?,
    val audioFormats: List<UacAudioFormat>,
    val warnings: List<String>
)

object UacDecoder {

    fun decode(configuration: ByteArray?): UacDecodeResult {
        if (configuration == null) {
            return UacDecodeResult(
                version = null,
                bcdAdc = null,
                audioFormats = emptyList(),
                warnings = listOf("Configuration descriptor tidak tersedia.")
            )
        }

        var offset = 0
        var currentInterface = -1
        var currentAlternate = 0
        var currentInterfaceClass = -1
        var currentSubclass = -1
        var bcdAdc: Int? = null
        val formats = mutableListOf<UacAudioFormat>()
        val warnings = mutableListOf<String>()

        while (offset + 2 <= configuration.size) {
            val length = u8(configuration, offset)
            val type = u8(configuration, offset + 1)

            if (length < 2 || offset + length > configuration.size) {
                warnings.add("Descriptor tidak valid atau terpotong pada offset $offset.")
                break
            }

            // Standard Interface Descriptor
            if (type == 0x04 && length >= 9) {
                currentInterface = u8(configuration, offset + 2)
                currentAlternate = u8(configuration, offset + 3)
                currentInterfaceClass = u8(configuration, offset + 5)
                currentSubclass = u8(configuration, offset + 6)
            }

            // Class-specific Audio Interface Descriptor
            if (type == 0x24 && length >= 3 &&
                currentInterfaceClass == 0x01
            ) {
                val subtype = u8(configuration, offset + 2)

                // UAC 1.0 AudioControl Header: bcdADC is at bytes 3..4.
                if (currentSubclass == 0x01 && subtype == 0x01 && length >= 8) {
                    val version = u16(configuration, offset + 3)
                    if (bcdAdc == null) bcdAdc = version
                }

                // UAC 1.0 AudioStreaming Format Type descriptor, Type I.
                if (currentSubclass == 0x02 && subtype == 0x02 && length >= 8) {
                    val formatType = u8(configuration, offset + 3)
                    if (formatType == 0x01) {
                        val channels = u8(configuration, offset + 4)
                        val subframeSize = u8(configuration, offset + 5)
                        val bitResolution = u8(configuration, offset + 6)
                        val frequencyType = u8(configuration, offset + 7)
                        val rates = mutableListOf<Int>()

                        if (frequencyType == 0) {
                            // UAC 1.0: continuous range descriptor.
                            if (length >= 14) {
                                val minRate = u24(configuration, offset + 8)
                                val maxRate = u24(configuration, offset + 11)
                                if (minRate > 0 && maxRate >= minRate) {
                                    rates.add(minRate)
                                    if (maxRate != minRate) rates.add(maxRate)
                                }
                            } else {
                                warnings.add(
                                    "Format Type pada interface $currentInterface " +
                                        "memiliki rentang sample rate yang terpotong."
                                )
                            }
                        } else {
                            val requiredLength = 8 + frequencyType * 3
                            if (length >= requiredLength) {
                                for (i in 0 until frequencyType) {
                                    rates.add(u24(configuration, offset + 8 + i * 3))
                                }
                            } else {
                                warnings.add(
                                    "Daftar sample rate pada interface $currentInterface " +
                                        "tidak lengkap."
                                )
                            }
                        }

                        // Direction is confirmed from the standard endpoint
                        // associated with the alternate setting, when available.
                        val direction = findStreamingDirection(
                            configuration,
                            offset + length,
                            currentInterface,
                            currentAlternate
                        )

                        formats.add(
                            UacAudioFormat(
                                interfaceNumber = currentInterface,
                                alternateSetting = currentAlternate,
                                direction = direction,
                                formatType = formatType,
                                channels = channels,
                                subframeSizeBytes = subframeSize,
                                bitResolution = bitResolution,
                                sampleRatesHz = rates.distinct()
                            )
                        )
                    }
                }
            }

            offset += length
        }

        val version = when (bcdAdc) {
            0x0100 -> "USB Audio Class 1.0"
            0x0200 -> "USB Audio Class 2.0"
            0x0300 -> "USB Audio Class 3.0"
            null -> null
            else -> "Unknown UAC version (0x%04X)".format(bcdAdc)
        }

        if (bcdAdc == null) {
            warnings.add("AudioControl Header tidak ditemukan; versi UAC belum dapat dipastikan.")
        }
        if (formats.isEmpty()) {
            warnings.add("Format Type I PCM tidak ditemukan atau belum didukung decoder ini.")
        }
        if (bcdAdc != null && bcdAdc != 0x0100) {
            warnings.add(
                "Decoder format saat ini hanya mengurai format Type I PCM UAC 1.0. " +
                    "Versi perangkat terdeteksi sebagai $version."
            )
        }

        return UacDecodeResult(
            version = version,
            bcdAdc = bcdAdc,
            audioFormats = formats,
            warnings = warnings
        )
    }

    private fun findStreamingDirection(
        data: ByteArray,
        startOffset: Int,
        interfaceNumber: Int,
        alternateSetting: Int
    ): String {
        var offset = startOffset
        while (offset + 2 <= data.size) {
            val length = u8(data, offset)
            val type = u8(data, offset + 1)
            if (length < 2 || offset + length > data.size) break

            if (type == 0x04 && length >= 9) {
                val nextInterface = u8(data, offset + 2)
                val nextAlternate = u8(data, offset + 3)
                if (nextInterface != interfaceNumber ||
                    nextAlternate != alternateSetting
                ) break
            }

            if (type == 0x05 && length >= 7) {
                val address = u8(data, offset + 2)
                return if ((address and 0x80) != 0) "IN" else "OUT"
            }

            offset += length
        }
        return "Unknown"
    }

    private fun u8(data: ByteArray, index: Int): Int =
        data[index].toInt() and 0xFF

    private fun u16(data: ByteArray, index: Int): Int =
        u8(data, index) or (u8(data, index + 1) shl 8)

    private fun u24(data: ByteArray, index: Int): Int =
        u8(data, index) or
            (u8(data, index + 1) shl 8) or
            (u8(data, index + 2) shl 16)
}
