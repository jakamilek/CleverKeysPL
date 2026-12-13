package tribixbite.cleverkeys.swipe.geometric

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class ColdDictionaryTest {
    private fun fixture(rows: List<Pair<String, Int>>): ByteArray {
        val b = ByteBuffer.allocate(48 + rows.sumOf { 3 + it.first.toByteArray().size })
            .order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x54444B43).putInt(2).putInt(0).putInt(rows.size).putInt(48)
        b.position(48)
        for ((word, rank) in rows) {
            val encoded = word.toByteArray()
            b.putShort(encoded.size.toShort()).put(encoded).put(rank.toByte())
        }
        return b.array()
    }

    @Test fun allUnsignedRanksKeepFileOrderAndFrequencyBytes() {
        val rows = (255 downTo 0).map { "żółć$it" to it } + (0..255).map { "łódź$it" to it }
        val bytes = fixture(rows)
        val dict = CkdtDictionaryReader.read(bytes, "pl") as ArrayBackedDictionary
        val entries = CkdtDictionaryReader.readEntries(bytes)
        for ((i, row) in rows.sortedBy { it.second }.withIndex()) {
            assertEquals(row.first, dict.word(i))
            assertEquals(CkdtDictionaryReader.Entry(row.first, row.second), entries[i])
            assertEquals(maxOf(1, 255 - row.second), dict.frequencies!![i].toInt() and 255)
        }
        assertEquals(0, CkdtDictionaryReader.read(fixture(emptyList()), "pl").size)
        assertTrue(runCatching { CkdtDictionaryReader.read(bytes.copyOf(bytes.size - 1), "pl") }.isFailure)
    }

    @Test fun deferredIndexKeepsFirstSpellingAndReflectsOverlayChanges() {
        val base = CkdtDictionaryReader.read(fixture(listOf("Łódź" to 0, "łódź" to 2, "kot" to 3)), "pl")
        val initial = displayOrdinals(base)
        assertFalse(initial.isInitialized())
        assertEquals(0, initial.value["łódź"])
        val merged = GeometricUserWordMerge.merge(base, listOf("dom" to 10), setOf("kot"), "pl", 2L)
        val updated = displayOrdinals(merged)
        assertEquals(0, updated.value["dom"])
        assertEquals(1, updated.value["łódź"])
        assertNull(updated.value["kot"])
        assertEquals(2, initial.value["kot"])
        assertTrue(displayOrdinals(CkdtDictionaryReader.read(fixture(emptyList()), "en")).isInitialized())
    }
}
