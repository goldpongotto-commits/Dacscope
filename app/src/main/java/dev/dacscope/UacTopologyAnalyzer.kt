
package dev.dacscope

/**
 * Read-only USB Audio Class 1.0 AudioControl topology analyzer.
 *
 * Parses standard USB descriptors only.
 * It never claims interfaces or sends USB control requests.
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

    private data class ChannelCluster(
        val channels: Int,
        val channelConfig: Int?
    )

    private data class PendingMixer(
        val entityId: Int,
        val sourceIds: List<Int>,
        val outputChannels: Int,
        val bitmapStart: Int,
        val descriptorEnd: Int
    )

    private data class ParsedUnit(
        val entity: UacEntity,
        val pendingMixer: PendingMixer? = null
    )

    fun analyze(configuration: ByteArray?): UacTopologyResult {
        if (configuration == null) {
            return UacTopologyResult(
                emptyList(),
                listOf("Configuration descriptor tidak tersedia."),
                emptyList(),
                false
            )
        }

        val warnings = mutableListOf<String>()
        val entities = mutableListOf<UacEntity>()
        val pendingMixers = mutableListOf<PendingMixer>()
        val acInterfaces = linkedSetOf<Int>()

        var currentInterface = -1
        var currentClass = -1
        var currentSubclass = -1
        var version: Int? = null
        var offset = 0

        // Parse the configuration descriptor safely.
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

                    // Do not accidentally reuse the previous interface.
                    currentInterface = -1
                    currentClass = -1
                    currentSubclass = -1
                } else {
                    currentInterface = u8(configuration, offset + 2)
                    currentClass = u8(configuration, offset + 5)
                    currentSubclass = u8(configuration, offset + 6)

                    if (currentClass == 1 && currentSubclass == 1) {
                        acInterfaces += currentInterface
                    }
                }
            } else if (
                type == CS_INTERFACE &&
                currentInterface in acInterfaces &&
                currentClass == 1 &&
                currentSubclass == 1 &&
                length >= 3
            ) {
                when (u8(configuration, offset + 2)) {

                    // AudioControl Header
                    0x01 -> {
                        if (length < 8) {
                            warnings +=
                                "AudioControl Header terlalu pendek pada offset $offset."
                        } else {
                            val foundVersion = u16(configuration, offset + 3)

                            if (version == null) {
                                version = foundVersion
                            } else if (version != foundVersion) {
                                warnings +=
                                    "AudioControl Header memiliki versi berbeda."
                            }
                        }
                    }

                    // Input Terminal
                    0x02 -> {
                        parseInput(
                            configuration,
                            offset,
                            length,
                            warnings
                        )?.let(entities::add)
                    }

                    // Output Terminal
                    0x03 -> {
                        parseOutput(
                            configuration,
                            offset,
                            length,
                            warnings
                        )?.let(entities::add)
                    }

                    // Mixer, Selector, Processing, Extension Unit
                    0x04, 0x05, 0x07, 0x08 -> {
                        val parsed = parseUnit(
                            configuration,
                            offset,
                            length,
                            u8(configuration, offset + 2),
                            warnings
                        )

                        if (parsed != null) {
                            entities += parsed.entity
                            parsed.pendingMixer?.let(pendingMixers::add)
                        }
                    }

                    // Feature Unit
                    0x06 -> {
                        parseFeature(
                            configuration,
                            offset,
                            length,
                            warnings
                        )?.let(entities::add)
                    }
                }
            }

            offset += length
        }

        val supported = version == 0x0100

        if (version == null) {
            warnings += "UAC AudioControl Header tidak ditemukan."
        } else if (!supported) {
            warnings +=
                "Topology parser hanya mendukung UAC 1.0; " +
                "versi terdeteksi 0x%04X.".format(version)
        }

        if (supported) {
            validateEntityReferences(entities, warnings)

            val entitiesById = entities.groupBy { it.id }
            val reportedCycles = mutableSetOf<Int>()

            // Resolve channel clusters through the entity graph.
            fun resolveCluster(
                entityId: Int,
                visiting: MutableSet<Int> = mutableSetOf()
            ): ChannelCluster? {

                val matches = entitiesById[entityId] ?: return null

                // Duplicate IDs make the source ambiguous.
                if (matches.size != 1) return null

                val entity = matches.first()

                if (!visiting.add(entityId)) {
                    if (reportedCycles.add(entityId)) {
                        warnings +=
                            "Siklus referensi entity terdeteksi pada ID $entityId."
                    }
                    return null
                }

                val result = when (entity.subtype) {

                    // Input Terminal defines a channel cluster.
                    0x02 -> {
                        val count = entity.channels ?: 0

                        if (count > 0) {
                            ChannelCluster(count, entity.channelConfig)
                        } else {
                            null
                        }
                    }

                    // Feature Unit preserves its source channel cluster.
                    0x06 -> {
                        val source = entity.sourceIds.singleOrNull()
                        if (source != null) {
                            resolveCluster(source, visiting)
                        } else {
                            null
                        }
                    }

                    // Selector Unit can select one of several sources.
                    // Its output is known only when all possible sources
                    // have the same channel count.
                    0x05 -> {
                        val sourceClusters = entity.sourceIds.map {
                            resolveCluster(it, visiting)
                        }

                        if (
                            sourceClusters.isNotEmpty() &&
                            sourceClusters.all { it != null }
                        ) {
                            val valid = sourceClusters.filterNotNull()
                            val channelCounts = valid.map { it.channels }.distinct()

                            if (channelCounts.size == 1) {
                                val configs = valid.map { it.channelConfig }.distinct()

                                ChannelCluster(
                                    valid.first().channels,
                                    configs.singleOrNull()
                                )
                            } else {
                                warnings +=
                                    "Channel cluster Selector Unit ${entity.id} " +
                                    "ambigu karena sumber memiliki jumlah channel berbeda."
                                null
                            }
                        } else {
                            null
                        }
                    }

                    // These units define their own output cluster.
                    0x04, 0x07, 0x08 -> {
                        val count = entity.channels ?: 0

                        if (count > 0) {
                            ChannelCluster(count, entity.channelConfig)
                        } else {
                            null
                        }
                    }

                    else -> {
                        val count = entity.channels ?: 0

                        if (count > 0) {
                            ChannelCluster(count, entity.channelConfig)
                        } else {
                            null
                        }
                    }
                }

                visiting.remove(entityId)
                return result
            }

            // Validate Mixer Unit control bitmap sizes.
            for (mixer in pendingMixers) {
                val sourceClusters = mixer.sourceIds.map {
                    resolveCluster(it)
                }

                if (
                    sourceClusters.isEmpty() ||
                    sourceClusters.any { it == null }
                ) {
                    warnings +=
                        "Ukuran bitmap Mixer Unit ${mixer.entityId} " +
                        "tidak dapat divalidasi karena channel cluster " +
                        "salah satu source tidak diketahui."
                    continue
                }

                val inputChannels = sourceClusters
                    .filterNotNull()
                    .sumOf { it.channels }

                val outputChannels = mixer.outputChannels

                if (inputChannels <= 0 || outputChannels <= 0) {
                    warnings +=
                        "Jumlah channel Mixer Unit ${mixer.entityId} tidak valid."
                    continue
                }

                // UAC 1.0 Mixer Unit bitmap:
                // ceil(total input channels * output channels / 8)
                val bitmapBits =
                    inputChannels.toLong() * outputChannels.toLong()

                val bitmapBytes =
                    ((bitmapBits + 7L) / 8L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

                // One final byte is required for iMixer.
                val requiredEnd =
                    mixer.bitmapStart.toLong() +
                    bitmapBytes.toLong() +
                    1L

                if (requiredEnd > mixer.descriptorEnd.toLong()) {
                    warnings +=
                        "Bitmap kontrol Mixer Unit ${mixer.entityId} terpotong " +
                        "(butuh $bitmapBytes byte bitmap dan 1 byte iMixer)."
                }
            }

            // Resolve inherited channel information for Feature Units.
            for (index in entities.indices) {
                val entity = entities[index]

                if (entity.subtype == 0x06) {
                    val cluster = resolveCluster(entity.id)

                    if (cluster != null) {
                        entities[index] = entity.copy(
                            channels = cluster.channels,
                            channelConfig = cluster.channelConfig
                        )
                    }
                }
            }

            // Validate Feature Unit control block count.
            for (entity in entities) {
                if (entity.subtype != 0x06) continue

                val sourceId = entity.sourceIds.singleOrNull() ?: continue
                val sourceCluster = resolveCluster(sourceId) ?: continue
                val expectedBlocks = sourceCluster.channels + 1
                val actualBlocks = entity.rawControlBitsByChannel.size

                if (actualBlocks != expectedBlocks) {
                    warnings +=
                        "Feature Unit ${entity.id} memiliki $actualBlocks " +
                        "control block; berdasarkan source seharusnya " +
                        "$expectedBlocks (master + ${sourceCluster.channels} channel)."
                }
            }
        }

        return UacTopologyResult(
            if (supported) entities else emptyList(),
            warnings.distinct(),
            acInterfaces.sorted(),
            supported
        )
    }

    private fun validateEntityReferences(
        entities: List<UacEntity>,
        warnings: MutableList<String>
    ) {
        val counts = entities.groupingBy { it.id }.eachCount()

        counts.filterValues { it > 1 }.keys.forEach {
            warnings += "Entity ID $it muncul lebih dari sekali."
        }

        val knownIds = entities.map { it.id }.toSet()

        entities
            .flatMap { it.sourceIds }
            .distinct()
            .filter { it !in knownIds }
            .forEach {
                warnings += "Entity merujuk source ID $it yang tidak ditemukan."
            }

        if (entities.any { it.id == 0 }) {
            warnings += "Entity menggunakan ID 0 yang dicadangkan."
        }
    }

    private fun parseInput(
        d: ByteArray,
        o: Int,
        n: Int,
        w: MutableList<String>
    ): UacEntity? {
        if (n < 12) {
            w += "Input Terminal terlalu pendek pada offset $o."
            return null
        }

        val channels = u8(d, o + 7)

        if (channels == 0) {
            w += "Input Terminal pada offset $o memiliki jumlah channel 0."
        }

        return UacEntity(
            id = u8(d, o + 3),
            subtype = 0x02,
            typeName = "Input Terminal",
            terminalType = u16(d, o + 4),
            channels = channels,
            channelConfig = u16(d, o + 8),
            description = "Terminal type 0x%04X".format(u16(d, o + 4))
        )
    }

    private fun parseOutput(
        d: ByteArray,
        o: Int,
        n: Int,
        w: MutableList<String>
    ): UacEntity? {
        if (n < 9) {
            w += "Output Terminal terlalu pendek pada offset $o."
            return null
        }

        return UacEntity(
            id = u8(d, o + 3),
            subtype = 0x03,
            typeName = "Output Terminal",
            terminalType = u16(d, o + 4),
            sourceIds = listOf(u8(d, o + 7))
        )
    }

    private fun parseUnit(
        d: ByteArray,
        o: Int,
        n: Int,
        subtype: Int,
        w: MutableList<String>
    ): ParsedUnit? {

        val id = u8(d, o + 3)

        // Mixer and Selector:
        // bUnitID at +3, bNrInPins at +4.
        //
        // Processing and Extension:
        // bUnitID at +3, wProcess/wExtensionCode at +4,
        // bNrInPins at +6.
        val countOffset =
            if (subtype == 0x04 || subtype == 0x05) 4 else 6

        if (n <= countOffset) {
            w += "Unit $id terlalu pendek."
            return null
        }

        val sourceCount = u8(d, o + countOffset)
        val sourceStart = countOffset + 1
        val sourceEnd = sourceStart + sourceCount

        if (sourceEnd > n) {
            w += "Daftar source entity terpotong pada unit $id."
            return null
        }

        if (sourceCount == 0) {
            w += "Unit $id tidak memiliki input pin."
        }

        val sources = (0 until sourceCount).map {
            u8(d, o + sourceStart + it)
        }

        var channels: Int? = null
        var channelConfig: Int? = null
        var pendingMixer: PendingMixer? = null

        when (subtype) {

            // Mixer Unit
            0x04 -> {
                // bNrChannels + wChannelConfig + iChannelNames
                // + bmControls + iMixer
                if (n < sourceEnd + 6) {
                    w +=
                        "Mixer Unit $id terlalu pendek untuk informasi channel."
                    return null
                }

                channels = u8(d, o + sourceEnd)
                channelConfig = u16(d, o + sourceEnd + 1)

                if (channels <= 0) {
                    w += "Mixer Unit $id memiliki jumlah output channel 0."
                    return null
                }

                // iChannelNames is at sourceEnd + 3.
                // bmControls begins at sourceEnd + 4.
                val bitmapStart = o + sourceEnd + 4

                pendingMixer = PendingMixer(
                    entityId = id,
                    sourceIds = sources,
                    outputChannels = channels,
                    bitmapStart = bitmapStart,
                    descriptorEnd = o + n
                )
            }

            // Selector Unit
            0x05 -> {
                if (n < sourceEnd + 1) {
                    w +=
                        "Selector Unit $id tidak memiliki iSelector."
                    return null
                }
            }

            // Processing Unit / Extension Unit
            0x07, 0x08 -> {
                // bNrChannels + wChannelConfig + iChannelNames
                // + bControlSize + bmControls + iProcessing/iExtension
                if (n < sourceEnd + 6) {
                    w +=
                        "Processing/Extension Unit $id terpotong."
                    return null
                }

                channels = u8(d, o + sourceEnd)
                channelConfig = u16(d, o + sourceEnd + 1)

                if (channels <= 0) {
                    w +=
                        "Processing/Extension Unit $id memiliki jumlah channel 0."
                }

                val controlSizeOffset = sourceEnd + 4
                val controlSize = u8(d, o + controlSizeOffset)

                val requiredLength =
                    controlSizeOffset + 1 + controlSize + 1

                if (requiredLength > n) {
                    w +=
                        "Bitmap kontrol Processing/Extension Unit $id terpotong."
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

        return ParsedUnit(
            entity = UacEntity(
                id = id,
                subtype = subtype,
                typeName = name,
                sourceIds = sources,
                channels = channels,
                channelConfig = channelConfig
            ),
            pendingMixer = pendingMixer
        )
    }

    private fun parseFeature(
        d: ByteArray,
        o: Int,
        n: Int,
        w: MutableList<String>
    ): UacEntity? {

        if (n < 7) {
            w += "Feature Unit terlalu pendek pada offset $o."
            return null
        }

        val id = u8(d, o + 3)
        val source = u8(d, o + 4)
        val size = u8(d, o + 5)

        if (size !in 1..4) {
            w +=
                "Feature Unit $id memiliki bControlSize tidak didukung ($size)."
            return null
        }

        // Descriptor layout:
        // 6-byte prefix + control blocks + 1-byte iFeature.
        val controlBytes = n - 7

        if (controlBytes < size || controlBytes % size != 0) {
            w += "Bitmap kontrol Feature Unit $id tidak utuh."
            return null
        }

        val blockCount = controlBytes / size
        val raw = mutableListOf<Long>()
        val controls = mutableListOf<UacControlCapability>()

        val names = listOf(
            "Mute",
            "Volume",
            "Bass",
            "Mid",
            "Treble",
            "Graphic Equalizer",
            "Automatic Gain",
            "Delay",
            "Bass Boost",
            "Loudness"
        )

        for (channel in 0 until blockCount) {
            var bits = 0L

            for (byteIndex in 0 until size) {
                val value = u8(
                    d,
                    o + 6 + channel * size + byteIndex
                )

                bits = bits or (
                    value.toLong() shl (8 * byteIndex)
                )
            }

            raw += bits

            names.forEachIndexed { bit, label ->
                controls += UacControlCapability(
                    channel = channel,
                    bit = bit,
                    name = label,
                    advertised = (bits and (1L shl bit)) != 0L
                )
            }
        }

        return UacEntity(
            id = id,
            subtype = 0x06,
            typeName = "Feature Unit",
            sourceIds = listOf(source),
            controls = controls,
            rawControlBitsByChannel = raw,
            description =
                "Control size $size byte · $blockCount control block(s)"
        )
    }

    private fun u8(d: ByteArray, i: Int): Int =
        d[i].toInt() and 0xFF

    private fun u16(d: ByteArray, i: Int): Int =
        u8(d, i) or (u8(d, i + 1) shl 8)
}
