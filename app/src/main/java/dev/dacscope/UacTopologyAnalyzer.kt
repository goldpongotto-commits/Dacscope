package dev.dacscope

/**
 * Read-only USB Audio Class 1.0 AudioControl topology analyzer.
 * Parses standard descriptors only; it never claims interfaces or sends USB requests.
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
    val featureUnits get() = entities.filter { it.subtype == 0x06 }
    val inputTerminals get() = entities.filter { it.subtype == 0x02 }
    val outputTerminals get() = entities.filter { it.subtype == 0x03 }
}

object UacTopologyAnalyzer {
    private const val INTERFACE = 0x04
    private const val CS_INTERFACE = 0x24

    fun analyze(configuration: ByteArray?): UacTopologyResult {
        if (configuration == null) return UacTopologyResult(
            emptyList(), listOf("Configuration descriptor tidak tersedia."), emptyList(), false
        )

        val warnings = mutableListOf<String>()
        val entities = mutableListOf<UacEntity>()
        val acInterfaces = linkedSetOf<Int>()
        var currentInterface = -1
        var currentClass = -1
        var currentSubclass = -1
        var version: Int? = null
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

            if (type == INTERFACE) {
                if (length < 9) {
                    warnings += "Interface Descriptor terlalu pendek pada offset $offset."
                } else {
                    currentInterface = u8(configuration, offset + 2)
                    currentClass = u8(configuration, offset + 5)
                    currentSubclass = u8(configuration, offset + 6)
                    if (currentClass == 1 && currentSubclass == 1) acInterfaces += currentInterface
                }
            } else if (type == CS_INTERFACE && currentInterface in acInterfaces &&
                currentClass == 1 && currentSubclass == 1 && length >= 3
            ) {
                when (u8(configuration, offset + 2)) {
                    0x01 -> {
                        if (length < 8) warnings += "AudioControl Header terlalu pendek pada offset $offset."
                        else {
                            val found = u16(configuration, offset + 3)
                            if (version == null) version = found
                            else if (version != found) warnings += "AudioControl Header memiliki versi berbeda."
                        }
                    }
                    0x02 -> parseInput(configuration, offset, length, warnings)?.let(entities::add)
                    0x03 -> parseOutput(configuration, offset, length, warnings)?.let(entities::add)
                    0x04, 0x05, 0x07, 0x08 ->
                        parseUnit(configuration, offset, length, u8(configuration, offset + 2), warnings)
                            ?.let(entities::add)
                    0x06 -> parseFeature(configuration, offset, length, warnings)?.let(entities::add)
                }
            }
            offset += length
        }

        val supported = version == 0x0100
        if (version == null) warnings += "UAC AudioControl Header tidak ditemukan."
        else if (!supported) warnings +=
            "Topology parser hanya mendukung UAC 1.0; versi terdeteksi 0x%04X.".format(version)

        if (supported) {
            val counts = entities.groupingBy { it.id }.eachCount()
            counts.filterValues { it > 1 }.keys.forEach { warnings += "Entity ID $it muncul lebih dari sekali." }
            val known = entities.map { it.id }.toSet()
            entities.flatMap { it.sourceIds }.distinct().filter { it !in known }.forEach {
                warnings += "Entity merujuk source ID $it yang tidak ditemukan."
            }
            if (entities.any { it.id == 0 }) warnings += "Entity menggunakan ID 0 yang dicadangkan."
        }

        return UacTopologyResult(
            if (supported) entities else emptyList(),
            warnings.distinct(),
            acInterfaces.sorted(),
            supported
        )
    }

    private fun parseInput(d: ByteArray, o: Int, n: Int, w: MutableList<String>): UacEntity? {
        if (n < 12) { w += "Input Terminal terlalu pendek pada offset $o."; return null }
        return UacEntity(
            u8(d, o + 3), 0x02, "Input Terminal",
            terminalType = u16(d, o + 4),
            channels = u8(d, o + 7),
            channelConfig = u16(d, o + 8),
            description = "Terminal type 0x%04X".format(u16(d, o + 4))
        )
    }

    private fun parseOutput(d: ByteArray, o: Int, n: Int, w: MutableList<String>): UacEntity? {
        if (n < 9) { w += "Output Terminal terlalu pendek pada offset $o."; return null }
        return UacEntity(
            u8(d, o + 3), 0x03, "Output Terminal",
            terminalType = u16(d, o + 4), sourceIds = listOf(u8(d, o + 7))
        )
    }

    private fun parseUnit(d: ByteArray, o: Int, n: Int, subtype: Int, w: MutableList<String>): UacEntity? {
        val id = u8(d, o + 3)
        val countOffset = if (subtype == 0x04 || subtype == 0x05) 4 else 6
        val sourceStart = countOffset + 1
        if (n <= countOffset) { w += "Unit $id terlalu pendek."; return null }
        val count = u8(d, o + countOffset)
        val sourceEnd = sourceStart + count
        if (sourceEnd > n) { w += "Daftar source entity terpotong pada unit $id."; return null }
        val sources = (0 until count).map { u8(d, o + sourceStart + it) }

        var channels: Int? = null
        var channelConfig: Int? = null
        when (subtype) {
            0x05 -> if (n < sourceEnd + 1) {
                w += "Selector Unit $id tidak memiliki iSelector."; return null
            }
            0x04 -> {
                if (n < sourceEnd + 5) { w += "Mixer Unit $id terpotong sebelum informasi channel."; return null }
                channels = u8(d, o + sourceEnd)
                channelConfig = u16(d, o + sourceEnd + 1)
                val bitmapBytes = ((count.toLong() * (channels ?: 0) * (channels ?: 0) + 7) / 8).toInt()
                if (sourceEnd + 5 + bitmapBytes > n) {
                    w += "Bitmap kontrol Mixer Unit $id terpotong."
                    return null
                }
            }
            0x07, 0x08 -> {
                // Processing/Extension Unit common prefix: process/extension code, pin count, sources.
                if (n < sourceEnd + 6) { w += "Processing/Extension Unit $id terpotong."; return null }
                channels = u8(d, o + sourceEnd)
                channelConfig = u16(d, o + sourceEnd + 1)
                val controlSizeOffset = sourceEnd + 4
                val controlSize = u8(d, o + controlSizeOffset)
                if (controlSizeOffset + 1 + controlSize + 1 > n) {
                    w += "Bitmap kontrol unit $id terpotong."
                    return null
                }
            }
        }
        val name = when (subtype) {
            0x04 -> "Mixer Unit"
            0x05 -> "Selector Unit"
            0x07 -> "Processing Unit"
            else -> "Extension Unit"
        }
        return UacEntity(id, subtype, name, sourceIds = sources, channels = channels, channelConfig = channelConfig)
    }

    private fun parseFeature(d: ByteArray, o: Int, n: Int, w: MutableList<String>): UacEntity? {
        if (n < 7) { w += "Feature Unit terlalu pendek pada offset $o."; return null }
        val id = u8(d, o + 3)
        val source = u8(d, o + 4)
        val size = u8(d, o + 5)
        if (size !in 1..4) { w += "Feature Unit $id memiliki bControlSize tidak didukung ($size)."; return null }
        val bytes = n - 7 // excludes 6-byte prefix and final iFeature
        if (bytes < size || bytes % size != 0) {
            w += "Bitmap kontrol Feature Unit $id tidak utuh."; return null
        }
        val blocks = bytes / size
        val names = listOf("Mute", "Volume", "Bass", "Mid", "Treble",
            "Graphic Equalizer", "Automatic Gain", "Delay", "Bass Boost", "Loudness")
        val raw = mutableListOf<Long>()
        val controls = mutableListOf<UacControlCapability>()
        for (channel in 0 until blocks) {
            var bits = 0L
            for (b in 0 until size) {
                bits = bits or (u8(d, o + 6 + channel * size + b).toLong() shl (8 * b))
            }
            raw += bits
            names.forEachIndexed { bit, label ->
                controls += UacControlCapability(channel, bit, label, bits and (1L shl bit) != 0L)
            }
        }
        return UacEntity(
            id, 0x06, "Feature Unit", sourceIds = listOf(source),
            controls = controls, rawControlBitsByChannel = raw,
            description = "Control size $size byte · $blocks control block(s)"
        )
    }

    private fun u8(d: ByteArray, i: Int) = d[i].toInt() and 0xFF
    private fun u16(d: ByteArray, i: Int) = u8(d, i) or (u8(d, i + 1) shl 8)
}
