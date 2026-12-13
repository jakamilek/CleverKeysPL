package tribixbite.cleverkeys.popover

import tribixbite.cleverkeys.persist.LearnedDataStorage

/** Eight slots per key, with a combined score of at most 32. No event history. */
internal class SubkeyScores(private val storage: LearnedDataStorage) {
    fun count(key: String, slot: Int, variant: String): Int {
        val cell = storage.getString(key)?.split(',')?.getOrNull(slot) ?: return 0
        return if (cell.substringBefore(':') == variant) score(cell) else 0
    }

    private fun score(cell: String) = cell.substringAfter(':', "").toIntOrNull()?.coerceIn(0, 32) ?: 0

    @Synchronized fun record(key: String, slot: Int, variant: String) {
        val previous = storage.getString(key)?.split(',').orEmpty()
        val cells = Array(8) { previous.getOrNull(it).orEmpty() }
        if (cells[slot].substringBefore(':') != variant) cells[slot] = ""
        if (cells.sumOf(::score) >= 32) {
            for (i in cells.indices) {
                val half = score(cells[i]) / 2
                cells[i] = if (half == 0) "" else cells[i].substringBefore(':') + ":" + half
            }
        }
        cells[slot] = variant + ":" + (score(cells[slot]) + 1)
        storage.putString(key, cells.joinToString(","))
    }

    fun hasData() = storage.keys().isNotEmpty()

    @Synchronized fun clear() = storage.keys().forEach(storage::remove)
}
