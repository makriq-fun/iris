package com.makriq.iris.data

import com.makriq.iris.protocol.ams.CameraDevice

/**
 * Pure helpers for persisting and applying a user-defined camera order.
 */
object CameraOrder {

    /**
     * Reorders [devices] according to [savedSerials].
     *
     * - Devices whose serial appears in [savedSerials] come first, in the saved order.
     * - Newly discovered devices not present in [savedSerials] follow in their original order.
     * - Stale serials in [savedSerials] that are no longer in [devices] are ignored.
     */
    fun apply(devices: List<CameraDevice>, savedSerials: List<String>): List<CameraDevice> {
        if (devices.size <= 1 || savedSerials.isEmpty()) return devices
        val rank = HashMap<String, Int>(savedSerials.size)
        savedSerials.forEachIndexed { index, serial ->
            rank.putIfAbsent(serial, index)
        }
        return devices.withIndex()
            .sortedWith(
                compareBy<IndexedValue<CameraDevice>>(
                    { rank[it.value.serial] ?: Int.MAX_VALUE },
                    { it.index },
                ),
            )
            .map { it.value }
    }

    /**
     * Returns a copy of [serials] with the item at [fromIndex] moved to [toIndex].
     * Returns [serials] unchanged if indices are equal or out of bounds.
     */
    fun move(serials: List<String>, fromIndex: Int, toIndex: Int): List<String> {
        if (fromIndex == toIndex) return serials
        if (fromIndex !in serials.indices || toIndex !in serials.indices) return serials
        val mutable = serials.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        return mutable
    }

    fun encode(serials: List<String>): String =
        serials.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(separator = DELIMITER)

    fun decode(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(DELIMITER)
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
    }

    private const val DELIMITER = "\n"
}
