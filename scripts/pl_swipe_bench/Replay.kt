import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import tribixbite.cleverkeys.swipe.OnnxCtcEmissionModel
import tribixbite.cleverkeys.swipe.ctc.*
import tribixbite.cleverkeys.swipe.geometric.*
import java.io.File
import java.util.zip.ZipFile

fun main(args: Array<String>) {
    if (args[0] == "extract") {
        ZipFile(args[1]).use { z ->
            val rows = CkdtDictionaryReader.readEntries(z.getInputStream(z.getEntry("dictionary.bin")))
            require(rows.size == 205550)
            for ((word, rank) in rows) println("$word\t${CtcCkdtLexicon.freqForRank(rank).toInt()}")
        }
        return
    }
    val keys = File(args[1]).readLines().drop(1).mapIndexed { i, line ->
        val p = line.split('\t')
        SwipeKey(i, p[0], p[1].toFloat(), p[2].toFloat(), 2*p[3].toFloat(),
            2*p[4].toFloat(), (p[2].toFloat()*3).toInt(), (p[1].toFloat()*10).toInt(), true)
    }
    val freq = linkedMapOf<String, Double>()
    File(args[2]).forEachLine { freq[it.substringBefore('\t')] = it.substringAfter('\t').toDouble() }
    require(freq.size == 205550)
    val decode: (List<TracePoint>) -> List<String>
    if (args[0] == "geo") {
        val engine = GeometricSwipeEngine()
        val dict = ArrayBackedDictionary("pl", 1L, freq.keys.toTypedArray())
        val layout = LayoutGeometry(keys, keys.associate { it.label.single().code to intArrayOf(it.id) },
            mapOf('ł'.code to keys.single { it.label == "l" }.id), 2.5f, 0.1f)
        System.err.println("geo typeable=" + engine.warmUp(layout, dict).typeableWordCount)
        decode = { engine.decode(GeometricSwipeRequest(it, 1000f, 400f, layout, dict)).words }
    } else {
        require(args[0] == "ctc")
        val report = CtcImportedPackSupport.evaluate("pl", freq.keys.toList())
        System.err.println(report)
        require(report.eligible)
        CtcImportedPackSupport.installResolver { it == "pl" }
        check(CtcScoringParams.presetFor("pl").lambda == 2.0)
        val env = OrtEnvironment.getEnvironment()
        val session = OrtSession.SessionOptions().use {
            it.setIntraOpNumThreads(1)
            env.createSession("src/main/assets/models/ctc_swipe_encoder.onnx", it)
        }
        val layout = CtcLayout.of(keys.map { it.label.single() }, keys.map { it.cx }, keys.map { it.cy })
        val p = CtcScriptProjection.projectLexicon(freq, CtcAzProjection::project, true)
        System.err.println("ctc paths=${p.freqs.size} skipped=${p.untypeable} collisions=${p.collisions}")
        val trie = CtcLexiconTrie.loadFromFrequencyMap(layout.alphabet, p.freqs)
        val engine = CtcSwipeDecoder(OnnxCtcEmissionModel(env, session), layout, trie,
            CtcScoringParams.presetFor("pl", 100, 8))
        val rescue = CtcFuzzyRescue.fromFrequencies(p.freqs, layout.alphabet.toSet())
        decode = { pts ->
            val r = engine.decodeDetailed(DoubleArray(pts.size) { pts[it].x / 1000.0 },
                DoubleArray(pts.size) { pts[it].y / 400.0 }, DoubleArray(pts.size) { pts[it].tMillis.toDouble() })
            val paths = r.candidates.map { it.word }.toMutableList()
            if (paths.size < 8) paths.addAll(rescue.find(r.greedy, paths.toSet()).take(8 - paths.size))
            paths.map { p.display[it] ?: it }
        }
    }
    File(args[3]).forEachLine { line ->
        val fields = line.split(' ')
        val points = fields.drop(1).chunked(3).map {
            TracePoint(it[0].toFloat(), it[1].toFloat(), it[2].toLong())
        }
        val start = System.nanoTime()
        val result = decode(points)
        println(fields[0] + "\t" + (System.nanoTime() - start) + "\t" + result.take(3).joinToString(" "))
    }
}
