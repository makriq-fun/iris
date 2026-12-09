package com.makriq.iris.protocol.media

/**
 * Lightweight Annex-B HEVC (H.265) NAL unit utilities shared between `:node` and `:app`.
 */
object HevcNal {

    const val NAL_IDR_W_RADL = 19
    const val NAL_IDR_N_LP = 20
    const val NAL_CRA_NUT = 21
    const val NAL_VPS = 32
    const val NAL_SPS = 33
    const val NAL_PPS = 34

    data class Slice(
        val type: Int,
        val startCodeStart: Int,
        val payloadStart: Int,
        val end: Int,
    )

    fun splitNals(data: ByteArray): List<Slice> {
        val out = ArrayList<Slice>(4)
        var cursor = 0
        while (true) {
            val sc = findStartCode(data, cursor) ?: break
            val headerStart = sc.first + sc.second
            if (headerStart + 1 >= data.size) break
            val type = (data[headerStart].toInt() shr 1) and 0x3F
            val next = findStartCode(data, headerStart + 2)
            val end = next?.first ?: data.size
            out += Slice(
                type = type,
                startCodeStart = sc.first,
                payloadStart = headerStart + 2,
                end = end,
            )
            cursor = end
        }
        return out
    }

    fun isKeyFrame(annexB: ByteArray): Boolean = splitNals(annexB).any {
        it.type == NAL_IDR_W_RADL || it.type == NAL_IDR_N_LP || it.type == NAL_CRA_NUT
    }

    fun hasParameterSets(annexB: ByteArray): Boolean = splitNals(annexB).any { it.type == NAL_SPS }

    /** Extracts concatenated VPS+SPS+PPS Annex-B parameter sets if SPS is present. */
    fun extractConfigBlob(annexB: ByteArray): ByteArray? {
        val nals = splitNals(annexB).filter {
            it.type == NAL_VPS || it.type == NAL_SPS || it.type == NAL_PPS
        }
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
}
