package com.makriq.iris.media

/**
 * Spec-compliant ITU-T H.265 (HEVC) SPS parser and parameter-set extractor.
 *
 * Parses `profile_tier_level` (including the 8-bit `general_level_idc`) and applies
 * conformance cropping window offsets when present, so coded dimensions like 1088
 * properly report 1080.
 */
object HevcSpsParser {

    data class VideoSize(val width: Int, val height: Int) {
        val aspectRatio: Float get() = if (height > 0) width.toFloat() / height else 16f / 9f
    }

    private const val NAL_VPS = 32
    private const val NAL_SPS = 33
    private const val NAL_PPS = 34
    private const val NAL_IDR_W_RADL = 19
    private const val NAL_IDR_N_LP = 20
    private const val NAL_CRA_NUT = 21

    fun findSize(annexB: ByteArray): VideoSize? {
        for (nal in splitNals(annexB)) {
            if (nal.type == NAL_SPS) {
                val rbsp = toRbsp(annexB, nal.payloadStart, nal.end)
                parseSps(rbsp)?.let { return it }
            }
        }
        return null
    }

    /** Extracts concatenated VPS+SPS+PPS Annex-B parameter sets if present in [annexB]. */
    fun extractConfigBlob(annexB: ByteArray): ByteArray? {
        val nals = splitNals(annexB).filter { it.type == NAL_VPS || it.type == NAL_SPS || it.type == NAL_PPS }
        if (nals.none { it.type == NAL_SPS }) return null
        val total = nals.sumOf { it.end - it.startCodeStart }
        val out = ByteArray(total)
        var pos = 0
        for (nal in nals) {
            val len = nal.end - nal.startCodeStart
            annexB.copyInto(out, pos, nal.startCodeStart, nal.end)
            pos += len
        }
        return out
    }

    fun isKeyFrame(annexB: ByteArray): Boolean = splitNals(annexB).any {
        it.type == NAL_IDR_W_RADL || it.type == NAL_IDR_N_LP || it.type == NAL_CRA_NUT
    }

    private fun parseSps(rbsp: ByteArray): VideoSize? = try {
        val reader = BitReader(rbsp)
        reader.skip(4) // sps_video_parameter_set_id
        val maxSubLayersMinus1 = reader.read(3)
        reader.skip(1) // sps_temporal_id_nesting_flag
        skipProfileTierLevel(reader, maxSubLayersMinus1)

        val spsId = reader.ue()
        val chromaFormatIdc = reader.ue()
        if (chromaFormatIdc == 3) reader.skip(1) // separate_colour_plane_flag

        val codedWidth = reader.ue()
        val codedHeight = reader.ue()
        var width = codedWidth
        var height = codedHeight

        val conformanceWindowFlag = reader.read(1) == 1
        if (conformanceWindowFlag) {
            val left = reader.ue()
            val right = reader.ue()
            val top = reader.ue()
            val bottom = reader.ue()
            val subWidthC = if (chromaFormatIdc == 1 || chromaFormatIdc == 2) 2 else 1
            val subHeightC = if (chromaFormatIdc == 1) 2 else 1
            val croppedW = codedWidth - (left + right) * subWidthC
            val croppedH = codedHeight - (top + bottom) * subHeightC
            if (croppedW > 0 && croppedH > 0) {
                width = croppedW
                height = croppedH
            }
        }

        val bitDepthLuma = reader.ue()
        val bitDepthChroma = reader.ue()
        val pocLsb = reader.ue()

        val sane = spsId in 0..15 &&
            chromaFormatIdc in 0..3 &&
            width in 16..8192 &&
            height in 16..8192 &&
            bitDepthLuma in 0..8 &&
            bitDepthChroma in 0..8 &&
            pocLsb in 0..12
        if (sane) VideoSize(width, height) else null
    } catch (_: RuntimeException) {
        null
    }

    private fun skipProfileTierLevel(reader: BitReader, maxSubLayersMinus1: Int) {
        reader.skip(2) // general_profile_space
        reader.skip(1) // general_tier_flag
        reader.skip(5) // general_profile_idc
        reader.skip(32) // general_profile_compatibility_flag[32]
        reader.skip(48) // constraint indicator flags (4 + 43 + 1)
        reader.skip(8) // general_level_idc (ITU-T H.265 §7.3.3)

        val subLayerProfilePresent = BooleanArray(maxSubLayersMinus1)
        val subLayerLevelPresent = BooleanArray(maxSubLayersMinus1)
        for (i in 0 until maxSubLayersMinus1) {
            subLayerProfilePresent[i] = reader.read(1) == 1
            subLayerLevelPresent[i] = reader.read(1) == 1
        }
        if (maxSubLayersMinus1 > 0) {
            repeat(8 - maxSubLayersMinus1) { reader.skip(2) }
        }
        for (i in 0 until maxSubLayersMinus1) {
            if (subLayerProfilePresent[i]) reader.skip(88)
            if (subLayerLevelPresent[i]) reader.skip(8)
        }
    }

    private data class NalUnit(
        val type: Int,
        val startCodeStart: Int,
        val payloadStart: Int,
        val end: Int,
    )

    private fun splitNals(data: ByteArray): List<NalUnit> {
        val out = ArrayList<NalUnit>(4)
        var cursor = 0
        while (true) {
            val sc = findStartCode(data, cursor) ?: break
            val headerStart = sc.first + sc.second
            if (headerStart + 1 >= data.size) break
            val type = (data[headerStart].toInt() shr 1) and 0x3F
            val next = findStartCode(data, headerStart + 2)
            val end = next?.first ?: data.size
            out += NalUnit(
                type = type,
                startCodeStart = sc.first,
                payloadStart = headerStart + 2,
                end = end,
            )
            cursor = end
        }
        return out
    }

    /** Returns Pair(startIndex, startCodeLength (3 or 4)) or null. */
    private fun findStartCode(data: ByteArray, from: Int): Pair<Int, Int>? {
        var i = from
        while (i + 2 < data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                if (data[i + 2].toInt() == 1) return i to 3
                if (i + 3 < data.size && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) {
                    return i to 4
                }
            }
            i++
        }
        return null
    }

    private fun toRbsp(data: ByteArray, start: Int, end: Int): ByteArray {
        val out = ByteArray(end - start)
        var length = 0
        var zeroRun = 0
        var i = start
        while (i < end) {
            val v = data[i].toInt() and 0xFF
            if (zeroRun >= 2 && v == 0x03) {
                zeroRun = 0
                i++
                continue
            }
            zeroRun = if (v == 0) zeroRun + 1 else 0
            out[length++] = data[i]
            i++
        }
        return out.copyOf(length)
    }

    private class BitReader(private val data: ByteArray) {
        private var bitPos = 0

        fun read(bits: Int): Int {
            var value = 0
            repeat(bits) {
                val byteIdx = bitPos ushr 3
                if (byteIdx >= data.size) throw IllegalStateException("truncated")
                val bitIdx = 7 - (bitPos and 7)
                value = (value shl 1) or ((data[byteIdx].toInt() ushr bitIdx) and 1)
                bitPos++
            }
            return value
        }

        fun skip(bits: Int) {
            bitPos += bits
            if (bitPos > data.size * 8) throw IllegalStateException("truncated")
        }

        fun ue(): Int {
            var zeros = 0
            while (read(1) == 0) {
                zeros++
                if (zeros > 31) throw IllegalStateException("invalid exp-golomb")
            }
            if (zeros == 0) return 0
            return (1 shl zeros) - 1 + read(zeros)
        }
    }
}
