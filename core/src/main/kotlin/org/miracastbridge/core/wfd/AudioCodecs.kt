package org.miracastbridge.core.wfd

/** Audio formats this source can produce. All are 48 kHz, 16-bit, stereo. */
enum class AudioSelection(val parameterValue: String) {
    AAC("AAC 00000001 00"),
    LPCM("LPCM 00000002 00"),
    NONE("none"),
}

object AudioCodecs {
    private const val AAC_48K_STEREO = 0x1L
    private const val LPCM_48K_STEREO = 0x2L

    /** Parses `wfd_audio_codecs` into codec name to mode bitmap. */
    fun parse(value: String): Map<String, Long> {
        val text = value.trim()
        if (text.isEmpty() || text.equals("none", ignoreCase = true)) return emptyMap()
        return text.split(',').mapNotNull { entry ->
            val fields = entry.trim().split(Regex("\\s+"))
            val modes = fields.getOrNull(1)?.toLongOrNull(16) ?: return@mapNotNull null
            fields[0].uppercase() to modes
        }.toMap()
    }

    /**
     * AAC first because it needs a tenth of the airtime; LPCM is the codec every audio-capable sink must
     * accept (WFD v2.1 §6.1).
     */
    fun select(sink: Map<String, Long>, audioWanted: Boolean): AudioSelection = when {
        !audioWanted || sink.isEmpty() -> AudioSelection.NONE
        (sink["AAC"] ?: 0) and AAC_48K_STEREO != 0L -> AudioSelection.AAC
        (sink["LPCM"] ?: 0) and LPCM_48K_STEREO != 0L -> AudioSelection.LPCM
        else -> AudioSelection.NONE
    }
}
