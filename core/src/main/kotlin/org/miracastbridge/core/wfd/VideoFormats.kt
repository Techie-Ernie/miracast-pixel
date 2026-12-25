package org.miracastbridge.core.wfd

import java.util.Locale

/** The three resolution bitmaps carried by `wfd_video_formats` (WFD v2.1 §5.1.5). */
enum class ResolutionTable { CEA, VESA, HH }

data class VideoMode(
    val table: ResolutionTable,
    val bit: Int,
    val width: Int,
    val height: Int,
    val fps: Int,
    val interlaced: Boolean = false,
) {
    val mask: Long get() = 1L shl bit
    val macroblocks: Int get() = ((width + 15) / 16) * ((height + 15) / 16)
    override fun toString() = "${width}x$height${if (interlaced) "i" else "p"}$fps"
}

object VideoModes {
    private fun cea(bit: Int, w: Int, h: Int, fps: Int, i: Boolean = false) =
        VideoMode(ResolutionTable.CEA, bit, w, h, fps, i)

    /** WFD v2.1 §5.1.5.1. */
    val CEA: List<VideoMode> = listOf(
        cea(0, 640, 480, 60),
        cea(1, 720, 480, 60),
        cea(2, 720, 480, 60, i = true),
        cea(3, 720, 576, 50),
        cea(4, 720, 576, 50, i = true),
        cea(5, 1280, 720, 30),
        cea(6, 1280, 720, 60),
        cea(7, 1920, 1080, 30),
        cea(8, 1920, 1080, 60),
        cea(9, 1920, 1080, 60, i = true),
        cea(10, 1280, 720, 25),
        cea(11, 1280, 720, 50),
        cea(12, 1920, 1080, 25),
        cea(13, 1920, 1080, 50),
        cea(14, 1920, 1080, 50, i = true),
        cea(15, 1280, 720, 24),
        cea(16, 1920, 1080, 24),
    )

    /** WFD v2.1 §5.1.5.2. Even bits are 30 Hz, odd bits 60 Hz. Bit 29 (1920x1200p60) is reserved in R1. */
    val VESA: List<VideoMode> = pairs(
        ResolutionTable.VESA,
        800 to 600, 1024 to 768, 1152 to 864, 1280 to 768, 1280 to 800, 1360 to 768, 1366 to 768,
        1280 to 1024, 1400 to 1050, 1440 to 900, 1600 to 900, 1600 to 1200, 1680 to 1024, 1680 to 1050,
        1920 to 1200,
    ).filterNot { it.bit == 29 }

    /** WFD v2.1 §5.1.5.3. */
    val HH: List<VideoMode> = pairs(
        ResolutionTable.HH,
        800 to 480, 854 to 480, 864 to 480, 640 to 360, 960 to 540, 848 to 480,
    )

    val ALL: List<VideoMode> = CEA + VESA + HH

    /** Every Miracast device must support this one (WFD v2.1 §3.4.2). */
    val MANDATORY: VideoMode = CEA[0]

    private fun pairs(table: ResolutionTable, vararg sizes: Pair<Int, Int>) =
        sizes.flatMapIndexed { i, (w, h) ->
            listOf(VideoMode(table, 2 * i, w, h, 30), VideoMode(table, 2 * i + 1, w, h, 60))
        }
}

enum class H264Profile(val bit: Int) { CONSTRAINED_BASELINE(0x01), CONSTRAINED_HIGH(0x02) }

/** H.264 levels Miracast R1 can signal, with the Annex A limits needed to pick one. */
enum class H264Level(val bit: Int, val idc: Int, val maxMbPerSec: Int, val maxFrameMbs: Int, val maxKbps: Int) {
    L3_1(0x01, 31, 108_000, 3_600, 14_000),
    L3_2(0x02, 32, 216_000, 5_120, 20_000),
    L4_0(0x04, 40, 245_760, 8_192, 20_000),
    L4_1(0x08, 41, 245_760, 8_192, 50_000),
    L4_2(0x10, 42, 522_240, 8_704, 50_000);

    companion object {
        /** Lowest level able to carry [mode], or null if none of the R1 levels can. */
        fun minimumFor(mode: VideoMode): H264Level? =
            entries.firstOrNull { mode.macroblocks <= it.maxFrameMbs && mode.macroblocks * mode.fps <= it.maxMbPerSec }

        /** Sinks advertise their maximum level; some set several bits, so take the highest. */
        fun highestIn(mask: Int): H264Level? = entries.lastOrNull { it.bit and mask != 0 }
    }
}

/** One H.264 tuple of `wfd_video_formats`. */
data class VideoCapability(
    val profileMask: Int,
    val levelMask: Int,
    val cea: Long,
    val vesa: Long,
    val hh: Long,
) {
    fun supports(mode: VideoMode): Boolean = when (mode.table) {
        ResolutionTable.CEA -> cea
        ResolutionTable.VESA -> vesa
        ResolutionTable.HH -> hh
    } and mode.mask != 0L
}

data class VideoPreference(val maxWidth: Int = 1920, val maxHeight: Int = 1080, val maxFps: Int = 30)

/** The single format a source commits to in M4. */
data class VideoSelection(val mode: VideoMode, val profile: H264Profile, val level: H264Level) {
    /**
     * M4 form: native 00, exactly one profile, level and resolution bit, single slice per picture,
     * and no preferred display mode.
     */
    fun toParameterValue(): String {
        fun mask(t: ResolutionTable) = if (mode.table == t) mode.mask else 0L
        return String.format(
            Locale.ROOT, "00 00 %02X %02X %08X %08X %08X 00 0000 0000 00 none none",
            profile.bit, level.bit, mask(ResolutionTable.CEA), mask(ResolutionTable.VESA), mask(ResolutionTable.HH),
        )
    }

    override fun toString() = "$mode $profile $level"

    companion object {
        val MANDATORY = VideoSelection(VideoModes.MANDATORY, H264Profile.CONSTRAINED_BASELINE, H264Level.L3_1)
    }
}

object VideoFormats {
    /**
     * Parses the sink's M3 answer. Returns an empty list for `none`, and skips tuples that are malformed
     * instead of failing the session.
     */
    fun parse(value: String): List<VideoCapability> {
        val text = value.trim()
        if (text.isEmpty() || text.equals("none", ignoreCase = true)) return emptyList()
        return text.split(',').mapIndexedNotNull { index, tuple ->
            val fields = tuple.trim().split(Regex("\\s+"))
            // The first tuple is prefixed with "native" and "preferred-display-mode". A few sinks repeat
            // that prefix on every tuple, so tell the two layouts apart by where the 8-digit bitmaps start.
            val offset = if (index == 0 || fields.getOrNull(4)?.length == 8 && fields.getOrNull(2)?.length == 2) 2 else 0
            runCatching {
                VideoCapability(
                    profileMask = fields[offset].toInt(16),
                    levelMask = fields[offset + 1].toInt(16),
                    cea = fields[offset + 2].toLong(16),
                    vesa = fields[offset + 3].toLong(16),
                    hh = fields[offset + 4].toLong(16),
                )
            }.getOrNull()
        }
    }

    /**
     * Formats usable for this sink, best first. The list always contains the mandatory 640x480p60 so the
     * caller can step down when a sink rejects something it advertised.
     *
     * The bitstream is always Constrained Baseline, which a High-profile decoder can also play. That is why
     * a sink that only lists CHP still gets a CHP selection here.
     */
    fun rank(sink: List<VideoCapability>, preference: VideoPreference): List<VideoSelection> {
        fun candidates(maxFps: Int) = sink.flatMap { cap ->
            val profile = H264Profile.entries.firstOrNull { it.bit and cap.profileMask != 0 } ?: return@flatMap emptyList()
            val maxLevel = H264Level.highestIn(cap.levelMask) ?: return@flatMap emptyList()
            VideoModes.ALL.mapNotNull { mode ->
                val level = H264Level.minimumFor(mode)
                if (mode.interlaced || !cap.supports(mode) || level == null || level > maxLevel ||
                    mode.width > preference.maxWidth || mode.height > preference.maxHeight || mode.fps > maxFps
                ) null else VideoSelection(mode, profile, level)
            }
        }
        // A sink may list a size only at 60 fps. The size matters more than keeping to 30.
        val usable = candidates(preference.maxFps).takeIf { list -> list.any { it.mode.width > VideoSelection.MANDATORY.mode.width } }
            ?: candidates(Int.MAX_VALUE)
        val ranked = usable.sortedWith(
            compareByDescending<VideoSelection> { it.mode.width * it.mode.height }
                .thenByDescending { it.mode.fps }
                .thenBy { it.mode.table }
                .thenBy { it.profile },
        ).distinctBy { it.mode }
        // Honour the profile the sink listed even for the fallback.
        val fallbackProfile = sink.firstNotNullOfOrNull { cap ->
            H264Profile.entries.firstOrNull { it.bit and cap.profileMask != 0 }
        } ?: H264Profile.CONSTRAINED_BASELINE
        val fallback = VideoSelection.MANDATORY.copy(profile = fallbackProfile)
        return if (ranked.any { it.mode == fallback.mode }) ranked else ranked + fallback
    }
}
