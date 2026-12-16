package dev.dacscope

/**
 * Read-only USB Audio Class 1.0 AudioControl topology analyzer.
 *
 * Parses standard class-specific interface descriptors only. It does not
 * claim or access the USB interface and never sends USB control requests.
 */
data class UacEntity(
    val id: Int,
    val subtype: Int,
    val typeName: String,
    val terminalType: Int? = null,
    val sourceIds: List<Int> = emptyList(),
    val channels: Int? = null,
    val channelConfig: Int? = null,
    val controls: List<UacControlCapability> = emptyList(),
    val rawControlBitsByChannel: List<Long> = emptyList(),
    val description: String? = null
)

data class UacControlCapability(
    val channel: Int,
    val bit: Int,
    val name: String,
    val advertised: Boolean
)

data class UacTopologyResult(
    val entities: List<UacEntity>,
    val warnings: List<String>,
    val audioControlInterfaces: List<Int>,
    val isSupported: Boolean
) {
    val featureUnits: List<UacEntity> get() = entities.filter { it.subtype == 0x06 }
    val inputTerminals: List<UacEntity> get() = entities.filter { it.subtype == 0x02 }
    val outputTerminals: List<UacEntity> get() = entities.filter { it.subtype == 0x03 }
}

object UacTopologyAnalyzer {
    private const val CS_INTERFACE = 0x24
    private const val INTERFACE = 0x04
    private const val AUDIO_CLASS = 0x01
    private const val AUDIO_CONTROL = 0x01

    fun analyze(configuration: ByteArray?): UacTopologyResult {
        if (configuration == null) {
            return UacTopologyResult(emptyList(), listOf("Configuration descriptor tidak tersedia."),
                emptyList(), false)
        }

        val warnings = mutableListOf<String>()
        val entities = mutableListOf<UacEntity>()
        val acInterfaces = mutableSetOf<Int>()
        var currentInterface = -1
        var currentSubclass = -1
        var uacVersion: Int? = null
        var offset = 0

        while (offset < configuration.size) {
            if (offset + 2 > configuration.size) {
                warnings += "Sisa descriptor terlalu pendek pada offset $offset."
                break
            }
            val length = u8(configuration, offset)
            val type = u8(configuration, offset + 1)
            if (length < 2 || offset + length > configuration.size) {
                warnings += "Descriptor tidak valid/terpotong pada offset $offset."
                break
            }

            if (type == INTERFACE && length >= 9) {
                currentInterface = u8(configuration, offset + 2)
                val klass = u8(configuration, offset + 5)
                currentSubclass = u8(configuration, offset + 6)
                if (klass == AUDIO_CLASS && currentSubclass == AUDIO_CONTROL) {
                    acInterfaces += currentInterface
                }
            } else if (type == CS_INTERFACE && currentSubclass == AUDIO_CONTROL &&
                currentInterface in acInterfaces && length >= 3) {
                val subtype = u8(configuration, offset + 2)
                when (subtype) {
                    0x01 -> {
                        if (length >= 8) {
                            val version = u16(configuration, offset + 3)
                            if (uacVersion == null) uacVersion = version
                            else if (uacVersion != version) warnings +=
                                "AudioControl Header memiliki versi berbeda."
                        } else warnings += "AudioControl Header terlalu pendek pada offset $offset."
                    }
                    0x02 -> parseInputTerminal(configuration, offset, length, warnings)?.let(entities::add)
                    0x03 -> parseOutputTerminal(configuration, offset, length, warnings)?.let(entities::add)
                    0x04 -> parseUnit(configuration, offset, length, subtype, warnings)?.let(entities::add)
                    0x05 -> parseUnit(configuration, offset, length, subtype, warnings)?.let(entities::add)
                    0x06 -> parseFeatureUnit(configuration, offset, length, warnings)?.let(entities::add)
                    0x07, 0x08 -> parseUnit(configuration, offset, length, subtype, warnings)?.let(entities::add)
                }
            }
            offset += length
        }

        val supported = uacVersion == 0x0100
        if (uacVersion == null) warnings += "UAC AudioControl Header tidak ditemukan."
        else if (!supported) warnings +=
            "Topology parser saat ini hanya mendukung layout UAC 1.0; versi terdeteksi 0x%04X.".format(uacVersion)

        if (supported) {
            val ids = entities.map { it.id }
            val duplicates = ids.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
            duplicates.forEach { warnings += "Entity ID $it muncul lebih dari sekali." }
            val known = ids.toSet()
            entities.flatMap { it.sourceIds }.distinct().filter { it !in known }.forEach {
                warnings += "Entity merujuk source ID $it yang tidak ditemukan."
            }
            entities.filter { it.id == 0 }.forEach {
                warnings += "Entity menggunakan ID 0 yang dicadangkan."
            }
        }

        return UacTopologyResult(
            entities = if (supported) entities else emptyList(),
            warnings = warnings.distinct(),
            audioControlInterfaces = acInterfaces.sorted(),
            isSupported = supported
        )
    }

    private fun parseInputTerminal(
        d: ByteArray, o: Int, n: Int, warnings: MutableList<String>
    ): UacEntity? {
        if (n < 12) {
            warnings += "Input Terminal terlalu pendek pada offset $o."
            return null
        }
        return UacEntity(
            id = u8(d, o + 3), subtype = 0x02, typeName = "Input Terminal",
            terminalType = u16(d, o + 4), channels = u8(d, o + 7),
            channelConfig = u16(d, o + 8),
            description = "Terminal type 0x%04X".format(u16(d, o + 4))
        )
    }

    private fun parseOutputTerminal(
        d: ByteArray, o: Int, n: Int, warnings: MutableList<String>
    ): UacEntity? {
        if (n < 9) {
            warnings += "Output Terminal terlalu pendek pada offset $o."
            return null
        }
        return UacEntity(
            id = u8(d, o + 3), subtype = 0x03, typeName = "Output Terminal",
            terminalType = u16(d, o + 4), sourceIds = listOf(u8(d, o + 7)),
            description = "Terminal type 0x%04X".format(u16(d, o + 4))
        )
    }

    private fun parseUnit(
        d: ByteArray, o: Int, n: Int, subtype: Int, warnings: MutableList<String>
    ): UacEntity? {
        if (n < 5) {
            warnings += "Class-specific unit terlalu pendek pada offset $o."
            return null
        }
        val id = u8(d, o + 3)
        val sourceCount = when (subtype) {
            0x04, 0x05 -> u8(d, o + 4)
            0x07, 0x08 -> if (n >= 7) u8(d, o + 6) else 0
            else -> 0
        }
        val sourceStart = when (subtype) {
            0x04, 0x05 -> 5
            0x07, 0x08 -> 7
            else -> n
        }
        if (sourceStart + sourceCount > n) {
            warnings += "Daftar source entity terpotong pada unit $id."
            return null
        }
        val sources = (0 until sourceCount).map { u8(d, o + sourceStart + it) }
        val name = when (subtype) {
            0x04 -> "Mixer Unit"
            0x05 -> "Selector Unit"
            0x07 -> "Processing Unit"
            else -> "Extension Unit"
        }
        return UacEntity(id, subtype, name, sourceIds = sources)
    }

    private fun parseFeatureUnit(
        d: ByteArray, o: Int, n: Int, warnings: MutableList<String>
    ): UacEntity? {
        if (n < 7) {
            warnings += "Feature Unit terlalu pendek pada offset $o."
            return null
        }
        val id = u8(d, o + 3)
        val source = u8(d, o + 4)
        val controlSize = u8(d, o + 5)
        if (controlSize !in 1..4) {
            warnings += "Feature Unit $id memiliki bControlSize tidak didukung ($controlSize)."
            return null
        }
        val controlsEnd = n - 1 // final byte is iFeature
        val controlBytes = controlsEnd - 6
        if (controlBytes < controlSize || controlBytes % controlSize != 0) {
            warnings += "Bitmap kontrol Feature Unit $id tidak utuh."
            return null
        }
        val channelCount = controlBytes / controlSize
        val bitNames = listOf(
            "Mute", "Volume", "Bass", "Mid", "Treble",
            "Graphic Equalizer", "Automatic Gain", "Delay",
            "Bass Boost", "Loudness"
        )
        val raw = mutableListOf<Long>()
        val capabilities = mutableListOf<UacControlCapability>()
        for (channel in 0 until channelCount) {
            var bits = 0L
            for (b in 0 until controlSize) {
                bits = bits or (u8(d, o + 6 + channel * controlSize + b).toLong() shl (8 * b))
            }
            raw += bits
            bitNames.forEachIndexed { bit, label ->
                capabilities += UacControlCapability(channel, bit, label, (bits and (1L shl bit)) != 0L)
            }
        }
        return UacEntity(
            id = id, subtype = 0x06, typeName = "Feature Unit",
            sourceIds = listOf(source), controls = capabilities,
            rawControlBitsByChannel = raw,
            description = "Control size ${controlSize} byte · $channelCount control block(s)"
        )
    }

    private fun u8(d: ByteArray, i: Int): Int = d[i].toInt() and 0xFF
    private fun u16(d: ByteArray, i: Int): Int = u8(d, i) or (u8(d, i + 1) shl 8)
}
