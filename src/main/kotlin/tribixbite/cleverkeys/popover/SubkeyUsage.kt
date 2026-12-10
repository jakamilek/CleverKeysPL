package tribixbite.cleverkeys.popover

import android.content.Context
import java.math.BigInteger
import java.security.MessageDigest
import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.persist.SharedPrefsLearnedStorage

internal object SubkeyUsage {
    @Volatile private var instance: SubkeyScores? = null

    fun store(context: Context): SubkeyScores = instance ?: synchronized(this) {
        instance ?: SubkeyScores(SharedPrefsLearnedStorage(
            context.applicationContext.getSharedPreferences("subkey_scores_v1", Context.MODE_PRIVATE)
        )).also { instance = it }
    }

    // Length-prefix the layout name so different layouts and keys cannot alias each other.
    fun keyId(layout: String?, key: KeyValue): String =
        fingerprint("${layout.orEmpty().length}:${layout.orEmpty()}$key")

    fun variantId(slot: PopoverSlot): String = when (slot) {
        is PopoverSlot.Default -> fingerprint("key:${slot.value}")
        is PopoverSlot.Custom -> fingerprint("custom:${slot.mapping.actionType.name}:${slot.mapping.actionValue}")
        is PopoverSlot.Empty -> ""
    }

    private fun fingerprint(value: String): String =
        BigInteger(1, MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))).toString(16)
}
