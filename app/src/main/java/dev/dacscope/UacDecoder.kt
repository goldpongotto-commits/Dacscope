package dev.dacscope

/**
 * Read-only USB Audio Class descriptor decoder.
 *
 * Currently decodes UAC 1.0 Type I PCM AudioStreaming format descriptors.
 * UAC 2.0/3.0 versions may be identified from bcdADC, but their format
 * descriptors are deliberately not interpreted using UAC 1.0 layouts.
 * This class never sends USB requests.
 */
data class UacAudioFormat(
    val interfaceNumber: Int,
    val alternateSetting: Int,
    val direction: String,
    val formatType: Int,
    val channels: Int,
    val subframeSizeBytes: Int,
    val bitResolution: Int,
    /** Discrete sample rates. Empty when the descriptor declares a continuous range. */
    val sampleRatesHz: List<Int>,
    /** Minimum rate for a continuous range; null for a discrete rate list. */
    val sampleRateMinHz: Int? = null,
    /** Maximum rate for a continuous range; null for a discrete rate list. */
    val sampleRateMaxHz: Int? = null
) {
    val hasContinuousSampleRateRange: Boolean
        get() = sampleRateMinHz != null && sampleRateMaxHz != null
}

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

        val warnings = mutableListOf<String>()
        val bcdAdc = findBcdAdc(configuration, warnings)
        val version = describeVersion(bcdAdc)

        // Do not interpret UAC 2.0/3.0 descriptors with UAC 1.0 field offsets.
        if (bcdAdc != 0x0100) {
            warnings.add(
                if (bcdAdc == null) {
                    "AudioControl Header tidak ditemukan; decoding format dihentikan " +
                        "karena versi UAC belum dapat dipastikan."
                } else {
                    "Versi $version terdeteksi. Decoder Type I PCM saat ini hanya " +
                        "mendukung struktur UAC 1.0; format audio tidak diurai."
                }
            )
            return UacDecodeResult(
                version = version,
                bcdAdc = bcdAdc,
                audioFormats = emptyList(),
                warnings = warnings.distinct()
            )
        }

        val formats = mutableListOf<UacAudioFormat>()
        var offset = 0
        var currentInterface = -1
        var currentAlternate = 0
        var currentInterfaceClass = -1
        var currentSubclass = -1

        while (offset < configuration.size) {
            if (offset + 2 > configuration.size) {
                warnings.add("Sisa data descriptor terlalu pendek pada offset $offset.")
                break
            }

            val length = u8(configuration, offset)
            val type = u8(configuration, offset + 1)

            if (length < 2 || offset + length > configuration.size) {
                warnings.add("Descriptor tidak valid atau terpotong pada offset $offset.")
                break
            }

            if (type == DESCRIPTOR_INTERFACE) {
                if (length < 9) {
                    warnings.add("Interface Descriptor terlalu pendek pada offset $offset.")
                } else {
                    currentInterface = u8(configuration, offset + 2)
                    currentAlternate = u8(configuration, offset + 3)
                    currentInterfaceClass = u8(configuration, offset + 5)
                    currentSubclass = u8(configuration, offset + 6)
                }
            } else if (
                type == DESCRIPTOR_CS_INTERFACE &&
                length >= 3 &&
                currentInterfaceClass == USB_CLASS_AUDIO &&
                currentSubclass == AUDIO_SUBCLASS_STREAMING
            ) {
                val subtype = u8(configuration, offset + 2)
                if (subtype == AS_FORMAT_TYPE) {
                    val decoded = decodeTypeIFormat(
                        data = configuration,
                        offset = offset,
                        length = length,
                        interfaceNumber = currentInterface,
                        alternateSetting = currentAlternate,
                        warnings = warnings
                    )
                    if (decoded != null) formats.add(decoded)
                }
            }

            offset += length
        }

        if (formats.isEmpty()) {
            warnings.add("Format Type I PCM tidak ditemukan pada interface AudioStreaming.")
        }

        return UacDecodeResult(
            version = version,
            bcdAdc = bcdAdc,
            audioFormats = formats,
            warnings = warnings.distinct()
        )
    }

    private fun findBcdAdc(data: ByteArray, warnings: MutableList<String>): Int? {
        var offset = 0
        var found: Int? = null

        while (offset + 2 <= data.size) {
            val length = u8(data, offset)
            val type = u8(data, offset + 1)

            if (length < 2 || offset + length > data.size) {
                warnings.add("Descriptor tidak valid atau terpotong pada offset $offset.")
                break
            }

            if (type == DESCRIPTOR_INTERFACE && length >= 9) {
                val interfaceClass = u8(data, offset + 5)
                val subclass = u8(data, offset + 6)
                if (interfaceClass == USB_CLASS_AUDIO &&
                    subclass == AUDIO_SUBCLASS_CONTROL
                ) {
                    var childOffset = offset + length
                    while (childOffset + 2 <= data.size) {
                        val childLength = u8(data, childOffset)
                        val childType = u8(data, childOffset + 1)
                        if (childLength < 2 || childOffset + childLength > data.size) break
                        if (childType == DESCRIPTOR_INTERFACE) break

                        if (childType == DESCRIPTOR_CS_INTERFACE &&
                            childLength >= 3 &&
                            u8(data, childOffset + 2) == AC_HEADER
                        ) {
                            if (childLength < 8) {
                                warnings.add("AudioControl Header terlalu pendek.")
                            } else {
                                val candidate = u16(data, childOffset + 3)
                                if (found == null) {
                                    found = candidate
                                } else if (found != candidate) {
                                    warnings.add(
                                        "Ditemukan lebih dari satu versi UAC; " +
                                            "header pertama digunakan untuk identifikasi."
                                    )
                                }
                            }
                            break
                        }
                        childOffset += childLength
                    }
                }
            }
            offset += length
        }
        return found
    }

    private fun decodeTypeIFormat(
        data: ByteArray,
        offset: Int,
        length: Int,
        interfaceNumber: Int,
        alternateSetting: Int,
        warnings: MutableList<String>
    ): UacAudioFormat? {
        if (length < 8) {
            warnings.add("Format Type descriptor terlalu pendek pada interface $interfaceNumber.")
            return null
        }

        val formatType = u8(data, offset + 3)
        if (formatType != FORMAT_TYPE_I) return null

        val channels = u8(data, offset + 4)
        val subframeSize = u8(data, offset + 5)
        val bitResolution = u8(data, offset + 6)
        val frequencyType = u8(data, offset + 7)

        if (channels == 0) {
            warnings.add("Format Type I interface $interfaceNumber memiliki channel count 0.")
            return null
        }
        if (subframeSize == 0 || bitResolution == 0 ||
            bitResolution > subframeSize * 8
        ) {
            warnings.add(
                "Ukuran subframe atau bit resolution tidak konsisten pada " +
                    "interface $interfaceNumber alt $alternateSetting."
            )
            return null
        }

        val discreteRates = mutableListOf<Int>()
        var minRate: Int? = null
        var maxRate: Int? = null

        if (frequencyType == 0) {
            if (length < 14) {
                warnings.add("Rentang sample rate terpotong pada interface $interfaceNumber.")
                return null
            }
            val min = u24(data, offset + 8)
            val max = u24(data, offset + 11)
            if (min <= 0 || max < min) {
                warnings.add("Rentang sample rate tidak valid pada interface $interfaceNumber.")
                return null
            }
            minRate = min
            maxRate = max
        } else {
            val requiredLength = 8 + frequencyType * 3
            if (length < requiredLength) {
                warnings.add("Daftar sample rate tidak lengkap pada interface $interfaceNumber.")
                return null
            }
            for (index in 0 until frequencyType) {
                val rate = u24(data, offset + 8 + index * 3)
                if (rate <= 0) {
                    warnings.add("Sample rate 0 diabaikan pada interface $interfaceNumber.")
                } else {
                    discreteRates.add(rate)
                }
            }
            if (discreteRates.isEmpty()) {
                warnings.add("Tidak ada sample rate valid pada interface $interfaceNumber.")
                return null
            }
        }

        val direction = findStreamingDirection(
            data = data,
            startOffset = offset + length,
            interfaceNumber = interfaceNumber,
            alternateSetting = alternateSetting
        )
        if (direction == "Unknown") {
            warnings.add(
                "Endpoint data tidak ditemukan untuk interface $interfaceNumber " +
                    "alt $alternateSetting."
            )
        }

        return UacAudioFormat(
            interfaceNumber = interfaceNumber,
            alternateSetting = alternateSetting,
            direction = direction,
            formatType = formatType,
            channels = channels,
            subframeSizeBytes = subframeSize,
            bitResolution = bitResolution,
            sampleRatesHz = discreteRates.distinct().sorted(),
            sampleRateMinHz = minRate,
            sampleRateMaxHz = maxRate
        )
    }

    /**
     * Searches only the remainder of this alternate setting. Stops at the next
     * interface descriptor, preventing an endpoint from another interface
     * or alternate setting from being attached to this format.
     */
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
            if (length < 2 || offset + length > data.size) return "Unknown"

            if (type == DESCRIPTOR_INTERFACE) {
                if (length < 9) return "Unknown"
                val nextInterface = u8(data, offset + 2)
                val nextAlternate = u8(data, offset + 3)
                if (nextInterface != interfaceNumber ||
                    nextAlternate != alternateSetting
                ) return "Unknown"
            }

            if (type == DESCRIPTOR_ENDPOINT && length >= 7) {
                val address = u8(data, offset + 2)
                if ((address and 0x0F) != 0) {
                    return if ((address and 0x80) != 0) "IN" else "OUT"
                }
            }

            offset += length
        }
        return "Unknown"
    }

    private fun describeVersion(bcdAdc: Int?): String? = when (bcdAdc) {
        0x0100 -> "USB Audio Class 1.0"
        0x0200 -> "USB Audio Class 2.0"
        0x0300 -> "USB Audio Class 3.0"
        null -> null
        else -> "Unknown UAC version (0x%04X)".format(bcdAdc)
    }

    private fun u8(data: ByteArray, index: Int): Int =
        data[index].toInt() and 0xFF

    private fun u16(data: ByteArray, index: Int): Int =
        u8(data, index) or (u8(data, index + 1) shl 8)

    private fun u24(data: ByteArray, index: Int): Int =
        u8(data, index) or
            (u8(data, index + 1) shl 8) or
            (u8(data, index + 2) shl 16)

    private const val DESCRIPTOR_INTERFACE = 0x04
    private const val DESCRIPTOR_ENDPOINT = 0x05
    private const val DESCRIPTOR_CS_INTERFACE = 0x24
    private const val USB_CLASS_AUDIO = 0x01
    private const val AUDIO_SUBCLASS_CONTROL = 0x01
    private const val AUDIO_SUBCLASS_STREAMING = 0x02
    private const val AC_HEADER = 0x01
    private const val AS_FORMAT_TYPE = 0x02
    private const val FORMAT_TYPE_I = 0x01
}
