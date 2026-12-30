package tribixbite.cleverkeys

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.res.AssetManager
import android.util.Log
import java.io.DataInputStream
import java.nio.LongBuffer
import java.nio.channels.FileChannel

/** Exact BPE on the exported lower-case alphabet. Compact arrays rather than
 * hundreds of thousands of boxed map entries in the private review service. */
internal class PolishBpe(input: DataInputStream) {
    private val bos = input.readInt()
    private val eos = input.readInt()
    private val chars = HashMap<Char,Int>()
    private val pairs: LongArray
    private val merged: IntArray
    init {
        repeat(input.readInt().also { require(it in 1..64) }) { chars[input.readChar()] = input.readInt() }
        val count = input.readInt()
        require(count in 1 until (1 shl 20))
        merged = IntArray(count)
        pairs = LongArray(count) { rank ->
            val key = pair(input.readInt(),input.readInt())
            merged[rank] = input.readInt()
            key or rank.toLong()
        }
        pairs.sort()
    }

    // 20 bits per symbol and 20 for the merge priority.
    private fun pair(a: Int,b: Int) = (a.toLong() shl 40) or (b.toLong() shl 20)
    private fun rank(a: Int,b: Int): Int {
        val key = pair(a,b)
        val index = pairs.binarySearch(key).let { if (it < 0) it.inv() else it }
        if (index >= pairs.size) return Int.MAX_VALUE
        val delta = pairs[index] - key
        return if (delta < merged.size) delta.toInt() else Int.MAX_VALUE
    }

    fun encode(words: List<String>, positions: IntArray): LongArray? {
        val ids = LongArray(64)
        ids[0] = bos.toLong()
        var used = 1
        for ((i,word) in words.withIndex()) {
            if (word.length !in 1..48) return null
            val v = IntArray(word.length+1) { chars[if (it == 0) '▁' else word[it-1]] ?: return null }
            var n = v.size
            while (n > 1) {
                var best = Int.MAX_VALUE
                var at = -1
                for (j in 1 until n) {
                    val r = rank(v[j-1],v[j])
                    if (r < best) { best = r; at = j }
                }
                if (at < 0) break
                v[at-1] = merged[best]
                v.copyInto(v,at,at+1,n)
                n--
            }
            if (used+n >= ids.size) return null
            positions[i] = used
            for (j in 0 until n) ids[used++] = v[j].toLong()
        }
        ids[used++] = eos.toLong()
        return ids.copyOf(used)
    }
}

/** Private worker only. The session is shared for the lifetime of :pl_spell.
 * No document, token sequence or previous inference is retained. */
internal class DewpointComma(assets: AssetManager) {
    private val bpe = DataInputStream(assets.open("pl_spell/bpe66.bin").buffered()).use { PolishBpe(it) }
    private val env = OrtEnvironment.getEnvironment()
    private val mapped = assets.openFd("pl_spell/comma66.ck58").use { fd ->
        fd.createInputStream().use { it.channel.map(FileChannel.MapMode.READ_ONLY,fd.startOffset,fd.length) }
    }
    private val session = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(2)
        it.setInterOpNumThreads(1)
        env.createSession(mapped,it)
    }

    private fun probabilities(words: List<String>): FloatArray? {
        val pos = IntArray(words.size)
        val ids = bpe.encode(words,pos) ?: return null
        OnnxTensor.createTensor(env,LongBuffer.wrap(ids),longArrayOf(ids.size.toLong())).use { tensor ->
            session.run(mapOf("ids" to tensor)).use { result ->
                val data = (result[0] as OnnxTensor).floatBuffer
                return FloatArray(words.size) { data.get(pos[it]*5+1) }
            }
        }
    }

    init {
        try {
            // Fixed public fixture guards against mismatched assets and native operator failures.
            val p = requireNotNull(probabilities(listOf("nie","wiem","kiedy","wracasz")))
            require(p[1] > .5f && p[0] < .25f)
            Log.i("CleverKeysPL","Dewpoint INT8 ready")
        } catch (failure: Throwable) {
            session.close()
            throw failure
        }
    }

    fun suggest(text: String, offset: Int, matches: List<MatchResult>, marks: MutableList<ReviewEdit>): Boolean {
        val words = matches.map { it.value.lowercase() }
        val p = probabilities(words) ?: return false
        for (i in 1 until words.size) {
            val left = matches[i-1].range.last+1
            if (matches[i].range.first != left+1 || text[left] != ' ' || words[i] == "ze" ||
                PolishKeys.boundary(words,i) == false || ReviewV5.letterName(words,i) || marks.any { it.start == offset+left }) continue
            val complete = i < words.lastIndex || matches[i].range.last < text.lastIndex
            candidate(offset+left,p[i-1],complete)?.let(marks::add)
        }
        return true
    }

    companion object {
        private val word = Regex("[a-zA-ZąćęłńóśźżĄĆĘŁŃÓŚŹŻ]+")
        private val prose = Regex("""[a-zA-ZąćęłńóśźżĄĆĘŁŃÓŚŹŻ]+(?:,? [a-zA-ZąćęłńóśźżĄĆĘŁŃÓŚŹŻ]+){2,31}[.?!]?""")
        fun eligible(text: String): List<MatchResult>? {
            if (text.length > 512 || !prose.matches(text.trim())) return null
            return word.findAll(text).toList()
        }

        fun candidate(at: Int, score: Float, complete: Boolean): ReviewEdit? {
            if (!score.isFinite() || score < .65f) return null
            return ReviewEdit(at,"",",",ReviewKind.COMMA,previewOnly = !complete || score < .90f)
        }
    }
}
