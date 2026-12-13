package tribixbite.cleverkeys.swipe.geometric

import java.util.Locale

/**
 * One immutable dictionary generation, confined to GeometricEngineAdapter's worker.
 * Polish has no bundled contraction aliases. Only a user joiner or an actual
 * non-paired mapping needs this reverse index. First spelling wins as before.
 */
internal fun displayOrdinals(dictionary: GeometricDictionary): Lazy<Map<String, Int>> {
    val index = lazy(LazyThreadSafetyMode.NONE) {
        val result = HashMap<String, Int>(dictionary.size * 2)
        for (i in 0 until dictionary.size) {
            val key = dictionary.word(i).lowercase(Locale.ROOT)
            if (!result.containsKey(key)) result[key] = i
        }
        result
    }
    // Preserve prewarming for languages with contraction mappings.
    if (dictionary.language != "pl") index.value
    return index
}
