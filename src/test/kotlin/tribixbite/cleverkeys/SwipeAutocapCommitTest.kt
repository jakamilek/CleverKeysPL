package tribixbite.cleverkeys

import tribixbite.cleverkeys.swipe.geometric.ArrayBackedDictionary
import tribixbite.cleverkeys.swipe.geometric.SwipeKey
import tribixbite.cleverkeys.swipe.geometric.TracePoint
import tribixbite.cleverkeys.swipe.geometric.TemplateCache
import tribixbite.cleverkeys.swipe.geometric.GeometricEngineConfig
import tribixbite.cleverkeys.swipe.geometric.LayoutGeometry
import tribixbite.cleverkeys.swipe.geometric.LayoutProjection
import tribixbite.cleverkeys.swipe.shortPolishHint
import tribixbite.cleverkeys.swipe.PolishSpelling
import android.os.Handler
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import tribixbite.cleverkeys.ai.HerbertLiveRuntime
import tribixbite.cleverkeys.ai.HerbertContextWindow
import tribixbite.cleverkeys.ai.HerbertFormGroup
import tribixbite.cleverkeys.langpack.*
import io.mockk.*
import android.content.res.Resources
import android.text.InputType
import android.text.TextUtils
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd

/**
 * Proper-noun casing on swipe (device-confirmed gap): a swiped "bowie" committed lowercase
 * even at a sentence start.
 *
 * Tap typing is capitalized there because [Autocapitalisation] latches the SHIFT fake pointer
 * and each tapped key is shifted. The swipe path instead snapshots the shift latch at swipe
 * START (Pointers.onTouchDown → recognizer) — a snapshot that goes stale whenever autocap's
 * delayed (50ms) latch, a suggestion-commit the autocap cursor tracker never saw, or a
 * selection-update race un-latches shift around the gesture. The fix applies the SAME decision
 * the tap path's Autocapitalisation uses, but at COMMIT time: when neither shift nor caps lock
 * was latched, `Autocapitalisation.shouldCapitalizeAtCursor` (autocap setting + the field's
 * CAP flags + `getCursorCapsMode`) decides whether the swiped slate is capitalized.
 *
 * Deliberately NOT proper-noun dictionary casing — that is a different feature; this only
 * mirrors what tap typing would have produced at the same cursor.
 *
 * Harness: mock tier, Objenesis-allocated SuggestionHandler with only the fields the swipe
 * path reads seeded — same pattern as [SuggestionTapAddAndIWordTest].
 */
class SwipeAutocapCommitTest {

    private val objenesis = ObjenesisStd()

    private lateinit var contextTracker: PredictionContextTracker
    private lateinit var coordinator: PredictionCoordinator
    private lateinit var dictionary: DictionaryManager
    private lateinit var predictor: WordPredictor
    private lateinit var bar: SuggestionBar
    private lateinit var ic: InputConnection
    private lateinit var resources: Resources
    private lateinit var config: Config
    private lateinit var inputCoordinator: InputCoordinator

    /** The words the handler last pushed to the bar; getTopSuggestion answers from it. */
    private var barWords: List<String> = emptyList()
    private var barMetas: List<SuggestionMeta> = emptyList()
    private var barScores: List<Int> = emptyList()

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        mockkObject(Config.Companion)
        config = mockk(relaxed = true)
        config.autocapitalisation = true
        config.auto_space_after_suggestion = true
        every { Config.globalConfig() } returns config

        dictionary = mockk(relaxed = true)
        every { dictionary.getLanguageIntelligenceProvider(any()) } returns null
        predictor = mockk(relaxed = true)
        every { predictor.applyUserWordCaseToList(any()) } answers { firstArg() }
        coordinator = mockk(relaxed = true)
        every { coordinator.getDictionaryManager() } returns dictionary
        every { coordinator.getWordPredictor() } returns predictor

        contextTracker = mockk(relaxed = true)
        every { contextTracker.getLastCommitSource() } returns PredictionSource.UNKNOWN
        every { contextTracker.getLastAutoInsertedWord() } returns null
        every { contextTracker.wasLastInputSwipe() } returns true
        every { contextTracker.getCurrentWordLength() } returns 0
        every { contextTracker.getCurrentWord() } returns ""
        every { contextTracker.shouldSyncForInputType(any()) } returns true

        barWords = emptyList()
        bar = mockk(relaxed = true)
        barMetas = emptyList()
        barScores = emptyList()
        every { bar.getMetaForSuggestion(any()) } answers {
            barMetas.getOrNull(barWords.indexOf(firstArg<String>()))
        }
        every { bar.setSuggestionsWithScores(any(), any(), any()) } answers {
            barWords = firstArg<List<String>>().toList()
            barScores = secondArg<List<Int>>().toList()
            barMetas = thirdArg<List<SuggestionMeta>>().toList()
        }
        every { bar.getTopSuggestion() } answers { barWords.firstOrNull() }

        inputCoordinator = mockk(relaxed = true)
        every { inputCoordinator.getCurrentSwipeData() } returns null

        ic = mockk(relaxed = true)
        every { ic.getTextBeforeCursor(any(), any()) } returns ""
        every { ic.getTextAfterCursor(any(), any()) } returns ""
        resources = mockk(relaxed = true)
    }

    @After
    fun teardown() = unmockkAll()

    // ------------------------------------------------------------------ fixtures

    private fun handler(): SuggestionHandler {
        val handler = objenesis.newInstance(SuggestionHandler::class.java)
        handler.setField("contextTracker", contextTracker)
        handler.setField("predictionCoordinator", coordinator)
        handler.setField("suggestionBar", bar)
        handler.setField("config", config)
        handler.setField("contractionManager", mockk<ContractionManager>(relaxed = true))
        handler.setField("keyeventhandler", mockk<KeyEventHandler>(relaxed = true))
        handler.setField("predictionTasks", mockk<PredictionTaskRunner>(relaxed = true))
        return handler
    }

    /** A sentence-capitalizing text field (what a notes/message body declares). */
    @Test fun earlyEmptyPolishFieldRecoversShiftOnlyUntilUserActs() {
        val scheduled = slot<Runnable>()
        val scheduler = mockk<Handler>(relaxed = true)
        every { scheduler.postDelayed(capture(scheduled),any<Long>()) } returns true
        every { ic.getSelectedText(0) } returns null
        every { ic.getCursorCapsMode(any()) } returns 0
        val updates = mutableListOf<Boolean>()
        val auto = Autocapitalisation(scheduler) { enable, _ -> updates.add(enable) }
        auto.polishProse = { true }
        for (info in listOf(capSentencesField(),noCapsField())) {
            auto.started(info,ic)
            check(updates.last() && auto.emptyPolishStart())
            val late = scheduled.captured
            auto.chooseShift(false)
            updates.clear()
            late.run()
            check(updates.isEmpty() && !auto.emptyPolishStart())
            every { ic.getTextAfterCursor(any(),any()) } returns "tekst"
            auto.started(info,ic)
            check(!auto.emptyPolishStart())
            every { ic.getTextAfterCursor(any(),any()) } returns ""
            scheduled.captured.run()
            check(updates.last())
            updates.clear()
        }
        auto.started(noCapsField().apply { imeOptions = EditorInfo.IME_ACTION_SEARCH },ic)
        check(!auto.emptyPolishStart())
        config.autocapitalisation = false
        auto.started(noCapsField(),ic)
        check(!auto.emptyPolishStart())
    }

    @Test fun earlierCommaPreservesSwipeChoiceThroughDelayedSyncAndReplacement() {
        var buffer = "Nie wiem z kim rozmawiasz "
        val (h,info) = liveFixture(contextText = buffer)
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        every { ic.getSelectedText(any()) } returns null
        every { ic.getExtractedText(any(),any()) } returns null
        every { ic.getTextBeforeCursor(any(),any()) } answers { buffer.takeLast(firstArg<Int>()) }
        every { ic.commitText(any(),any()) } answers { buffer += firstArg<CharSequence>().toString(); true }
        every { ic.deleteSurroundingText(any(),0) } answers { buffer = buffer.dropLast(firstArg<Int>()); true }
        every { contextTracker.getLastCommitSource() } returns PredictionSource.SWIPE
        every { contextTracker.getLastAutoInsertedWord() } returns "rozmawiasz"
        every { contextTracker.wasLastInputSwipe() } returns false
        val old = ReviewText(buffer,buffer.length,buffer.length)
        buffer = "Nie wiem, z kim rozmawiasz "
        h.reviewApplied(ic,old,ReviewText(buffer,buffer.length,buffer.length))
        syncAfterSwipe(h,info,buffer.length)
        verify(exactly = 0) { bar.clearSuggestions() }
        verify(exactly = 0) { contextTracker.clearAll() }
        h.onSuggestionSelected("rozmawiam",ic,info,resources,isManualSelection = true)
        check(buffer == "Nie wiem, z kim rozmawiam ") { buffer }
    }

    @Test fun straightEndpointsAndSkippedInteriorLettersUseActualPolishKeys() {
        val keys = ArrayList<SwipeKey>()
        listOf("qwertyuiop","asdfghjkl","zxcvbnm").forEachIndexed { row, labels ->
            labels.forEachIndexed { col, ch ->
                keys.add(SwipeKey(keys.size,ch.toString(),(col+0.5f+row*0.5f)/10f,
                    (row+0.5f)/4f,0.1f,0.25f,row,col,true))
            }
        }
        fun trace(path: String) = path.mapIndexed { i,ch ->
            val key = keys.single { it.label.single() == ch }
            TracePoint(key.cx*1000f,key.cy*400f,i*25L)
        }
        val dictionary = ArrayBackedDictionary("pl",1L,arrayOf("na","ma","ja","pytanie","panie",
            "pytania","psa","panią","pisanie","pisania","ba","podanie","podania","NBA","NSA",
            "mą","panien","panienko"))
        fun pair(path: String) = tribixbite.cleverkeys.swipe.directPolishPair(trace(path),1000f,400f,keys,dictionary)
        check(pair("nva") == "na")
        check(pair("mva") == "ma")
        check(pair("npa") == null)
        val short = listOf("PSA","NSA","ma","NBA","ba","ja","mą")
        fun anchored(path: List<TracePoint>, down: Char, choices: List<String> = short) =
            tribixbite.cleverkeys.swipe.directPolishPair(path,1000f,400f,keys,dictionary,down,choices)
        val arc = trace("nva").toMutableList()
        arc[1] = TracePoint(420f,290f,25L)
        check(anchored(arc,'n') == "na")
        check(anchored(arc,'n',listOf("ma","ba","PSA")) == null)
        check(anchored(arc,'m') == null)
        arc[2] = TracePoint(164f,150f,50L)
        check(anchored(arc,'n') == "na")
        check(anchored(trace("mva"),'m') == "ma")
        check(anchored(trace("npa"),'n') == null)
        check(anchored(trace("navna"),'n') == null)
        val index = checkNotNull(PolishSpelling.build(dictionary,keys))
        val rivals = listOf("panie","panien","panienko")
        check(index.suggest(trace("pisanie"),1000f,400f,rivals,emptySet()) == "pisanie")
        val deep = listOf("panien","panie","panienko","pytanie","podanie","pisania","pisanie")
        check(index.suggest(trace("pisanie"),1000f,400f,deep,emptySet()) == "pisanie")
        check(index.suggest(trace("pisania"),1000f,400f,deep,emptySet()) == "pisania")
        val third = listOf("panien","panienko","panie") + deep.drop(3)
        check(index.suggest(trace("pisanie"),1000f,400f,third,emptySet()) == "pisanie")
        check(index.suggest(trace("pisania"),1000f,400f,third,emptySet()) == "pisania")
        check(index.suggest(trace("pisania"),1000f,400f,listOf("panią","panie","pisania"),emptySet()) == null)
        check(index.suggest(trace("pisanie"),1000f,400f,rivals,setOf("pisanie")) == null)
        check(index.suggest(trace("pisanie"),1000f,400f,listOf("pisanie","panie"),emptySet()) == null)
        for ((short,path) in listOf("panie" to "pisanie", "panią" to "pisania",
                "panie" to "podanie", "panią" to "podania")) {
            val words = listOf(short,"panien","panienko")
            val slate = PredictionResult(words,listOf(400,200,100))
            val pair = setOf("pisani"+path.last(),"podani"+path.last())
            fun resolve(blocked: Set<String>, hybrid: Boolean = true) =
                index.resolve(trace(path),1000f,400f,slate,blocked,hybrid)
            val both = resolve(emptySet())
            check(both.words == words && both.scores == slate.scores)
            check(both.polishCrossings.toSet() == pair) { "$path $both" }
            check(resolve(emptySet(),false).polishCrossings.isEmpty())
            check(resolve(setOf(path)).polishCrossings.isEmpty())
        }
        val starts = checkNotNull(PolishSpelling.build(
            ArrayBackedDictionary("pl",1L,arrayOf("rękę","tekę","teką")),keys))
        val rare = PredictionResult(listOf("tekę","teką"),listOf(500,100))
        val other = starts.resolve(trace("reke"),1000f,400f,rare,emptySet(),true)
        check(other.words == rare.words && other.shortPolishHint == "rękę") { other.toString() }
        check(starts.resolve(trace("reke"),1000f,400f,rare,setOf("reke"),true).shortPolishHint != "rękę")
        check(starts.resolve(trace("teke"),1000f,400f,rare,emptySet(),true).shortPolishHint != "rękę")
    }

    @Test fun polishStrokeLProjectsAtAllPositionsUnlessLayoutSpecifiesAnotherKey() {
        val keys = ArrayList<SwipeKey>()
        listOf("qwertyuiop","asdfghjkl","zxcvbnm").forEachIndexed { row, labels ->
            labels.forEachIndexed { col, ch ->
                keys.add(SwipeKey(keys.size,ch.toString(),(col+0.5f+row*0.5f)/10f,
                    (row+0.5f)/4f,0.1f,0.25f,row,col,true))
            }
        }
        val chars = keys.indices.associateBy({keys[it].label.single().code},{intArrayOf(it)})
        val id = chars.getValue('l'.code).single()
        val alternate = chars.getValue('k'.code).single()
        val layout = LayoutGeometry(keys,chars,emptyMap(),2.5f,0.1f)
        val words = arrayOf("podał","pisał","padał","Łódź","mały","podać")
        val cache = TemplateCache(GeometricEngineConfig())
        val pl = ArrayBackedDictionary("pl",1L,words)
        val base = cache.getOrBuild(layout,pl)
        check(base.index.typeableCount == words.size)
        check((0..2).all { base.index.lastKeyOf(it) == id })
        check(base.index.firstKeyOf(3) == id)
        check(words.indices.all { base.template(it) != null })
        check(LayoutProjection.projectEntry(pl,4,layout)!!.contentEquals(
            LayoutProjection.project("maly",layout)!!))
        check(LayoutProjection.project("podał",layout) == null)
        val en = cache.getOrBuild(layout,ArrayBackedDictionary("en",1L,words))
        check(en.template(0) == null && en.template(5) != null)
        val alias = LayoutGeometry(keys,chars,mapOf('ł'.code to alternate),2.5f,0.1f)
        check(cache.getOrBuild(alias,pl).index.lastKeyOf(0) == alternate)
        val own = LayoutGeometry(keys,chars+('ł'.code to intArrayOf(alternate)),emptyMap(),2.5f,0.1f)
        check(LayoutProjection.projectEntry(pl,0,own)!!.last() == alternate)
        val missing = LayoutGeometry(keys,chars-'l'.code,emptyMap(),2.5f,0.1f)
        check(LayoutProjection.projectEntry(pl,0,missing) == null)
    }

    @Test fun neighbouringDiagonalNeedsTimingEvidenceAtBothInteriorKeys() {
        val keys = ArrayList<SwipeKey>()
        listOf("qwertyuiop","asdfghjkl","zxcvbnm").forEachIndexed { row, labels ->
            labels.forEachIndexed { col, ch ->
                keys.add(SwipeKey(keys.size,ch.toString(),(col+0.5f+row*0.5f)/10f,
                    (row+0.5f)/4f,0.1f,0.25f,row,col,true))
            }
        }
        val dictionary = ArrayBackedDictionary("pl",1L,arrayOf("pisał","podał","pisać","podać",
            "pisała","podała","padać","polać","podal","pisali","podali"))
        val index = checkNotNull(PolishSpelling.build(dictionary,keys))
        fun trace(path: String, pauses: Set<Int>, timed: Boolean): List<TracePoint> {
            val result = ArrayList<TracePoint>()
            var tick = 100L
            val centers = path.map { letter -> keys.single { it.label.single() == letter } }
            fun add(u: Float,v: Float) {
                result.add(TracePoint(1000f*u,400f*v,if (timed) tick else 0L))
            }
            add(centers[0].cx,centers[0].cy)
            for (i in 1 until centers.size) {
                val a = centers[i-1]
                val b = centers[i]
                val steps = kotlin.math.ceil(kotlin.math.hypot((b.cx-a.cx)*10f,(b.cy-a.cy)*4f)*4f).toInt()
                for (j in 1..steps) {
                    tick += 8
                    add(a.cx+(b.cx-a.cx)*j/steps,a.cy+(b.cy-a.cy)*j/steps)
                }
                if (i in pauses) {
                    tick += 45
                    add(b.cx,b.cy)
                }
            }
            return result
        }
        for ((path,first,desired) in listOf(Triple("podal","pisał","podał"),
                Triple("pisal","podał","pisał"),Triple("podac","pisać","podać"),
                Triple("pisac","podać","pisać"),Triple("podala","pisała","podała"),
                Triple("pisali","podali","pisali"))) {
            val slate = PredictionResult(listOf(first,"padać","polać",desired),listOf(500,333,167,0))
            fun pick(pauses: Set<Int>, timed: Boolean = true, blocked: Set<String> = emptySet(),
                     hybrid: Boolean = true, source: PredictionResult = slate) =
                index.resolve(trace(path,pauses,timed),1000f,400f,source,blocked,hybrid)
            val both = setOf(1,2)
            val moved = pick(both)
            check(moved.words.take(2) == listOf(desired,first)) { "$path $moved" }
            check(moved.shortPolishHint == first && moved.scores.size == moved.words.size)
            check(pick(both,source=moved.copy(shortPolishHint=null)).words == moved.words)
            for (pause in listOf(emptySet(),setOf(1),setOf(2))) {
                val unchanged = pick(pause)
                check(unchanged.words == slate.words && unchanged.shortPolishHint == desired) { "$path $unchanged" }
            }
            check(pick(both,timed=false).words == slate.words)
            check(pick(both,hybrid=false).words == slate.words)
            check(pick(both,blocked=setOf(path)).words == slate.words)
            val absent = slate.copy(words=slate.words.take(3),scores=slate.scores.take(3))
            check(pick(both,source=absent).words == absent.words)
        }
    }

    @Test fun hybridLocalMarksUseTheCorrectPassAndRequireIndependentEvidence() {
        val keys = ArrayList<SwipeKey>()
        listOf("qwertyuiop","asdfghjkl","zxcvbnm").forEachIndexed { row, labels ->
            labels.forEachIndexed { col, ch ->
                keys.add(SwipeKey(keys.size,ch.toString(),(col+0.5f+row*0.5f)/10f,
                    (row+0.5f)/4f,0.1f,0.25f,row,col,true))
            }
        }
        val index = checkNotNull(PolishSpelling.build(ArrayBackedDictionary("pl",1L,
            arrayOf("panie","pisanie","podanie","pisał","podał","pisać","podać","kota","kora",
                "listy","lisy","podania","pisania","panią","panien","panienko")),keys))
        fun trace(path: String, marks: Set<Int>, style: String, radius: Float = 0.26f,
                  shift: Float = 0f): List<TracePoint> {
            val result = ArrayList<TracePoint>()
            val centers = path.map { c -> keys.single { it.label.single() == c } }
            fun point(u: Float, v: Float) {
                result.add(TracePoint((u+shift)*100f,(v-shift)*100f,0L))
            }
            for ((i,k) in centers.withIndex()) {
                val u = k.cx*10
                val v = k.cy*4
                if (i !in marks) point(u,v)
                else if (style == "turn") {
                    point(u+0.35f,v)
                    point(u,v+0.38f)
                    point(u-0.35f,v)
                } else {
                    for (t in 0..8) {
                        val angle = t*Math.PI/4 * (if (style == "reverse") -1 else 1)
                        point(u+radius*kotlin.math.cos(angle).toFloat(),v+radius*kotlin.math.sin(angle).toFloat())
                    }
                }
            }
            return result
        }
        fun pick(points: List<TracePoint>, words: List<String>, hybrid: Boolean = true,
                 protectedKeys: Set<String> = emptySet()) =
            index.resolve(points,1000f,400f,PredictionResult(words,words.indices.map { 360-it*50 }),protectedKeys,hybrid)
        val both = setOf(1,2)
        for ((path,leader,desired) in listOf(
                Triple("pisanie","panie","pisanie"), Triple("podanie","panie","podanie"),
                Triple("pisania","panią","pisania"), Triple("podania","panią","podania"),
                Triple("pisal","podał","pisał"), Triple("podal","pisał","podał"),
                Triple("pisac","podać","pisać"), Triple("podac","pisać","podać"))) {
            val words = listOf(leader,desired)
            for (style in listOf("loop","reverse","turn")) {
                val stroke = trace(path,both,style)
                val result = pick(stroke,words)
                check(result.words == words.reversed() && result.shortPolishHint == leader) { "$path $style $result" }
                check(result.scores.size == 2 && result.scores.first() > result.scores.last())
                check(pick(stroke,words.reversed()).words == words.reversed())
                check(pick(stroke,words,hybrid=false).words == words)
                check(pick(stroke,words,protectedKeys=setOf(path)).words == words)
            }
            for (j in listOf(emptySet(),setOf(1),setOf(2)))
                check(pick(trace(path,j,"loop"),words).words == words) { "$path $j" }
            check(pick(trace(path,both,"loop",0.03f),words).words == words)
            check(pick(trace(path,both,"loop",0.22f,0.06f),words).words.first() == desired)
        }
        val slate = listOf("panie","panien","panienko")
        val missing = pick(trace("podanie",both,"loop"),slate)
        check(missing.words == slate && missing.polishCrossings == listOf("podanie","pisanie")) { missing.toString() }
        val single = trace("kota",setOf(2),"loop")
        check(pick(single,listOf("kora","kota")).words.first() == "kota")
        check(pick(single,listOf("kora","kota","kotta")).words.first() == "kora")
        check(pick(trace("listy",setOf(3),"reverse"),listOf("lisy","listy")).words.first() == "listy")
        // Simulate the recognizer's trailing three-point average with
        // normal MOVE spacing and check the independent pre-average path.
        for (style in listOf("turn","loop")) for (desired in listOf("pisanie","podanie")) {
            val leader = if (desired == "pisanie") "podanie" else "pisanie"
            val route = trace(desired,both,style)
            val samples = arrayListOf(route.first())
            for ((p,q) in route.zipWithNext()) {
                val n = kotlin.math.ceil(kotlin.math.hypot(q.x-p.x,q.y-p.y)/35f).toInt().coerceAtLeast(1)
                for (i in 1..n) samples.add(TracePoint(p.x+(q.x-p.x)*i/n,p.y+(q.y-p.y)*i/n,0L))
            }
            val smooth = samples.mapIndexed { i,p ->
                if (i < 2) p else TracePoint((p.x+samples[i-1].x+samples[i-2].x)/3f,
                    (p.y+samples[i-1].y+samples[i-2].y)/3f,0L)
            }
            val raw = FloatArray(2*samples.size) { i ->
                if (i%2 == 0) samples[i/2].x else samples[i/2].y-8f
            }
            val slate = PredictionResult(listOf(leader,desired,"panie"),listOf(500,350,150))
            val marked = index.resolve(smooth,1000f,400f,slate,emptySet(),true,raw,8f)
            check(marked.words.first() == desired) { "$style $desired $marked" }
            check(index.resolve(smooth,1000f,400f,slate,emptySet(),false,raw,8f).words == slate.words)
        }
        val inputs = listOf(trace("pisanie",both,"loop"),trace("podanie",both,"turn"),trace("panie",emptySet(),""))
        val choices = listOf("panie","pisanie","podanie")
        repeat(120) { pick(inputs[it%3],choices) }
        val samples = LongArray(600) { i ->
            val start = System.nanoTime()
            val result = pick(inputs[i%3],choices)
            val elapsed = System.nanoTime()-start
            check(result.words.first() == listOf("pisanie","podanie","panie")[i%3]) { "$i $result" }
            elapsed
        }
        samples.sort()
        println("CK613 resolve synthetic n=600 medianNs=${samples[300]} p95Ns=${samples[570]}")
        // The worker may extract additional information on the same input.
        // Compare the entire result, including scores, strip hints and crossings.
        val measuredSlate = PredictionResult(choices,listOf(450,330,220))
        fun observe(points: List<TracePoint>, hybrid: Boolean): Map<String,MotionReading> {
            val off = index.resolve(points,1000f,400f,measuredSlate,emptySet(),hybrid)
            val capture = MotionCapture()
            val on = index.resolve(points,1000f,400f,measuredSlate,emptySet(),hybrid,observe=capture)
            check(on == off) { "$on vs $off" }
            return capture.finish(on.words,on.shortPolishHint,on.polishCrossings)
        }
        for (engine in listOf(true,false)) {
            val loops = observe(inputs[0],engine).getValue("pisanie")
            check(loops.channels[2].size == 2 && loops.channels[2].all { it.train && it.u in 0.4f..0.7f })
            check(loops.channels[3].isEmpty())
            val timed = inputs[1].mapIndexed { i,p -> TracePoint(p.x,p.y,100L+i*25L) }
            val turns = observe(timed,engine).getValue("podanie")
            check(turns.channels[0].size == 5 && turns.channels[1].isNotEmpty())
            check(turns.channels[2].isEmpty() && turns.channels[3].isNotEmpty())
            check(observe(inputs[1],engine).getValue("podanie").channels[3].isEmpty())
            check(observe(inputs[2],engine).isEmpty())
        }
        val payload = observe(inputs[0],true)
        val start = keys.single { it.label == "p" }
        val end = keys.single { it.label == "e" }
        val endpoints = GestureEndpoints(keys,start.cx,start.cy,end.cx,end.cy,0,payload)
        val profile = GestureProfile()
        val legacy = profile.encode()
        repeat(10) {
            val trial = checkNotNull(GestureTrial.create(endpoints,"panie",choices,profile))
            check(trial.choose("pisanie"))
            trial.settle(profile,GestureLabel.TAP)
        }
        check(profile.encode() == legacy && profile.motion.gestures == 10)
        check(profile.motion.stats()[2].matched > 0) { profile.motion.stats().toString() }
        val bench = LongArray(400) { i ->
            val points = inputs[i%2]
            val begin = System.nanoTime()
            val capture = MotionCapture()
            val on = index.resolve(points,1000f,400f,measuredSlate,emptySet(),true,observe=capture)
            check(capture.finish(on.words,on.shortPolishHint,on.polishCrossings).isNotEmpty())
            System.nanoTime()-begin
        }
        bench.sort()
        println("CK614 resolve and measure n=400 medianNs=${bench[200]} p95Ns=${bench[380]}")

    }

    @Test fun motionDecisionsPrecedeFeedbackAndPersistOnlyAggregates() {
        val profile = MotionProfile()
        fun sample(path: String,wrong: Boolean) = MotionReading(path).apply {
            for (i in 0..3) channels[i].add(MotionSample(0,if (wrong && i != 2) 1f else 0f,0f,
                if (wrong && i == 2) 1f else 0f))
        }
        val rows = listOf(sample("panie",true),sample("pisanie",false),sample("podanie",true))
        repeat(3) {
            val t = checkNotNull(profile.begin(rows))
            check(t.predictions.all { it == -1 })
            profile.settle(t,1,GestureLabel.TAP)
        }
        val snapshot = profile.encode()
        val saved = MotionProfile.read(snapshot)
        check(snapshot.split(',').size == 74 && snapshot.split(',').all { it.toFloat().isFinite() })
        check(saved.encode() == snapshot && saved.stats() == profile.stats())
        check(MotionProfile.read("0,0").gestures == 0)
        check(MotionProfile.read(snapshot.replaceFirst("1,3,", "1,-1,")).gestures == 0)
        val frozen = checkNotNull(saved.begin(rows))
        check(frozen.predictions.all { it == 1 })
        check(saved.encode() == snapshot)
        val trials = List(4) { checkNotNull(saved.begin(rows)) }
        saved.settle(trials[0],1,GestureLabel.TAP)
        saved.settle(trials[1],0,GestureLabel.KEPT)
        saved.settle(trials[2],0,GestureLabel.TAP)
        saved.settle(trials[3],2,GestureLabel.RETYPE)
        check(saved.stats().all { it == MotionScore(7,4,1,1,1,1) }) { saved.stats().toString() }
        check(frozen.predictions.all { it == 1 })
        val tied = checkNotNull(profile.begin(listOf(rows[0],rows[1],sample("podanie",false))))
        check(tied.predictions.all { it == 0 })
        check(profile.begin(listOf(null)) == null)
        check(MotionProfile.read(saved.encode()).stats() == saved.stats())
    }

    @Test fun hybridPromotesOnlyUnambiguousInteriorTurnsAlreadyDecoded() {
        val keys = ArrayList<SwipeKey>()
        listOf("qwertyuiop","asdfghjkl","zxcvbnm").forEachIndexed { row, labels ->
            labels.forEachIndexed { col, ch ->
                keys.add(SwipeKey(keys.size,ch.toString(),(col+0.5f+row*0.5f)/10f,
                    (row+0.5f)/4f,0.1f,0.25f,row,col,true))
            }
        }
        val dictionary = ArrayBackedDictionary("pl",1L,arrayOf("przyjdę","przyjadę","przyjmę",
            "przejdę","podał","padał","polał","podać","padać","polać","podal","panie","pisanie",
            "koral","karał","poszerzył","pożądał","poszerzał"))
        val index = checkNotNull(PolishSpelling.build(dictionary,keys))
        fun decode(path: String, words: List<String>, hybrid: Boolean = true,
                   blocked: Set<String> = emptySet(), jitter: Float = 0f): PredictionResult {
            val stroke = path.mapIndexed { i,ch ->
                val key = keys.single { it.label.single() == ch }
                TracePoint(key.cx*1000f + jitter*((i%3)-1),key.cy*400f + jitter*((i%2)*2-1),i*30L)
            }
            val voted = tribixbite.cleverkeys.swipe.PolishHybridRank.combine(
                PredictionResult(words,words.indices.map { 250-it*25 }),words.take(3))
            val result = index.resolve(stroke,1000f,400f,voted,blocked,hybrid)
            check(result.words.sorted() == words.sorted())
            check(result.scores.size == words.size && result.scores.all { it in 0..1000 })
            check(result.scores.zipWithNext().all { it.first >= it.second })
            return result
        }
        val travel = listOf("przyjdę","przejdę","przyjmę","przyjadę")
        for ((path,slate) in listOf(
                "przyjade" to travel,
                "przyjde" to listOf("przyjadę","przyjdę"),
                "padal" to listOf("podał","padał","polał"),
                "podal" to listOf("padał","podał","polał"),
                "padac" to listOf("podać","padać","polać"),
                "podac" to listOf("padać","podać","polać"),
                "karal" to listOf("koral","karał"))) {
            val expected = if (slate == travel) "przyjadę" else slate[1]
            for (noise in listOf(0f,12f)) {
                val result = decode(path,slate,jitter=noise)
                check(result.words.take(2) == listOf(expected,slate[0])) { "$path $noise $result" }
                check(decode(path,result.words,jitter=noise).words.first() == expected)
            }
            check(decode(path,slate,hybrid=false).words == slate)
            check(decode(path,slate,blocked=setOf(path)).words == slate)
        }
        val absent = decode("przyjade",travel.take(3))
        check(absent.words == travel.take(3) && absent.shortPolishHint == "przyjadę") { absent.toString() }
        val protectedResult = decode("przyjade",travel.take(3),blocked=setOf("przyjade"))
        check(protectedResult.shortPolishHint == null) { protectedResult.toString() }
        check(decode("przyjde",travel).words == travel)
        check(decode("przyjade",travel,blocked=setOf("przyjde")).words == travel)
        check(decode("podal",listOf("padał","podał","podal")).words.first() == "padał")
        check(decode("pisanie",listOf("panie","pisanie")).words.first() == "panie")
        check(decode("przyjadw",travel).words == travel)

        // Whole-path distance favours the shorter template here. The finger
        // still makes two extra turns, so keep the original longer reading.
        val rounded = listOf(937f to 43f,198f to 138f,161f to 144f,196f to 142f,
            224f to 140f,260f to 139f,223f to 145f,195f to 149f,158f to 156f,
            196f to 158f,915f to 148f).mapIndexed { i,p -> TracePoint(p.first,p.second,i*15L) }
        val longer = PredictionResult(listOf("padał","podał","polał"),listOf(500,333,167))
        check(index.resolve(rounded,1000f,400f,longer,emptySet(),true).words == longer.words)

        val (h,info) = liveFixture(contextText = "")
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.swipe_engine_mode = "polish_hybrid"
        every { predictor.isInDictionary(any(),false) } returns true
        every { predictor.isWordDisabled(any()) } returns false
        every { ic.commitText(any(),any()) } returns true
        val chosen = decode("przyjade",travel)
        h.handleSwipePredictionResults(chosen.words,chosen.scores,ic,info,resources,
            true,false,inputCoordinator,combinedPolish=true,shortPolishHint=chosen.shortPolishHint)
        check(barWords.first() == "Przyjadę" && barWords.any { it.equals("przyjdę",true) }) { barWords.toString() }
        verify(exactly = 1) { ic.commitText("Przyjadę ",1) }
    }

    @Test fun hybridKeepsTheLiftEndingVisibleAfterVotingAndPairing() {
        val (h,info) = liveFixture(contextText = "To jest ")
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.swipe_engine_mode = "polish_hybrid"
        val words = listOf("panie","panien","panienko","pytanie","podanie","pisania","pisanie")
        val slate = tribixbite.cleverkeys.swipe.PolishHybridRank.combine(
            PredictionResult(words,words.indices.map { 220-it*10 }),listOf("panie","panienko","panien"))
        every { predictor.isInDictionary(any(),false) } answers { firstArg<String>() in words }
        every { predictor.isWordDisabled(any()) } returns false
        every { ic.commitText(any(),any()) } returns true
        for (hint in listOf("pisanie","pisania")) {
            h.handleSwipePredictionResults(slate.words,slate.scores,ic,info,resources,
                false,false,inputCoordinator,combinedPolish=true,shortPolishHint=hint)
            check(barWords.first() == "panie" && hint in barWords.take(3)) { barWords.toString() }
            check(barWords.count { it == hint } == 1)
            check(barWords.size == barScores.size && barWords.size == barMetas.size)
        }
    }

    @Test fun ambiguousLongDiagonalsKeepBothAlternativesAfterFinalStripOrdering() {
        val (h,info) = liveFixture(contextText = "Wracam do ")
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.swipe_engine_mode = "polish_hybrid"
        val words = listOf("panią","panie","panienko","pisania")
        val pair = listOf("pisania","podania")
        every { predictor.isInDictionary(any(),false) } answers { firstArg<String>() in words + pair }
        every { predictor.isWordDisabled(any()) } returns false
        every { ic.commitText(any(),any()) } returns true
        fun swipe() = h.handleSwipePredictionResults(words,listOf(500,200,120,40),ic,info,resources,
            false,false,inputCoordinator,combinedPolish=true,shortPolishHint=pair.first(),polishCrossings=pair)
        swipe()
        check(barWords.take(3) == listOf("panią")+pair) { barWords.toString() }
        check(barWords.count { it == "pisania" } == 1 && barWords.size == barScores.size && barWords.size == barMetas.size)
        every { predictor.isWordDisabled("podania") } returns true
        swipe()
        check("podania" !in barWords && "pisania" in barWords.take(3))
        verify(exactly = 2) { ic.commitText("panią ",1) }
    }

    @Test fun hybridPairSurvivesAcronymsButHonoursDisabledWords() {
        val (h,info) = liveFixture()
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.swipe_engine_mode = "polish_hybrid"
        every { predictor.isInDictionary("na",false) } returns true
        every { predictor.isWordDisabled("na") } returns false
        every { ic.commitText(any(),any()) } returns true
        val words = listOf("PSA","NSA","ma","NBA","ba","ja","mą")
        fun show() = h.handleSwipePredictionResults(words,words.indices.map { 220-it*10 },
            ic,info,resources,false,false,inputCoordinator,shortPolishHint="na")
        show()
        check(barWords.take(3).count { it.equals("na",true) } == 1) { barWords.toString() }
        check(barScores.size == barWords.size && barWords.size == barMetas.size)
        every { predictor.isWordDisabled("na") } returns true
        show()
        check(barWords.none { it.equals("na",true) }) { barWords.toString() }
    }

    @Test fun geometricEndpointHintRemainsVisibleBesideAccentVariants() {
        val (h,info) = liveFixture()
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.swipe_engine_mode = "geometric"
        every { predictor.isInDictionary("na",false) } returns true
        every { predictor.isWordDisabled("na") } returns false
        every { ic.commitText(any(),any()) } returns true
        h.handleSwipePredictionResults(listOf("ma","mą","psa","oba"),listOf(220,180,120,110),
            ic,info,resources,false,false,inputCoordinator,shortPolishHint="na")
        check("na" in barWords.take(3)) { barWords.toString() }
        check(barScores.size == barWords.size && barWords.size == barMetas.size)
        verify(exactly = 1) { ic.commitText("ma ",1) }
    }

    @Test fun shiftEnterRechecksAfterLateCaretAndRespectsManualLowercase() {
        val scheduled = slot<Runnable>()
        val scheduler = mockk<Handler>(relaxed = true)
        every { scheduler.postDelayed(capture(scheduled),any<Long>()) } returns true
        var caps = 0
        every { ic.getCursorCapsMode(any()) } answers { caps }
        val updates = mutableListOf<Boolean>()
        val auto = Autocapitalisation(scheduler) { enable, _ -> updates.add(enable) }
        auto.started(capSentencesField().apply { initialSelStart = 6 },ic)
        val shift = android.view.KeyEvent.META_SHIFT_ON or android.view.KeyEvent.META_SHIFT_LEFT_ON
        auto.event_sent(android.view.KeyEvent.KEYCODE_ENTER,shift)
        scheduled.captured.run()
        assertWithMessage("old cursor").that(updates.last()).isFalse()
        caps = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        auto.selection_updated(6,7)
        scheduled.captured.run()
        assertWithMessage("new line").that(updates.last()).isTrue()
        auto.event_sent(android.view.KeyEvent.KEYCODE_ENTER,shift)
        auto.chooseShift(false)
        auto.selection_updated(7,8)
        scheduled.captured.run()
        assertWithMessage("manual Shift takes precedence").that(auto.manualShift).isFalse()
    }

    private fun capSentencesField(): EditorInfo =
        objenesis.newInstance(EditorInfo::class.java).apply {
            packageName = "com.example.notes"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }

    /** A plain text field that declares NO capitalization behavior at all. */
    private fun noCapsField(): EditorInfo =
        objenesis.newInstance(EditorInfo::class.java).apply {
            packageName = "com.example.notes"
            inputType = InputType.TYPE_CLASS_TEXT
        }

    private fun swipe(
        editorInfo: EditorInfo,
        shiftActive: Boolean = false,
        shiftLocked: Boolean = false,
    ) {
        handler().handleSwipePredictionResults(
            listOf("bowie", "bowls"), listOf(100, 90), ic, editorInfo, resources,
            shiftActive, shiftLocked, inputCoordinator
        )
    }

    private fun liveFixture(family: Boolean = false, contextText: String = "Jedziemy do "): Pair<SuggestionHandler, EditorInfo> {
        config.herbert_live_enabled = true
        config.herbert_context_words = 32
        config.herbert_wait_ms = 350
        config.autocapitalisation = false
        config.auto_space_before_suggestion = true
        config.edit_behavior = EditBehaviorOptions()
        every { dictionary.getCurrentLanguage() } returns "pl"
        val provider = if (family) IntelligenceJson.parse(
            javaClass.getResource("/polish-surface-family-v5.json")!!.readText(Charsets.UTF_8).reader(),
            "pl", 5, setOf("capitalization", "metadata")) else LanguageIntelligenceProvider(IntelligencePackageInfo("pl", 5, null),
            setOf("capitalization"), mapOf("łódź" to LanguageIntelligence("łódź", null,
                CapitalizationInfo("łódź", listOf(SurfaceVariant("łódź", "lower"), SurfaceVariant("Łódź", "title"))), null)))
        every { dictionary.getLanguageIntelligenceProvider("pl") } returns provider
        every { ic.getTextBeforeCursor(any(), any()) } returns contextText
        every { ic.getTextAfterCursor(any(), any()) } returns ""
        val selection = objenesis.newInstance(ExtractedText::class.java).apply {
            startOffset = 0; selectionStart = contextText.length; selectionEnd = contextText.length
        }
        every { ic.getExtractedText(any(), any()) } returns selection
        val h = handler()
        val info = noCapsField()
        h.liveEditorProvider = { ic to info }
        h.setField("fieldAllowsPersonalizedLearning", true)
        h.setField("herbertExtractionRequest", objenesis.newInstance(ExtractedTextRequest::class.java))
        h.setField("mainHandler", mockk<Handler>(relaxed = true))
        mockkObject(HerbertLiveRuntime)
        every { HerbertLiveRuntime.state } returns HerbertLiveRuntime.State.READY
        every { HerbertLiveRuntime.revision } returns 7L
        every { HerbertLiveRuntime.noteResult(any()) } just Runs
        return h to info
    }

    @Test fun ordinarySwipeFormsAreRankedBeforeCommitEvenWhenCaseVariantsAreDisabled() {
        val (h, info) = liveFixture(family = true, contextText = "Tak, była w podpowiedziach właściwa ")
        config.edit_behavior = EditBehaviorOptions(showCaseVariants = false)
        var complete: ((Map<String, Float>?, Long) -> Unit)? = null
        every { HerbertLiveRuntime.rank(any(), any(), any(), any()) } answers {
            assertWithMessage("original editor context reaches the model").that(arg<String>(0))
                .isEqualTo("Tak, była w podpowiedziach właściwa ")
            assertWithMessage("ordinary decoded surfaces only").that(arg<HerbertFormGroup>(1).surfaces)
                .containsExactly("kapitalizacją", "kapitalizacja").inOrder()
            complete = arg(3); true
        }
        h.handleSwipePredictionResults(listOf("kapitalizacją", "kapitalizacja", "kapitalizm"),
            listOf(220, 190, 90), ic, info, resources, false, false, inputCoordinator, SuggestionOrigin.GEOMETRIC)
        verify(exactly = 0) { ic.commitText(any(), any()) }
        complete!!(mapOf("kapitalizacją" to -8f, "kapitalizacja" to -1f), 7L)
        verify(exactly = 1) { ic.commitText("kapitalizacja ", 1) }
        assertWithMessage("both original forms remain selectable").that(barWords)
            .containsExactly("kapitalizacja", "kapitalizacją", "kapitalizm").inOrder()
        assertWithMessage("geometry travels with the form").that(barScores).containsExactly(190, 220, 90).inOrder()
        assertWithMessage("no invented capitalization policy").that(barMetas.map { it.preserveExactCase })
            .containsExactly(false, false, false).inOrder()
    }

    @Test fun actualSourceLemmaAllowsAnEndingChangeThroughTheSingleCommitPath() {
        val (h, info) = liveFixture(family = true, contextText = "To jest bardzo ważna ")
        var complete: ((Map<String, Float>?, Long) -> Unit)? = null
        every { HerbertLiveRuntime.rank(any(), any(), any(), any()) } answers {
            assertWithMessage("source-confirmed endings reach SI").that(arg<HerbertFormGroup>(1).surfaces)
                .containsExactly("pracy", "Pracy", "praca", "Praca").inOrder()
            complete = arg(3); true
        }
        h.handleSwipePredictionResults(listOf("pracy", "praca", "malina"), listOf(220, 190, 90),
            ic, info, resources, false, false, inputCoordinator, SuggestionOrigin.GEOMETRIC)
        verify(exactly = 0) { ic.commitText(any(), any()) }
        complete!!(mapOf("pracy" to -7f, "Pracy" to -8f, "praca" to -1f, "Praca" to -6f), 7L)
        verify(exactly = 1) { ic.commitText("praca ", 1) }
        assertWithMessage("ending alternatives stay available").that(barWords)
            .containsExactly("praca", "pracy", "malina", "Praca", "Pracy").inOrder()
    }

    private fun familySwipe(h: SuggestionHandler, info: EditorInfo) {
        h.handleSwipePredictionResults(listOf("Malina", "maliną", "mamoną"), listOf(220, 160, 150),
            ic, info, resources, false, false, inputCoordinator, SuggestionOrigin.GEOMETRIC)
    }

    @Test fun commonWordPublishesThreeDifferentChoicesAfterCompleteFourSurfaceSIAnalysis() {
        val (h, info) = liveFixture(family = true, contextText = "To jest bardzo ważna ")
        var complete: ((Map<String, Float>?, Long) -> Unit)? = null
        every { HerbertLiveRuntime.rank(any(), any(), any(), any()) } answers {
            assertWithMessage("display compaction never removes model inputs").that(arg<HerbertFormGroup>(1).surfaces)
                .containsExactly("praca", "Praca", "pracą", "Pracą").inOrder()
            complete = arg(3); true
        }
        h.handleSwipePredictionResults(listOf("praca", "pracą", "pralka", "prawda"),
            listOf(220, 180, 120, 90), ic, info, resources, false, false, inputCoordinator, SuggestionOrigin.GEOMETRIC)
        verify(exactly = 0) { ic.commitText(any(), any()) }
        complete!!(mapOf("praca" to -1f, "pracą" to -2f, "Praca" to -7f, "Pracą" to -8f), 7L)
        verify(exactly = 1) { ic.commitText("praca ", 1) }
        assertWithMessage("another decoded word is visible before unused case variants").that(barWords)
            .containsExactly("praca", "pracą", "pralka", "Praca", "Pracą", "prawda").inOrder()
        assertWithMessage("parallel geometric weights remain aligned").that(barScores)
            .containsExactly(220, 180, 120, 220, 180, 90).inOrder()
        assertWithMessage("exact-case policy travels with each surface").that(barMetas.map { it.preserveExactCase })
            .containsExactly(true, true, false, true, true, false).inOrder()
        complete!!(mapOf("praca" to -8f, "pracą" to -7f, "Praca" to -1f, "Pracą" to -2f), 7L)
        verify(exactly = 1) { ic.commitText(any(), any()) }
    }

    @Test fun capitalizedWinnerStillCommitsFirstAndProtectedShiftUsesTheSameCompactPresentation() {
        val (h, info) = liveFixture()
        var complete: ((Map<String, Float>?, Long) -> Unit)? = null
        every { HerbertLiveRuntime.rank(any(), any(), any(), any()) } answers { complete = arg(3); true }
        h.handleSwipePredictionResults(listOf("łódź", "kosz", "luz"), listOf(190, 129, 90),
            ic, info, resources, false, false, inputCoordinator, SuggestionOrigin.GEOMETRIC)
        complete!!(mapOf("łódź" to -8f, "Łódź" to -2f), 7L)
        verify(exactly = 1) { ic.commitText("Łódź ", 1) }
        assertWithMessage("named winner wins without reserving a second slot").that(barWords)
            .containsExactly("Łódź", "kosz", "luz", "łódź").inOrder()
        clearMocks(HerbertLiveRuntime, ic, answers = false)
        h.handleSwipePredictionResults(listOf("łódź", "kosz", "luz"), listOf(190, 129, 90),
            ic, info, resources, true, false, inputCoordinator, SuggestionOrigin.GEOMETRIC)
        verify(exactly = 0) { HerbertLiveRuntime.rank(any(), any(), any(), any()) }
        verify(exactly = 1) { ic.commitText("Łódź ", 1) }
        assertWithMessage("explicit Shift keeps capitalized commit and all alternatives").that(barWords)
            .containsExactly("Łódź", "Kosz", "Luz", "łódź").inOrder()
    }

    @Test fun liveFamilyRanksFourActualSourceFormsAndCommitsInstrumentalNameOnce() {
        val (h, info) = liveFixture(family = true)
        var complete: ((Map<String, Float>?, Long) -> Unit)? = null
        every { HerbertLiveRuntime.rank(any(), any(), any(), any()) } answers {
            assertWithMessage("source group sent to worker").that(arg<HerbertFormGroup>(1).surfaces)
                .containsExactly("Malina", "malina", "maliną", "Maliną").inOrder()
            complete = arg(3); true
        }
        familySwipe(h, info)
        verify(exactly = 0) { ic.commitText(any(), any()) }
        complete!!(mapOf("Malina" to -6f, "malina" to -8f, "maliną" to -3f, "Maliną" to -1f), 7L)
        verify(exactly = 1) { ic.commitText("Maliną ", 1) }
        assertWithMessage("all alternatives survive").that(barWords)
            .containsExactly("Maliną", "Malina", "mamoną", "maliną", "malina").inOrder()
        assertWithMessage("each word keeps its decoder score").that(barScores)
            .containsExactly(160, 220, 150, 160, 220).inOrder()
        complete!!(mapOf("Malina" to -1f, "malina" to -8f, "maliną" to -3f, "Maliną" to -6f), 7L)
        verify(exactly = 1) { ic.commitText(any(), any()) }
    }

    @Test fun familyAlternativesRemainAvailableWithoutLiveSI() {
        val (h, info) = liveFixture(family = true)
        config.herbert_live_enabled = false
        familySwipe(h, info)
        verify(exactly = 0) { HerbertLiveRuntime.rank(any(), any(), any(), any()) }
        verify(exactly = 1) { ic.commitText("Malina ", 1) }
        assertWithMessage("no SI needed to offer the source forms").that(barWords)
            .containsExactly("Malina", "maliną", "mamoną", "malina", "Maliną").inOrder()
    }

    @Test fun familyDeadlineFallsBackOnceAndLateCallbackCannotReplaceText() {
        val (h, info) = liveFixture(family = true)
        val timeout = slot<Runnable>()
        val main = mockk<Handler>(relaxed = true)
        h.setField("mainHandler", main)
        every { main.postDelayed(capture(timeout), any<Long>()) } returns true
        var complete: ((Map<String, Float>?, Long) -> Unit)? = null
        every { HerbertLiveRuntime.rank(any(), any(), any(), any()) } answers { complete = arg(3); true }
        familySwipe(h, info)
        timeout.captured.run()
        complete!!(mapOf("Malina" to -6f, "malina" to -8f, "maliną" to -3f, "Maliną" to -1f), 7L)
        verify(exactly = 1) { ic.commitText("Malina ", 1) }
        verify(exactly = 1) { ic.commitText(any(), any()) }
        assertWithMessage("fallback retains every choice and leaves room for another word").that(barWords)
            .containsExactly("Malina", "maliną", "mamoną", "malina", "Maliną").inOrder()
    }

    private fun liveSwipe(h: SuggestionHandler, info: EditorInfo, shift: Boolean = false) {
        h.handleSwipePredictionResults(listOf("łódź", "kosz"), listOf(190, 129), ic, info,
            resources, shift, false, inputCoordinator, SuggestionOrigin.GEOMETRIC)
    }

    @Test fun liveWindowLimitsTheCurrentSentenceOnly() {
        assertWithMessage("live default").that(Defaults.HERBERT_CONTEXT_WORDS).isEqualTo(24)
        val words = (1..55).map { "w$it" }
        for (limit in listOf(8, 24, 32, 48)) {
            assertWithMessage("limit $limit").that(HerbertContextWindow.liveSentence(
                words.joinToString(" "), limit)).isEqualTo(words.takeLast(limit).joinToString(" "))
        }
        for (stop in listOf(".", "!", "?", "?!", "…", "...", "?”", "\n", "\r\n", "\u2029")) {
            val prefix = "Stare zdanie$stop "
            assertWithMessage("reset $stop").that(HerbertContextWindow.liveSentence(prefix, 24)).isEmpty()
            assertWithMessage("current $stop").that(HerbertContextWindow.liveSentence(
                prefix + "Nowe, a dalej ", 24)).isEqualTo("Nowe, a dalej ")
        }
        for (s in listOf("To np. próba ", "Pisał m.in. o ", "Przy ul. Długiej ",
            "Prof. J. Kowalski ", "Wersja 3.4 lub 3,5 ", "Na example.pl ", "Wiem, że ")) {
            assertWithMessage(s).that(HerbertContextWindow.liveSentence(s, 24)).isEqualTo(s)
        }
        assertWithMessage("benchmark").that(HerbertContextWindow.retain("Stare. Nowe ", 32))
            .isEqualTo("Stare. Nowe ")
    }

    @Test fun liveModelReceivesOnlyCurrentSentence() {
        val (h, info) = liveFixture(contextText = "Poprzednie zdanie. Jedziemy do ")
        every { HerbertLiveRuntime.rank(any(), any(), any(), any()) } returns false
        liveSwipe(h, info)
        verify(exactly = 1) { HerbertLiveRuntime.rank("Jedziemy do ", any(), 32, any()) }
    }

    @Test fun noLiveInferenceAtNewSentence() {
        val (h, info) = liveFixture(contextText = "To już koniec! ")
        liveSwipe(h, info)
        verify(exactly = 0) { HerbertLiveRuntime.rank(any(), any(), any(), any()) }
        verify(exactly = 1) { ic.commitText(any(), 1) }
    }

    @Test fun liveHerbertOrdersBothSourceFormsBeforeTheSingleCommit() {
        val (h, info) = liveFixture()
        var complete: ((Map<String, Float>?, Long) -> Unit)? = null
        every { HerbertLiveRuntime.rank(any(), any(), any(), any()) } answers { complete = arg(3); true }
        liveSwipe(h, info)
        verify(exactly = 0) { ic.commitText(any(), any()) }
        complete!!(mapOf("łódź" to -8f, "Łódź" to -2f), 7L)
        verify(exactly = 1) { ic.commitText("Łódź ", 1) }
        assertWithMessage("winner stays first and alternate remains selectable").that(barWords)
            .containsExactly("Łódź", "kosz", "łódź").inOrder()
        complete!!(mapOf("łódź" to -1f, "Łódź" to -9f), 7L)
        verify(exactly = 1) { ic.commitText(any(), any()) }
    }

    @Test fun nextTouchCommitsBaselineOnceAndIgnoresLateModelResult() {
        val (h, info) = liveFixture()
        var complete: ((Map<String, Float>?, Long) -> Unit)? = null
        every { HerbertLiveRuntime.rank(any(), any(), any(), any()) } answers { complete = arg(3); true }
        liveSwipe(h, info)
        h.flushPendingHerbertSwipe()
        complete!!(mapOf("łódź" to -8f, "Łódź" to -2f), 7L)
        verify(exactly = 1) { ic.commitText("łódź ", 1) }
        verify(exactly = 1) { ic.commitText(any(), any()) }
    }

    @Test fun changedEditorCannotReceiveALateResultOrTimeoutCommit() {
        val (h, info) = liveFixture()
        var complete: ((Map<String, Float>?, Long) -> Unit)? = null
        every { HerbertLiveRuntime.rank(any(), any(), any(), any()) } answers { complete = arg(3); true }
        liveSwipe(h, info)
        h.liveEditorProvider = { mockk<InputConnection>(relaxed = true) to info }
        h.onEditorCursorChanged()
        complete!!(mapOf("łódź" to -8f, "Łódź" to -2f), 7L)
        h.flushPendingHerbertSwipe()
        verify(exactly = 0) { ic.commitText(any(), any()) }
    }

    @Test fun explicitShiftAndPrivateFieldsSkipTheModelBeforeReadingContext() {
        val (h, info) = liveFixture()
        every { HerbertLiveRuntime.rank(any(), any(), any(), any()) } returns false
        liveSwipe(h, info, shift = true)
        verify(exactly = 0) { HerbertLiveRuntime.rank(any(), any(), any(), any()) }
        info.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        clearMocks(ic, answers = false)
        liveSwipe(h, info)
        verify(exactly = 0) { ic.getTextBeforeCursor(4097, 0) }
        verify(exactly = 0) { HerbertLiveRuntime.rank(any(), any(), any(), any()) }
    }

    // ------------------------------------------------------------------ the gap

    @Test fun staleEditorCapsAfterAnOrdinaryPeriodStillCapitalizesSwipeCommit() {
        mockkStatic(TextUtils::class)
        every { TextUtils.getCapsMode("To łódź. ", 9, InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) } returns
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        every { ic.getCursorCapsMode(any()) } returns 0
        every { ic.getTextBeforeCursor(any(), any()) } returns "To łódź. "
        swipe(capSentencesField())
        verify { ic.commitText("Bowie ", 1) }
        assertWithMessage("commit and slate agree").that(barWords.first()).isEqualTo("Bowie")
    }

    @Test
    fun aSentenceStartSwipeCommitIsCapitalized() {
        // The editor reports "capitalize here" — exactly what autocap consults for taps.
        every { ic.getCursorCapsMode(any()) } returns InputType.TYPE_TEXT_FLAG_CAP_SENTENCES

        swipe(capSentencesField())

        verify { ic.commitText("Bowie ", 1) }
        assertWithMessage("the bar must show the same casing the commit used")
            .that(barWords.first()).isEqualTo("Bowie")
    }

    @Test fun polishStripFindsMissingDictionaryAlternativesWithoutChangingWinner() {
        val pairs = listOf("ze" to "że", "pracą" to "praca", "pisze" to "piszę",
            "drze" to "drżę", "złe" to "źle", "lodz" to "łódź")
        for ((anchor, alternative) in pairs) {
            every { predictor.isInDictionary(any(), false) } answers {
                firstArg<String>() in listOf(anchor, alternative)
            }
            val words = mutableListOf(anchor, "inny", "dalej")
            val scores = mutableListOf(100, 80, 60)
            val metas = MutableList(3) { SuggestionMeta(SuggestionOrigin.GEOMETRIC) }
            PolishSuggestionOrder.arrange(anchor, words, scores, metas, predictor, committed = true)
            assertWithMessage(anchor).that(words)
                .containsExactly(anchor, alternative, "inny", "dalej").inOrder()
            assertWithMessage(anchor).that(scores).containsExactly(100, 0, 80, 60).inOrder()
            assertWithMessage(anchor).that(metas[1].preserveExactCase).isTrue()
        }
    }

    @Test fun disabledMultiAccentAlternativeStaysHidden() {
        every { predictor.isInDictionary("drżę", false) } returns true
        every { predictor.isWordDisabled("drżę") } returns true
        val words = mutableListOf("drze")
        PolishSuggestionOrder.arrange("drze", words, mutableListOf(90),
            mutableListOf(SuggestionMeta(SuggestionOrigin.GEOMETRIC)), predictor, committed = true)
        assertWithMessage("disabled").that(words).containsExactly("drze")
    }

    private fun zeSwipe(prefix: String, words: List<String>, allowed: Boolean = true): SuggestionHandler {
        every { dictionary.getCurrentLanguage() } returns "pl"
        config.swipe_engine_mode = "polish_hybrid"
        config.word_prediction_enabled = true
        config.polish_case_ranking = false
        config.herbert_live_enabled = false
        every { ic.getTextBeforeCursor(any(), any()) } answers { prefix.takeLast(firstArg<Int>()) }
        val h = handler()
        h.setFieldPersonalizedLearningAllowed(allowed)
        h.handleSwipePredictionResults(words, words.indices.map { 100 - 10 * it },
            ic, noCapsField(), resources, false, false, inputCoordinator)
        return h
    }

    @Test fun polishModifierNarrowsVerifiedNounGroups() {
        val data = java.io.File("src/main/assets/pl_cases/cases.bin").readBytes()
        // Construct a small equivalent ordinal store for deterministic protocol tests.
        val entries = listOf("dom" to 257, "domu" to 290, "do" to 2, "praca" to 513,
            "pracą" to 528, "przed" to 24, "szkoła" to 769, "szkołą" to 784, "z" to 18)
            .sortedBy { it.first }
        val base = object : tribixbite.cleverkeys.swipe.geometric.GeometricDictionary {
            override val language = "pl"
            override val version = 1L
            override val size = 205550
            override fun word(i: Int) = entries[i].first
        }
        val cls = tribixbite.cleverkeys.swipe.geometric.PolishCaseIndex::class.java
        assertWithMessage("verified asset").that(tribixbite.cleverkeys.swipe.geometric.PolishCaseIndex.load(base, data)).isNotNull()
        val rows = ByteArray(entries.size * 6)
        entries.forEachIndexed { i, e ->
            rows[6*i] = i.toByte()
            rows[6*i+3] = (e.second ushr 8).toByte()
            rows[6*i+5] = e.second.toByte()
        }
        val fixture = cls.getDeclaredConstructor(tribixbite.cleverkeys.swipe.geometric.GeometricDictionary::class.java,
            ByteArray::class.java).apply { isAccessible = true }.newInstance(base, rows)
        for ((prefix, raw, target) in listOf(Triple("z dobrą ", "praca", "pracą"),
            Triple("przed nową ", "szkoła", "szkołą"), Triple("do nowego ", "dom", "domu"))) {
            assertWithMessage(prefix).that(fixture.pickAtCursor(prefix, listOf(raw, target), listOf(100, 80))).isEqualTo(1)
            assertWithMessage("low score").that(fixture.pickAtCursor(prefix, listOf(raw, target), listOf(100, 20))).isEqualTo(0)
        }
        assertWithMessage("no bridge across punctuation").that(fixture.pickAtCursor(
            "przed, nową ", listOf("szkoła", "szkołą"), listOf(100, 80))).isEqualTo(0)
    }

    @Test fun polishRuleLatencySample() {
        val probes = listOf("Wiem, " to "ze", "Wesołych " to "świat", "Myję " to "żeby",
            "Nie wiem " to "czy", "Z " to "dobra", "Widzę " to "ja", "Na " to "drodze")
        var hits = 0
        val samples = LongArray(10000)
        repeat(12000) { i ->
            val (prefix, word) = probes[i % probes.size]
            val t = System.nanoTime()
            if (PolishContextEngine.relevant(word, 2, true, true)) {
                val picked = PolishContextEngine.choose(prefix, word, 2, true) ?: word
                if (picked != word || PolishContextEngine.comma(prefix, picked, 2)) hits++
            }
            if (i >= 2000) samples[i-2000] = System.nanoTime() - t
        }
        samples.sort()
        println("PL_RULES_WARM_NS median=" + samples[5000] + " p95=" + samples[9500])
        assertWithMessage("exercise decisions").that(hits).isGreaterThan(0)
    }

    @Test fun polishCuePairsAndControls() {
        val examples = listOf(
            Triple("Wiem, ", "ze", "że"), Triple("Wracam ", "że", "ze"),
            Triple("Widzę ", "ja", "ją"), Triple("To jestem ", "ją", "ja"),
            Triple("Oni ", "SA", "są"), Triple("On ", "mą", "ma"),
            Triple("Ja ", "chce", "chcę"), Triple("Ona ", "chcę", "chce"),
            Triple("Chciałbym ", "zęby", "żeby"), Triple("Myję ", "żeby", "zęby"),
            Triple("Wesołych ", "świat", "świąt"), Triple("Cały ", "świąt", "świat"),
            Triple("Smaczne ", "paczki", "pączki"), Triple("Wysłane ", "pączki", "paczki"),
            Triple("Tą ", "droga", "drogą"), Triple("Ta ", "drogą", "droga"),
            Triple("Z ", "nowa", "nową"), Triple("Przed ", "nasza", "naszą"),
            Triple("Miasto ", "łódź", "Łódź"), Triple("Mała ", "Łódź", "łódź"),
            Triple("Prosty ", "kat", "kąt"), Triple("Wysoki ", "sad", "sąd")
        )
        for ((prefix, raw, expected) in examples) {
            assertWithMessage(prefix + raw).that(PolishContextEngine.relevant(raw, 2, true, false)).isTrue()
            assertWithMessage(prefix + raw).that(PolishContextEngine.choose(prefix, raw, 2, true)).isEqualTo(expected)
            assertWithMessage("same gesture").that(SwipeSurfaceVariants.foldPolish(raw))
                .isEqualTo(SwipeSurfaceVariants.foldPolish(expected))
        }
        for (prefix in listOf("Widzę\n", "Widzę. ", "Widzę, ", "Widzę", "W telewizji ")) {
            assertWithMessage(prefix).that(PolishContextEngine.choose(prefix, "ja", 2, true)).isNull()
        }
        assertWithMessage("caps off").that(PolishContextEngine.choose("Miasto ", "łódź", 2, false)).isNull()
        assertWithMessage("level zero").that(PolishContextEngine.choose("Widzę ", "ja", 0, true)).isNull()
        assertWithMessage("extended only").that(PolishContextEngine.choose("Idę ", "ta", 2, true)).isNull()
        assertWithMessage("extended").that(PolishContextEngine.choose("Idę ", "ta", 3, true)).isEqualTo("tą")
    }

    @Test fun polishContextCommitsOnceAndSkipsPrivateFields() {
        config.polish_context_level = 2
        zeSwipe("Widzę ", listOf("ja", "ją"))
        verify(exactly = 1) { ic.commitText("ją ", 1) }
        assertWithMessage("manual fallback").that(barWords.take(2)).containsExactly("ją", "ja").inOrder()
        zeSwipe("Widzę ", listOf("ja", "ją"), allowed = false)
        verify(exactly = 1) { ic.commitText("ja ", 1) }
    }

    @Test fun polishCommaPositiveAndNegativeBoundaries() {
        val cases = listOf("Myślę " to "że", "Mam nadzieję " to "że", "Okazuje się " to "że",
            "Nie wiem " to "czy", "Chciałbym " to "żeby", "Powiedz " to "kiedy")
        for ((prefix, word) in cases) {
            assertWithMessage(prefix + word).that(PolishContextEngine.comma(prefix, word, 2)).isTrue()
        }
        for (prefix in listOf("Mimo ", "Chyba ", "Pomimo ", "Dlatego ", "Wiem, ", "Wiem  ", "Wiem\n", "abc@wiem ")) {
            assertWithMessage(prefix).that(PolishContextEngine.comma(prefix, "że", 2)).isFalse()
        }
    }

    @Test fun manualVoteCannotSplitAConjunctionAtCommitTime() {
        val manual = mockk<TinyPolishModel>()
        every { manual.commaScore(any(),any()) } returns TinyPolishModel.MANUAL_LIMIT+1
        every { ic.getSelectedText(any()) } returns null
        every { ic.getTextAfterCursor(any(),any()) } returns ""
        for (lead in listOf("Wyjdę pod warunkiem ","Pod warunkiem ","Przyjdę mimo ","Zostanę chyba ")) {
            every { ic.getTextBeforeCursor(any(),any()) } returns lead
            check(PolishPunctuation.insideConjunction(lead,"że"))
            check(PolishComma.insert(ic,"że","że ",2,lead.length,manual) == null)
            check(PolishComma.insert(ic,"że","że ",2,lead.length) == null)
        }
        verify(exactly = 0) { ic.deleteSurroundingText(any(),any()) }
        verify(exactly = 0) { ic.commitText(any(),any()) }
        for (lead in listOf("Wiem ","Wiem tylko ","Mówię pod jednym warunkiem ","Pomimochodem "))
            check(!PolishPunctuation.insideConjunction(lead,"że"))
    }

    @Test fun polishCommaReplacesOnlySpaceAndUndoChecksCursor() {
        val snapshot = objenesis.newInstance(ExtractedText::class.java)
        var text = "Wiem "
        var start = text.length
        var end = start
        every { ic.getExtractedText(any(), any()) } answers {
            snapshot.apply { selectionStart = start; selectionEnd = end; startOffset = 0 }
        }
        every { ic.getTextBeforeCursor(any(), any()) } answers { text.take(start).takeLast(firstArg<Int>()) }
        every { ic.getTextAfterCursor(any(), any()) } answers { text.drop(end) }
        every { ic.deleteSurroundingText(any(), 0) } answers {
            val count = firstArg<Int>()
            text = text.removeRange(start - count, start)
            start -= count
            end = start
            true
        }
        every { ic.getSelectedText(any()) } answers { text.substring(start, end) }
        every { ic.commitText(any(), any()) } answers {
            val value = firstArg<CharSequence>().toString()
            text = text.replaceRange(start, end, value)
            start += value.length
            end = start
            true
        }
        val mark = PolishComma.insert(ic, "że", "że ", 2, start)!!.undo!!
        assertWithMessage("insert once").that(text).isEqualTo("Wiem, że ")
        start--
        end--
        assertWithMessage("cursor moved").that(PolishComma.undo(ic, mark)).isFalse()
        start++
        end++
        assertWithMessage("undo").that(PolishComma.undo(ic, mark)).isTrue()
        assertWithMessage("word retained").that(text).isEqualTo("Wiem że ")
        assertWithMessage("stale mark").that(PolishComma.undo(ic, mark)).isFalse()
    }

    @Test fun swipeCommaFromRealSequenceWithoutAbsoluteCursorOrSelectionEcho() {
        config.polish_auto_comma = true
        config.polish_context_level = 2
        config.auto_space_before_suggestion = false
        config.auto_space_after_suggestion = true
        every { ic.getExtractedText(any(), any()) } returns null
        every { ic.getSelectedText(any()) } returns null
        every { ic.getTextAfterCursor(any(), any()) } returns ""
        every { ic.deleteSurroundingText(1, 0) } returns true
        every { ic.commitText(any(), 1) } returns true
        for ((prefix, raw, target) in listOf(
            Triple("Myślę ", "ze", "że"),
            Triple("Myślę, że wiem ", "ze", "że"),
            Triple("mam nadzieję ", "że", "że"),
            Triple("okazuje się ", "że", "że"),
            Triple("chciałbym ", "żeby", "żeby"),
            Triple("nie wiem ", "czy", "czy")
        )) {
            zeSwipe(prefix, listOf(raw, target, "we").distinct())
            verify { ic.commitText(", $target ", 1) }
        }
        verify(exactly = 4) { ic.commitText(", że ", 1) }
        verify(exactly = 6) { ic.deleteSurroundingText(1, 0) }
        verify(exactly = 0) { ic.setSelection(any(), any()) }
    }

    @Test fun indirectQuestionsUseInflectionAndGoverningContext() {
        for (prefix in listOf("Nie wiem ", "Zapytała mnie ", "Zastanawiam się ", "Sprawdzę ",
            "Oni nie byli pewni ", "Były zupełnie pewne ", "Nie jestem pewien ", "Będziemy przekonani ")) {
            for (word in "co kogo komu kim czym czego czemu który którą której których którzy jakiego jacy jakimi czyj czyi czyją czyjego czyjej czyim czyich czyimi ile ilu iloma skąd dokąd którędy".split(' ')) {
                assertWithMessage(prefix + word).that(PolishContextEngine.comma(prefix, word, 2)).isTrue()
                assertWithMessage(prefix + word).that(PolishContextEngine.comma(prefix, word, 1)).isFalse()
            }
        }
        for (prefix in listOf("Nie wiesz ", "Czy wiecie ")) {
            assertWithMessage(prefix).that(PolishContextEngine.comma(prefix, "co", 2)).isTrue()
        }
        for (prefix in listOf("Wiesz ", "Ale wiecie ", "To ", "Byli ", "Pewna ", "Przychodzę ",
            "Nie ma za ", "Nie wiem, ", "Nie wiem\n", "Oni byli. Pewni ", "Z tym ")) {
            assertWithMessage(prefix).that(PolishContextEngine.comma(prefix, "co", 2)).isFalse()
        }
        for (word in listOf("któryś", "jakikolwiek", "jakość", "ktoś", "coś", "czyjaś", "ileś", "czyjym", "czyjych", "czyjymi")) {
            assertWithMessage(word).that(PolishContextEngine.comma("Nie wiem ", word, 3)).isFalse()
        }
        assertWithMessage("correlate").that(PolishContextEngine.comma("Pamiętasz o tym ", "żeby", 2)).isTrue()
        assertWithMessage("boundary").that(PolishContextEngine.comma("O, tym ", "żeby", 2)).isFalse()
    }

    @Test fun indirectQuestionsReachAutomaticSwipeCommit() {
        config.polish_auto_comma = true
        config.polish_context_level = 2
        config.auto_space_after_suggestion = true
        every { ic.getExtractedText(any(), any()) } returns null
        every { ic.getSelectedText(any()) } returns null
        every { ic.getTextAfterCursor(any(), any()) } returns ""
        every { ic.deleteSurroundingText(1, 0) } returns true
        every { ic.commitText(any(), 1) } returns true
        zeSwipe("Nie wiem ", listOf("który", "które"))
        zeSwipe("Oni nie byli pewni ", listOf("co", "do"))
        verify(exactly = 1) { ic.commitText(", który ", 1) }
        verify(exactly = 1) { ic.commitText(", co ", 1) }
    }

    @Test fun reportedClauseSequenceInsertsThreeCommasFromUnaccentedGestures() {
        config.polish_auto_comma = true
        config.polish_context_level = 2
        config.auto_space_after_suggestion = true
        every { ic.getExtractedText(any(), any()) } returns null
        every { ic.getSelectedText(any()) } returns null
        every { ic.getTextAfterCursor(any(), any()) } returns ""
        every { ic.deleteSurroundingText(1, 0) } returns true
        every { ic.commitText(any(), 1) } returns true
        for (prefix in listOf("Powiedział mi ", "Powiedział mi, że gdyby wiedział ",
            "Powiedział mi, że gdyby wiedział, że miałaś nadzieję ")) {
            zeSwipe(prefix, listOf("ze", "że"))
            assertWithMessage(prefix).that(barWords.take(2)).containsExactly("że", "ze").inOrder()
        }
        verify(exactly = 3) { ic.commitText(", że ", 1) }
        verify(exactly = 3) { ic.deleteSurroundingText(1, 0) }
    }

    @Test fun inflectedHeadsMayBridgePronounsButNotPunctuationOrArbitraryWords() {
        for (prefix in listOf("Powiedzial mi ", "gdyby wiedzial ", "mialas nadzieje ", "Powiedzielibyśmy im ", "Wiedziałyście już ", "Gdybyś wiedział ",
            "Powiedziała mi wczoraj ", "Mieliście nadzieję ", "Miałabyś jeszcze nadzieję ",
            "Wydało mi się ", "Okazało się ", "Napisał mi ", "Zrozumiałem, że powiedział ",
            "Dowiedzieliśmy się ", "Myślałam ", "Wiedzielibyśmy ")) {
            assertWithMessage(prefix).that(PolishContextEngine.comma(prefix, "że", 2)).isTrue()
        }
        for (prefix in listOf("Wracam ", "Rozmawiam ", "Razem ", "Nie zgadzam się ", "W związku ",
            "Powiedziała, mi ", "Powiedziała\nmi ", "Nie wiem nic ", "Powiedziała mi, ",
            "Miałaś ", "Miałaś ochotę ", "Mam ochotę ", "Zrobił to ", "Wiem: ", "Mimo ")) {
            assertWithMessage(prefix).that(PolishContextEngine.comma(prefix, "że", 2)).isFalse()
        }
        assertWithMessage("wish").that(PolishContextEngine.comma("Chciałybyśmy ", "żeby", 2)).isTrue()
        assertWithMessage("question").that(PolishContextEngine.comma("Zapytała mnie ", "czy", 2)).isTrue()
    }

    @Test fun noCommaOnExistingCommaPrivateFieldOrWithSwitchDisabled() {
        config.polish_auto_comma = true
        every { ic.deleteSurroundingText(1, 0) } returns true
        every { ic.getSelectedText(any()) } returns null
        every { ic.commitText(any(), 1) } returns true
        zeSwipe("Wiem, ", listOf("ze", "że"))
        zeSwipe("Wiem ", listOf("że", "ze"), allowed = false)
        zeSwipe("Mimo ", listOf("że", "ze"))
        config.polish_auto_comma = false
        zeSwipe("Myślę ", listOf("ze", "że"))
        verify(exactly = 0) { ic.deleteSurroundingText(1, 0) }
        verify(exactly = 0) { ic.commitText(", że ", 1) }
        verify(exactly = 1) { ic.commitText("ze ", 1) }
    }

    @Test fun commaPromotesZeBeforeCommitAndKeepsScores() {
        config.swipe_final_autocorrect_enabled = true
        every { predictor.autoCorrect("że") } returns "ze"
        val h = zeSwipe("Wiem, ", listOf("ze", "zę", "że"))
        verify(exactly = 1) { ic.commitText("że ", 1) }
        assertWithMessage("easy correction").that(barWords.take(2)).containsExactly("że", "ze").inOrder()
        assertWithMessage("original scores").that(barScores.take(2)).containsExactly(80, 100).inOrder()

        every { contextTracker.getLastCommitSource() } returns PredictionSource.SWIPE
        every { contextTracker.getLastAutoInsertedWord() } returns "że"
        every { contextTracker.getCurrentWord() } returns "że"
        every { ic.getTextBeforeCursor(any(), any()) } returns "Wiem, że "
        h.onSuggestionSelected("ze", ic, noCapsField(), resources, isManualSelection = true)
        verify { ic.deleteSurroundingText(3, 0) }
        verify { ic.commitText("ze ", 1) }
    }

    private fun tinyModel() = java.io.File("src/main/assets/pl_tiny/v3.bin").inputStream()
        .use { TinyPolishModel.from(it) }

    @Test fun tinyPlScoresMatchTrainerAndSkipNewSentences() {
        val model = tinyModel()
        assertWithMessage("Polish CRC").that(model.commaScore(TinyPolishModel.tokens("Myślę "), "że")).isEqualTo(62)
        assertWithMessage("negative").that(model.commaScore(TinyPolishModel.tokens("Wracam "), "ze")).isEqualTo(-73)
        assertWithMessage("stop").that(TinyPolishModel.tokens("Inne zdanie. ")).isEmpty()
        assertWithMessage("duplicate").that(TinyPolishModel.tokens("Wiem, ")).isEmpty()
        assertWithMessage("new sentence").that(model.rank(emptyList(), listOf("ze", "że", "we"))).isEqualTo(0)
    }

    @Test fun tinyPlManualReplacementCommitsChosenFormWithOneComma() {
        val model = tinyModel()
        mockkObject(TinyPolishRuntime)
        try {
            every { TinyPolishRuntime.model } returns model
            config.swipe_engine_mode = "polish_hybrid"
            config.word_prediction_enabled = true
            config.polish_auto_comma = true
            config.polish_tiny_v3 = true
            config.herbert_live_enabled = false
            every { dictionary.getCurrentLanguage() } returns "pl"
            every { contextTracker.wasLastInputSwipe() } returns false
            every { contextTracker.getLastCommitSource() } returns PredictionSource.SWIPE
            every { contextTracker.getLastAutoInsertedWord() } returns "ze"
            every { contextTracker.getCurrentWord() } returns "ze"
            val buffer = editorBuffer("Wiem ze ")
            every { contextTracker.getCurrentWord() } returns "ze"
            every { ic.getSelectedText(any()) } returns null
            every { ic.getTextAfterCursor(any(), any()) } returns ""
            every { ic.getExtractedText(any(), any()) } returns null
            every { ic.deleteSurroundingText(any(), 0) } answers {
                buffer.delete(buffer.length - firstArg<Int>(), buffer.length)
                true
            }
            val h = handler()
            h.setFieldPersonalizedLearningAllowed(true)
            h.onSuggestionSelected("że", ic, noCapsField(), resources, isManualSelection = true)
            assertWithMessage("manual choice").that(buffer.toString()).isEqualTo("Wiem, że ")
        } finally {
            unmockkObject(TinyPolishRuntime)
        }
    }

    @Test fun professionalTitlesShareTheNameCueButHaveDifferentDotRules() {
        for (t in listOf("inż","prof","Inż","Prof")) {
            check(PolishAbbreviation.typedPeriod("To $t",t))
            check(PolishAbbreviation.streetChoices(t,"To $t") == listOf("$t.",t))
            check(!PolishAbbreviation.typedPeriod("$t.",t))
        }
        for (t in listOf("dr","mgr","wg","gen","hab","arch"))
            check(!PolishAbbreviation.typedPeriod("To $t",t))
        check(PolishAbbreviation.titleContinuation("dr","prof. "))
        check(PolishAbbreviation.titleContinuation("hab","prof. dr "))
        check(PolishAbbreviation.titleContinuation("inż","prof. dr hab. "))
        check(PolishAbbreviation.titleContinuation("arch","inż. "))
        check(PolishAbbreviation.streetChoices("dr","prof. dr") == listOf("dr"))
        for (prefix in listOf("inż. ","prof. dr ","prof. dr hab. ","mgr inż. ","dr ","mgr ","inż. arch. ")) {
            check(PolishAbbreviation.streetName(prefix,"jan")) { prefix }
            check(!PolishAbbreviation.streetName(prefix,"inż"))
        }
        for (prefix in listOf("wg ","np. ","www.inż. ","adres@mgr ","inż.\n","kadr ","mgr Kowalski "))
            check(!PolishAbbreviation.expectsName(prefix)) { prefix }
        check(ReviewScope.parts("To prof. dr hab. inż. Jan Kowalski.").size == 1)
    }

    @Test fun swipeAfterTitleAllowsTheNameOrAnExplicitLowercaseChoice() {
        val (h,info) = liveFixture(contextText = "Rozmawiam z inż. ")
        config.autocapitalisation = true
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.edit_behavior = EditBehaviorOptions(showCaseVariants = true)
        every { ic.getSelectedText(any()) } returns null
        every { ic.commitText(any(),any()) } returns true
        h.handleSwipePredictionResults(listOf("nowak","nowy","nowe"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator)
        verify(exactly = 1) { ic.commitText("Nowak ",1) }
        check(barWords.take(2) == listOf("Nowak","nowak"))
    }

    @Test fun shiftOffOverridesProfessionalTitle() =
        cancelledShiftSwipe("mgr inż. ","Nowak","nowak")

    @Test fun addressTitleUsesOnePeriodAndKeepsTheNameInTheSameSentence() {
        val left = "Ania mieszka przy ul. Mysiej a Ada przy ul. Długiej. Tomek natomiast przy ul. "
        for (word in listOf("św","gen","ks","prof","bł","inż","kpt")) {
            check(PolishAbbreviation.eligible(word))
            check(PolishAbbreviation.typedPeriod(left+word,word))
            check(PolishAbbreviation.typedPeriod("ul.\u00a0"+word,word))
            check(PolishAbbreviation.streetChoices(word,left+word) == listOf("$word.",word))
            check(!PolishAbbreviation.typedPeriod(left+word+".",word))
            val independent = word == "inż" || word == "prof"
            for (prefix in listOf("To jest ", "www.ul. ", "ul.\n"))
                check(PolishAbbreviation.typedPeriod(prefix+word,word) == independent)
            check(!PolishAbbreviation.typedPeriod("www."+word,word))
        }
        check(PolishAbbreviation.streetChoices("gen","To jest gen") == null)
        for (word in listOf("dr","bp","mjr","płk","marsz","ŚW","Mysiej"))
            check(!PolishAbbreviation.addPeriod(word,left))
        check(PolishAbbreviation.streetName(left+"św. ","mikołaja"))
        check(ReviewScope.parts(left+"św. Mikołaja.").size == 2)
    }

    // Run the same delayed empty-prefix check as Android's selection callback.
    private fun syncAfterSwipe(h: SuggestionHandler, info: EditorInfo, position: Int) {
        val sync = objenesis.newInstance(InputCoordinator::class.java)
        val delayed = slot<Runnable>()
        val scheduler = mockk<Handler>(relaxed = true)
        every { scheduler.postDelayed(capture(delayed), any<Long>()) } returns true
        sync.setField("syncHandler",scheduler)
        sync.setField("contextTracker",contextTracker)
        sync.setCursorSyncDelegate(h)
        every { contextTracker.getCurrentWord() } returns ""
        every { contextTracker.getCurrentWordSuffix() } returns ""
        sync.onCursorMoved(position,ic,"pl",info)
        delayed.captured.run()
    }

    private fun checkAddressBarAfterCursorSync(left: String, word: String) {
        var buffer = left
        val (h,info) = liveFixture(contextText = buffer)
        config.autocapitalisation = true
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.smart_punctuation = true
        every { ic.getSelectedText(any()) } returns null
        every { ic.getExtractedText(any(),any()) } returns null
        every { ic.getTextBeforeCursor(any(),any()) } answers { buffer.takeLast(firstArg<Int>()) }
        every { ic.commitText(any(),any()) } answers { buffer += firstArg<CharSequence>().toString(); true }
        every { ic.deleteSurroundingText(any(),0) } answers { buffer = buffer.dropLast(firstArg<Int>()); true }

        // Real dot ownership checks, without constructing the Android view graph.
        val stamps = objenesis.newInstance(KeyEventHandler::class.java)
        val keys = mockk<KeyEventHandler>(relaxed = true)
        h.setField("keyeventhandler",keys)
        every { keys.rememberDot(ic,word,any()) } answers { stamps.rememberDot(ic,word,thirdArg<Int>()) }
        every { keys.dotLength(ic,word) } answers { stamps.dotLength(ic,word) }
        h.handleSwipePredictionResults(listOf(word,"inne","test"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator)
        check(buffer == left + word + ". ") { buffer }
        check(barWords.take(2) == listOf("$word.",word)) { barWords.toString() }
        verify { contextTracker.setLastAutoInsertedWord(word) }
        verify { contextTracker.setLastCommitSource(PredictionSource.SWIPE) }
        every { contextTracker.getLastCommitSource() } returns PredictionSource.SWIPE
        every { contextTracker.getLastAutoInsertedWord() } returns word
        every { contextTracker.wasLastInputSwipe() } returns false
        clearMocks(contextTracker,bar,answers = false)
        syncAfterSwipe(h,info,buffer.length)
        verify(exactly = 0) { contextTracker.clearLastAutoInsertedWord() }
        verify(exactly = 0) { bar.clearSuggestions() }
        check(barWords.take(2) == listOf("$word.",word)) { barWords.toString() }
        h.onSuggestionSelected(word,ic,info,resources,isManualSelection = true)
        check(buffer == left + word + " ") { buffer }
        verify(exactly = 1) { ic.deleteSurroundingText(word.length + 2,0) }
    }

    @Test fun streetAbbreviationSurvivesDelayedCursorSync() =
        checkAddressBarAfterCursorSync("Sklep na ","ul")

    @Test fun saintAbbreviationSurvivesDelayedCursorSync() =
        checkAddressBarAfterCursorSync("Sklep na ul. ","św")

    @Test fun generalAbbreviationSurvivesDelayedCursorSync() =
        checkAddressBarAfterCursorSync("Sklep na ul. ","gen")

    @Test fun dottedTextAloneCannotKeepAStaleSwipeAlive() {
        val h = handler()
        val keys = objenesis.newInstance(KeyEventHandler::class.java)
        h.setField("keyeventhandler",keys)
        every { ic.getSelectedText(any()) } returns null
        every { ic.getTextBeforeCursor(any(),any()) } returns "ul. "
        every { contextTracker.getLastCommitSource() } returns PredictionSource.SWIPE
        every { contextTracker.getLastAutoInsertedWord() } returns "ul"
        syncAfterSwipe(h,noCapsField(),12)
        verify(exactly = 1) { contextTracker.clearLastAutoInsertedWord() }
        verify(exactly = 1) { contextTracker.setLastCommitSource(PredictionSource.UNKNOWN) }
        keys.rememberDot(ic,"ul",-1)
        check(h.verifiedSwipeDotLength(ic,"ul","ul. ") == 4)
        check(h.verifiedSwipeDotLength(ic,"ul","ul! ") == null)
        check(h.verifiedSwipeDotLength(mockk<InputConnection>(relaxed = true),"ul","ul. ") == null)
        every { ic.getSelectedText(any()) } returns "ul"
        check(h.verifiedSwipeDotLength(ic,"ul","ul. ") == null)
    }

    @Test fun swipeAfterStreetInsertsSaintAbbreviationAndCanRemoveItsDot() {
        val left = "Tomek natomiast przy ul. "
        var buffer = left
        val (h,info) = liveFixture(contextText = buffer)
        config.autocapitalisation = true
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.smart_punctuation = true
        val keys = mockk<KeyEventHandler>(relaxed = true)
        h.setField("keyeventhandler",keys)
        every { keys.dotLength(ic,"św") } answers { if (buffer.endsWith("św. ")) 4 else null }
        every { ic.getSelectedText(any()) } returns null
        every { ic.getTextBeforeCursor(any(),any()) } answers { buffer.takeLast(firstArg<Int>()) }
        every { ic.commitText(any(),any()) } answers { buffer += firstArg<CharSequence>().toString(); true }
        every { ic.deleteSurroundingText(any(),0) } answers { buffer = buffer.dropLast(firstArg<Int>()); true }
        h.handleSwipePredictionResults(listOf("św","sw","są"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator)
        check(buffer == left+"św. ") { buffer }
        check(barWords.take(2) == listOf("św.","św")) { barWords.toString() }
        verify(exactly = 1) { keys.rememberDot(ic,"św",any()) }
        every { contextTracker.wasLastInputSwipe() } returns false
        every { contextTracker.getLastCommitSource() } returns PredictionSource.SWIPE
        every { contextTracker.getLastAutoInsertedWord() } returns "św"
        h.onSuggestionSelected("św",ic,info,resources,isManualSelection=true)
        check(buffer == left+"św ") { buffer }
        verify(exactly = 1) { ic.deleteSurroundingText(4,0) }
    }

    @Test fun selectingSaintTitleCommitsOnlyOneDotBeforeTheName() {
        val left = "Tomek natomiast przy ul. "
        var buffer = left+"św"
        val (h,info) = liveFixture(contextText = buffer)
        config.autocapitalisation = true
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.smart_punctuation = true
        every { contextTracker.wasLastInputSwipe() } returns false
        every { contextTracker.getCharsToDeleteForPrediction() } returns (2 to 0)
        every { ic.getSelectedText(any()) } returns null
        every { ic.getTextBeforeCursor(any(),any()) } answers { buffer.takeLast(firstArg<Int>()) }
        every { ic.deleteSurroundingText(2,0) } answers { buffer = buffer.dropLast(2); true }
        every { ic.commitText(any(),any()) } answers { buffer += firstArg<CharSequence>().toString(); true }
        h.onSuggestionSelected("św.",ic,info,resources,isManualSelection=true)
        check(buffer == left+"św. ") { buffer }
        every { contextTracker.wasLastInputSwipe() } returns true
        h.handleSwipePredictionResults(listOf("mikołaja","mikołaju","mikołaj"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator)
        check(buffer == left+"św. Mikołaja ") { buffer }
    }

    @Test fun repeatedPolishChoicesReplaceOneTokenAndSurviveTheEditorEcho() {
        var buffer = "To żaba "
        val (h,info) = liveFixture(contextText = buffer)
        config.word_prediction_enabled = true
        config.herbert_live_enabled = false
        every { ic.getTextBeforeCursor(any(),any()) } answers { buffer.takeLast(firstArg<Int>()) }
        every { ic.getSelectedText(any()) } returns null
        every { ic.getExtractedText(any(),any()) } returns null
        every { ic.commitText(any(),any()) } answers { buffer += firstArg<CharSequence>().toString(); true }
        every { ic.deleteSurroundingText(any(),0) } answers { buffer = buffer.dropLast(firstArg<Int>()); true }
        every { contextTracker.wasLastInputSwipe() } returns false
        every { contextTracker.getLastCommitSource() } returns PredictionSource.SWIPE
        every { contextTracker.getLastAutoInsertedWord() } returns "żaba"
        every { predictor.isInDictionary(any(),false) } answers { firstArg<String>() in setOf("żaba","żabą","żaby") }
        every { bar.getCurrentSuggestions() } answers { barWords }
        barWords = listOf("żaba","żabą","skacze")
        barMetas = listOf(SuggestionOrigin.DICTIONARY_PREFIX,SuggestionOrigin.DICTIONARY_PREFIX,
            SuggestionOrigin.NEXT_WORD).map { SuggestionMeta(it) }
        fun tap(s: String) {
            h.onSuggestionSelected(s,ic,info,resources,isManualSelection = true)
            check(buffer == "To $s ") { buffer }
            check(barWords.first() == s && "skacze" !in barWords) { barWords.toString() }
            check(barWords.size == barScores.size && barWords.size == barMetas.size)
        }
        tap("żabą")
        check(barWords.take(3) == listOf("żabą","żaba","żaby"))
        every { contextTracker.getLastAutoInsertedWord() } returns null
        every { contextTracker.getLastCommitSource() } returns PredictionSource.CANDIDATE_SELECTION
        syncAfterSwipe(h,info,buffer.length)
        verify(exactly = 0) { bar.clearSuggestions() }
        tap("żaby")
        tap("żaba")
        tap("żaba")
        verify(exactly = 3) { ic.deleteSurroundingText(any(),0) }
        buffer = "Jakaś inna żaba "
        check(h.onSuggestionSelected("żabą",ic,info,resources,isManualSelection = true) == null)
        check(buffer == "Jakaś inna żaba ")
        verify(exactly = 3) { ic.commitText(any(),any()) }
    }

    @Test fun tappedTypingCompletionCanBeChangedAgainWithoutDeletingTheOldPrefixTwice() {
        var buffer = "Dwa ges"
        val (h,info) = liveFixture(contextText = buffer)
        config.word_prediction_enabled = true
        config.herbert_live_enabled = false
        every { ic.getTextBeforeCursor(any(),any()) } answers { buffer.takeLast(firstArg<Int>()) }
        every { ic.getSelectedText(any()) } returns null
        every { ic.getExtractedText(any(),any()) } returns null
        every { ic.commitText(any(),any()) } answers { buffer += firstArg<CharSequence>().toString(); true }
        every { ic.deleteSurroundingText(any(),0) } answers { buffer = buffer.dropLast(firstArg<Int>()); true }
        every { contextTracker.wasLastInputSwipe() } returns false
        every { contextTracker.getCurrentWord() } returns "ges"
        every { contextTracker.getCharsToDeleteForPrediction() } returns (3 to 0)
        every { bar.getCurrentSuggestions() } answers { barWords }
        barWords = listOf("gestu","gesty")
        barMetas = barWords.map { SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX) }
        h.onSuggestionSelected("gestu",ic,info,resources,isManualSelection = true)
        check(buffer == "Dwa gestu " && "gesty" in barWords)
        every { contextTracker.getCurrentWord() } returns ""
        h.onSuggestionSelected("gesty",ic,info,resources,isManualSelection = true)
        check(buffer == "Dwa gesty ") { buffer }
        verify(exactly = 1) { ic.deleteSurroundingText(3,0) }
        verify(exactly = 1) { ic.deleteSurroundingText(6,0) }
    }

    @Test fun nearbyEndingAddsOnlyEnabledWordsAndPreservesEarlierChoices() {
        val w = mutableListOf("gestu","testu","testy")
        val s = mutableListOf(100,90,80)
        val m = w.map { SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX) }.toMutableList()
        every { predictor.isInDictionary("gesty",false) } returns true
        every { predictor.isWordDisabled("gesty") } returns true
        PolishSuggestionOrder.adjacentEnding(w,s,m,predictor)
        check("gesty" !in w)
        every { predictor.isWordDisabled("gesty") } returns false
        PolishSuggestionOrder.adjacentEnding(w,s,m,predictor)
        check(w == listOf("gestu","testu","gesty","testy"))
        check(s == listOf(100,90,0,80) && w.size == m.size)
    }

    @Test fun streetNameSwipeAndManualCaseReplacementUseOnlyOneWord() {
        var buffer = "Czy np. Anna mieszka przy ul. "
        val (h,info) = liveFixture(contextText = buffer)
        config.autocapitalisation = true
        config.polish_tiny_v3 = false
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.edit_behavior = EditBehaviorOptions(showCaseVariants = true)
        every { ic.getSelectedText(any()) } returns null
        every { ic.getTextBeforeCursor(any(),any()) } answers { buffer.takeLast(firstArg<Int>()) }
        every { ic.commitText(any(),any()) } answers { buffer += firstArg<CharSequence>().toString(); true }
        every { ic.deleteSurroundingText(any(),0) } answers { buffer = buffer.dropLast(firstArg<Int>()); true }
        h.handleSwipePredictionResults(listOf("mysiej","mniej","myśli"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator)
        check(buffer == "Czy np. Anna mieszka przy ul. Mysiej ") { buffer }
        check(barWords.take(2) == listOf("Mysiej","mysiej")) { barWords.toString() }
        check(barWords.size == barMetas.size && barWords.size == barScores.size)
        check(barMetas[1].preserveExactCase)
        every { contextTracker.wasLastInputSwipe() } returns false
        every { contextTracker.getLastCommitSource() } returns PredictionSource.SWIPE
        every { contextTracker.getLastAutoInsertedWord() } returns "Mysiej"
        h.onSuggestionSelected("mysiej",ic,info,resources,isManualSelection=true)
        check(buffer == "Czy np. Anna mieszka przy ul. mysiej ") { buffer }
        verify(exactly = 1) { ic.deleteSurroundingText(7,0) }
    }

    @Test fun streetTitleDoesNotDependOnTinyOrOnDisplayingCasePairs() {
        val (h,info) = liveFixture(contextText = "Adres: ul. ")
        config.autocapitalisation = true
        config.word_prediction_enabled = true
        config.herbert_live_enabled = false
        config.polish_tiny_v3 = false
        config.edit_behavior = EditBehaviorOptions(showCaseVariants = false)
        every { ic.getSelectedText(any()) } returns null
        every { ic.commitText(any(),any()) } returns true
        h.handleSwipePredictionResults(listOf("leśnej","lesie","las"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator)
        verify(exactly = 1) { ic.commitText("Leśnej ",1) }
    }

    @Test fun streetPrefixesAreBoundedAndTitlesRemainLowercase() {
        for (prefix in listOf("przy ul. ","Adres: ul. ","Ul.\u00a0","ul. gen. ","ul. św. ","ul. dr ")) {
            check(PolishAbbreviation.streetName(prefix,"mysiej")) { prefix }
            val text = prefix + "mysiej "
            val doc = ReviewText(text,text.length,text.length)
            val edit = checkNotNull(PolishAbbreviation.typedStreetEdit(doc,"mysiej"))
            check(edit.text == prefix+"Mysiej " && edit.start == doc.start && edit.end == doc.end)
            check(PolishAbbreviation.typedStreetEdit(doc.copy(start=0),"mysiej") == null)
            check(PolishAbbreviation.typedStreetEdit(doc,"innej") == null)
        }
        for (word in listOf("gen","św","ks","prof","dr","płk","3","III","AGD","eBay"))
            check(!PolishAbbreviation.streetName("przy ul. ",word))
        for (prefix in listOf("W ","Obok np. ","ul. Mysiej ","adres@ul. ","ul.\n","https://ul. ","król. "))
            check(!PolishAbbreviation.streetName(prefix,"mysiej"))
        check(ReviewScope.parts("Mieszkam przy ul. gen. Maczka.").size == 1)
        check(ReviewScope.parts("Mieszkam przy ul. św. Jana.").size == 1)
        check(ReviewScope.parts("To był ul. Potem zniknął.").size == 2)
    }

    @Test fun streetAbbreviationIsPreferredButReviewStillChecksTheContext() {
        for (prefix in listOf("Czy np. Anna mieszka przy ", "Przy ", "Pismo z ", "od ", "do\u00a0", "w Warszawie na ", "W Bydgoszczy na ", "a także na ")) {
            check(PolishAbbreviation.typedPeriod(prefix+"ul","ul"))
            check(PolishAbbreviation.streetChoices("ul",prefix+"ul") == listOf("ul.","ul"))
            check(ReviewScope.parts(prefix+"ul. Mysiej?").size == 1) { prefix }
            check(ReviewScope.parts(prefix+"ul.\u202fMysiej?").size == 1) { prefix }
        }
        for (prefix in listOf("To był ", "Na ", "W ", "Zbudowałem ", "Daleko ", "nieprzy ", "przy\n")) {
            check(PolishAbbreviation.typedPeriod(prefix+"ul","ul"))
            check(PolishAbbreviation.streetChoices("ul",prefix+"ul") == listOf("ul.","ul"))
        }
        check(PolishAbbreviation.streetChoices("Ul","Ul") == listOf("Ul.","Ul"))
        check(!PolishAbbreviation.typedPeriod("UL","UL"))
        check(ReviewScope.parts("Piotr mieszka w Warszawie na ul. Długiej. W Bydgoszczy na ul. Ciasnej a także na ul. Dawnej.").size == 2)
        check(PolishAbbreviation.streetChoices("ul","abc@ul") == null)
        check(!PolishAbbreviation.typedPeriod("przy https://ul","ul"))
        check(!PolishAbbreviation.typedPeriod("przy ul.","ul"))
        check(ReviewScope.parts("To był ul. Potem zniknął.").size == 2)
    }

    @Test fun addressSwipeCommitsOneDotAndOffersThePlainWord() {
        val (h,info) = liveFixture(contextText = "Czy np. Anna mieszka przy ")
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.smart_punctuation = true
        val keys = mockk<KeyEventHandler>(relaxed = true)
        h.setField("keyeventhandler",keys)
        every { keys.dotLength(ic,"ul") } returns 4
        every { ic.getSelectedText(any()) } returns null
        every { ic.commitText(any(),any()) } returns true
        h.handleSwipePredictionResults(listOf("ul","uł","ule"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator)
        verify(exactly = 1) { ic.commitText("ul. ",1) }
        verify(exactly = 1) { ic.commitText(any(),any()) }
        verify(exactly = 1) { keys.rememberDot(ic,"ul",any()) }
        check(barWords.take(2) == listOf("ul.","ul")) { barWords.toString() }
        check(barWords.size == barMetas.size && barWords.size == barScores.size)
    }

    @Test fun preferDottedStreetEvenWithoutCueAndAllowBareNounInOneTap() {
        var buffer = "To był "
        val (h,info) = liveFixture(contextText = buffer)
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.smart_punctuation = true
        val keys = mockk<KeyEventHandler>(relaxed = true)
        h.setField("keyeventhandler",keys)
        every { keys.dotLength(ic,"ul") } answers { if (buffer.endsWith("ul. ")) 4 else null }
        every { ic.getSelectedText(any()) } returns null
        every { ic.getTextBeforeCursor(any(),any()) } answers { buffer.takeLast(firstArg<Int>()) }
        every { ic.commitText(any(),any()) } answers { buffer += firstArg<CharSequence>().toString(); true }
        every { ic.deleteSurroundingText(any(),0) } answers { buffer = buffer.dropLast(firstArg<Int>()); true }
        h.handleSwipePredictionResults(listOf("ul","uł","ule"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator)
        check(buffer == "To był ul. ") { buffer }
        check(barWords.take(2) == listOf("ul.","ul")) { barWords.toString() }
        every { contextTracker.wasLastInputSwipe() } returns false
        every { contextTracker.getLastCommitSource() } returns PredictionSource.SWIPE
        every { contextTracker.getLastAutoInsertedWord() } returns "ul"
        h.onSuggestionSelected("ul",ic,info,resources,isManualSelection=true)
        check(buffer == "To był ul ") { buffer }
        verify(exactly = 1) { ic.deleteSurroundingText(4,0) }
    }

    @Test fun streetNameCanAlsoBeChosenFromSecondaryCandidates() {
        val left = "Piotr mieszka w Warszawie na ul. Długiej. W Bydgoszczy na ul. Ciasnej a także na ul. "
        var buffer = left
        val (h,info) = liveFixture(contextText = buffer)
        config.autocapitalisation = true
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.edit_behavior = EditBehaviorOptions(showCaseVariants = true)
        every { ic.getSelectedText(any()) } returns null
        every { ic.getTextBeforeCursor(any(),any()) } answers { buffer.takeLast(firstArg<Int>()) }
        every { ic.commitText(any(),any()) } answers { buffer += firstArg<CharSequence>().toString(); true }
        every { ic.deleteSurroundingText(any(),0) } answers { buffer = buffer.dropLast(firstArg<Int>()); true }
        h.handleSwipePredictionResults(listOf("danej","dawnej","innej"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator)
        check(barWords.take(3) == listOf("Danej","danej","Dawnej")) { barWords.toString() }
        check(barScores[2] == 170)
        every { contextTracker.wasLastInputSwipe() } returns false
        every { contextTracker.getLastCommitSource() } returns PredictionSource.SWIPE
        every { contextTracker.getLastAutoInsertedWord() } returns "Danej"
        h.onSuggestionSelected("Dawnej",ic,info,resources,isManualSelection=true)
        check(buffer == left+"Dawnej ") { buffer }
    }

    @Test fun sentenceSwipeFinishesAllAlternativesAndCommitsOnlyOnce() {
        val (h,info) = liveFixture(contextText = "Koniec. ")
        config.herbert_live_enabled = false
        config.autocapitalisation = true
        config.word_prediction_enabled = true
        config.swipe_engine_mode = "polish_hybrid"
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        every { ic.getSelectedText(any()) } returns null
        every { ic.getCursorCapsMode(any()) } returns InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        every { predictor.isInDictionary(any(),false) } answers { firstArg<String>() == "którą" }
        every { predictor.isWordDisabled(any()) } returns false
        every { ic.commitText(any(),any()) } returns true
        h.handleSwipePredictionResults(listOf("która","kiedy","gdzie"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator)
        check(barWords.take(4) == listOf("Która","Którą","Kiedy","Gdzie")) { barWords.toString() }
        check(barWords.size == barScores.size && barWords.size == barMetas.size)
        verify(exactly = 1) { ic.commitText("Która ",1) }
        verify(exactly = 1) { ic.commitText(any(),any()) }
    }

    @Test fun lateAlternativesRespectExplicitChoicesAndSpecialChips() {
        val words = mutableListOf("Wróciłem","wróciłem","wróciłam","Łódź","łódź","eBay","III","ul.","raw:test")
        PolishStripCase.finish(words,PolishStripCase.Mode.INITIAL,committed = true)
        check(words == listOf("Wróciłem","wróciłem","Wróciłam","Łódź","łódź","eBay","III","ul.","raw:test"))
        val shifted = mutableListOf("która","którą","kiedy","gdzie")
        PolishStripCase.finish(shifted,PolishStripCase.mode(false,true,false))
        check(shifted == listOf("Która","Którą","Kiedy","Gdzie"))
        PolishStripCase.finish(shifted,PolishStripCase.mode(true,true,true))
        check(shifted == listOf("KTÓRA","KTÓRĄ","KIEDY","GDZIE"))
    }

    @Test fun nameMetadataAppliesToLaterWordsWithoutSpreadingToNeighbours() {
        val provider = LanguageIntelligenceProvider(IntelligencePackageInfo("pl",5,null),setOf("capitalization"),
            mapOf("annę" to LanguageIntelligence("annę",null,
                CapitalizationInfo("Annę",listOf(SurfaceVariant("Annę","title"))),null)))
        val words = mutableListOf("Tomek","widzi","annę","jutro")
        PolishStripCase.finish(words,PolishStripCase.Mode.ORDINARY,provider,committed = true)
        check(words == listOf("Tomek","widzi","Annę","jutro"))
    }

    @Test fun nextWordHasItsOwnCaseEvenOnTheSameStrip() {
        val (h,info) = liveFixture(contextText = "Która ")
        config.herbert_live_enabled = false
        config.autocapitalisation = true
        config.word_prediction_enabled = true
        val words = mutableListOf("jest","będzie")
        h.finishNextWords(words,listOf("Która"),info,appended = true)
        check(words == listOf("jest","będzie"))
        h.capsLockProvider = { true }
        h.finishNextWords(words,listOf("Która"),info,appended = true)
        check(words == listOf("JEST","BĘDZIE"))
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val protectedWords = mutableListOf("hasło")
        h.finishNextWords(protectedWords,listOf("Która"),info,appended = true)
        check(protectedWords.single() == "hasło")
    }

    @Test fun nextWordTapDoesNotReuseCaseFromPreviousWord() {
        val (h,info) = liveFixture(contextText = "Która ")
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        every { contextTracker.getCurrentWord() } returns "Która"
        every { contextTracker.getCharsToDeleteForPrediction() } returns (0 to 0)
        every { bar.getMetaForSuggestion("jest") } returns SuggestionMeta(SuggestionOrigin.NEXT_WORD)
        every { ic.commitText(any(),any()) } returns true
        h.onSuggestionSelected("jest",ic,info,resources,isManualSelection = true)
        verify(exactly = 1) { ic.commitText("jest ",1) }
        verify(exactly = 0) { ic.deleteSurroundingText(any(),any()) }
    }

    @Test fun standaloneSuggestionsFollowSentenceStartAndRespectAutoCapsSetting() {
        val (h,info) = liveFixture(contextText = "Koniec. ")
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        every { ic.getSelectedText(any()) } returns null
        every { ic.getCursorCapsMode(any()) } returns InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        for (auto in listOf(false,true)) {
            config.autocapitalisation = auto
            val words = mutableListOf("kiedy","gdzie")
            h.finishNextWords(words,emptyList(),info,appended = false)
            check(words == if (auto) listOf("Kiedy","Gdzie") else listOf("kiedy","gdzie"))
        }
    }

    @Test fun nextWordsAfterStreetTitleUseTheActualEditorContext() {
        val (h,info) = liveFixture(contextText = "przy ul. św. ")
        config.herbert_live_enabled = false
        config.autocapitalisation = true
        config.word_prediction_enabled = true
        every { ic.getSelectedText(any()) } returns null
        for (appended in listOf(false,true)) {
            val words = mutableListOf("mikołaja","anny")
            h.finishNextWords(words,listOf("ul","św"),info,appended)
            check(words == listOf("Mikołaja","Anny")) { words.toString() }
        }
    }

    @Test fun addressStripPreservesAcronymsTitlesAndTheExplicitLowercaseChoice() {
        val list = mutableListOf("Długiej","długiej","dawnej","gen","św","III","eBay","ks","ul")
        PolishStripCase.finish(list,PolishStripCase.Mode.STREET,committed = true)
        check(list == listOf("Długiej","długiej","Dawnej","gen","św","III","eBay","ks","ul"))
        val next = mutableListOf("ciasnej","dawnej","gen")
        PolishStripCase.finish(next,PolishStripCase.Mode.STREET)
        check(next == listOf("Ciasnej","Dawnej","gen"))
    }

    @Test fun selectingStreetSuggestionReplacesThePartialOnce() {
        var buffer = "Czy np. Anna mieszka przy ul"
        val (h,info) = liveFixture(contextText = buffer)
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.smart_punctuation = true
        every { contextTracker.wasLastInputSwipe() } returns false
        every { contextTracker.getCharsToDeleteForPrediction() } returns (2 to 0)
        every { ic.getSelectedText(any()) } returns null
        every { ic.getTextBeforeCursor(any(),any()) } answers { buffer.takeLast(firstArg<Int>()) }
        every { ic.deleteSurroundingText(2,0) } answers { buffer = buffer.dropLast(2); true }
        every { ic.commitText(any(),any()) } answers { buffer += firstArg<CharSequence>().toString(); true }
        h.onSuggestionSelected("ul.",ic,info,resources,isManualSelection=true)
        check(buffer == "Czy np. Anna mieszka przy ul. ") { buffer }
        verify(exactly = 1) { ic.commitText(any(),any()) }
    }

    @Test fun abbreviationBoundariesAndAddressesStayDistinct() {
        for (word in listOf("np","dot","itp","itd","tj","tzn","tzw","godz","ul")) {
            check(PolishAbbreviation.automatic(word))
            check(PolishAbbreviation.key("Kup $word. ") == word)
        }
        for (word in listOf("im","ust","Dot","kg","dr","min","nr","NP","np."))
            check(!PolishAbbreviation.automatic(word))
        for (s in listOf("np.\n","adres@np. ","www.np. ","3. ","itp... ")) check(PolishAbbreviation.key(s) == null)
        check(PolishAbbreviation.compound("min") == "m.in.")
        check(PolishAbbreviation.compound("pne") == "p.n.e.")
        check(ReviewScope.parts("Kup np. jabłka.").size == 1)
        check(ReviewScope.parts("Pismo dot. zamówienia.").size == 1)
        check(ReviewScope.parts("Papier itp. kupisz tutaj.").size == 1)
        check(ReviewScope.parts("Kupiłem papier itp. Wróciłem.").size == 2)
        check(ReviewScope.parts("Zapytaj np. Annę.").size == 1)
        check(PolishAbbreviation.mask("m.in. example.pl").trim() == "example.pl")
        check(PolishAbbreviation.mask("np.pl") == "np.pl")
        check(!PolishAbbreviation.field(noCapsField().apply { imeOptions = EditorInfo.IME_ACTION_SEARCH }))
        check(!PolishAbbreviation.field(noCapsField().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }))
    }

    @Test fun abbreviationCaseComparesSentenceStartButProtectsNames() {
        val provider = LanguageIntelligenceProvider(IntelligencePackageInfo("pl",5,null),setOf("capitalization"),
            mapOf("annę" to LanguageIntelligence("annę",null,
                CapitalizationInfo("Annę",listOf(SurfaceVariant("Annę","title"))),null)))
        fun choices(word: String, upper: Boolean): List<String> {
            val words = mutableListOf(word,"dom")
            val scores = mutableListOf(110,90)
            val metas = MutableList(2) { SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX) }
            PolishAbbreviation.offerCase(words,scores,metas,provider,upper,false)
            check(words.size == scores.size && words.size == metas.size)
            return words
        }
        check(choices("Annę",false) == listOf("Annę","dom"))
        check(choices("annę",true) == listOf("Annę","dom"))
        check(choices("wróciłem",true).take(2) == listOf("Wróciłem","wróciłem"))
        check(choices("kupisz",false).take(2) == listOf("kupisz","Kupisz"))
        val model = ReviewV5(java.io.File("src/main/assets/pl_tiny/v5.bin").inputStream())
        check(PolishAbbreviation.newSentence("Kupiłem papier, długopisy itp. ",model))
        check(!PolishAbbreviation.newSentence("Papier, długopisy itp. ",model))
        check(!PolishAbbreviation.newSentence("Zapytaj np. ",model))
    }

    private fun cancelledShiftSwipe(before: String, result: String, expected: String) {
        val (h,info) = liveFixture(contextText = before)
        config.herbert_live_enabled = false
        config.autocapitalisation = true
        config.word_prediction_enabled = true
        config.edit_behavior = EditBehaviorOptions(showCaseVariants = true)
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        every { ic.getSelectedText(any()) } returns null
        every { ic.getCursorCapsMode(any()) } returns InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        every { ic.commitText(any(),any()) } returns true
        val keys = mockk<KeyEventHandler>(relaxed = true)
        h.setField("keyeventhandler",keys)
        every { keys.lowerNextWord() } returns true
        h.handleSwipePredictionResults(listOf(result,"Kiedy","Gdzie"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator)
        verify(exactly = 1) { ic.commitText("$expected ",1) }
        verify(exactly = 1) { keys.suggestionCommitted("$expected ") }
        check(barWords.first() == expected && "kiedy" in barWords) { barWords.toString() }
        check(barWords.size == barScores.size && barWords.size == barMetas.size)
    }

    @Test fun shiftOffOverridesStaleSentenceCapitalAndName() =
        cancelledShiftSwipe("Koniec. ","Anna","anna")

    @Test fun shiftOffOverridesStreetCapital() =
        cancelledShiftSwipe("Sklep na ul. ","Dawnej","dawnej")

    @Test fun shiftOffOverridesEllipsisCapital() =
        cancelledShiftSwipe("Tak… ","ciekawe","ciekawe")

    @Test fun automaticStreetShiftAllowsTypedTitlesToStayLowercase() {
        check(PolishAbbreviation.automaticTitle("Św") == "św")
        check(PolishAbbreviation.automaticTitle("Gen") == "gen")
        for (word in listOf("ŚW","Mysiej","Anna","Świętej","UL"))
            check(PolishAbbreviation.automaticTitle(word) == null)
    }

    @Test fun okIsAmbiguousWithoutChangingTheAutomaticDotList() {
        val info = capSentencesField()
        check(!PolishAbbreviation.automatic("ok"))
        for (text in listOf("Teraz jest ok. ","OK. ","Już było Ok. ","Wszystko ok. ","No... ","No… ")) {
            check(PolishAbbreviation.startsSentence(text,info)) { text }
            check(!PolishAbbreviation.startsSentence(text,noCapsField()))
        }
        for (text in listOf("Za ok. ","Potrzebuję ok. ","Zapytaj np. ","ul. ","3.4 ","No.. ",
            "https://example.pl/... ","www.example.pl... ","nazwa@example.pl… ")) {
            check(!PolishAbbreviation.startsSentence(text,info)) { text }
        }
        check(!PolishAbbreviation.startsSentence("No...",info))
        check(PolishAbbreviation.startsSentence("No...",info,allowAdjacent = true))
    }

    private fun pauseSwipe(before: String, word: String, expected: String, alternative: String?,
                           editorCaps: Int = 0, auto: Boolean = true) {
        val (h,info) = liveFixture(contextText = before)
        config.herbert_live_enabled = false
        config.polish_tiny_v3 = false
        config.autocapitalisation = auto
        config.word_prediction_enabled = true
        config.edit_behavior = EditBehaviorOptions(showCaseVariants = alternative != null)
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        every { ic.getSelectedText(any()) } returns null
        every { ic.getCursorCapsMode(any()) } returns editorCaps
        every { ic.commitText(any(),any()) } returns true
        h.handleSwipePredictionResults(listOf(word,"dalej","jutro"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator)
        val space = if (before.last().isWhitespace()) "" else " "
        verify(exactly = 1) { ic.commitText("$space$expected ",1) }
        check(barWords.first() == expected) { barWords.toString() }
        if (alternative != null) {
            check(barWords[1] == alternative && barMetas[1].preserveExactCase) { barWords.toString() }
        } else check(barWords.count { it.equals(expected,true) } == 1)
        check(barScores.size == barWords.size && barMetas.size == barWords.size)
        val next = mutableListOf(word)
        h.finishNextWords(next,emptyList(),info,appended = false)
        check(next.single() == expected) { next.toString() }
    }

    @Test fun replyOkStartsANewSentenceAndKeepsLowercaseWithinReach() =
        pauseSwipe("Teraz jest ok. ","co","Co","co")

    @Test fun approximationOverridesStaleCapsAndOffersTitleCase() =
        pauseSwipe("Będę za ok. ","godzinę","godzinę","Godzinę",InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)

    @Test fun threePeriodsCanStartANewSentenceBeforeTheSwipeAddsASpace() =
        pauseSwipe("Nie wiem...","ciekawe","Ciekawe","ciekawe")

    @Test fun ellipsisWorksWithoutCasePairsOrTiny() =
        pauseSwipe("Nie wiem… ","ciekawe","Ciekawe",null)

    @Test fun ellipsisRespectsDisabledAutoCaps() =
        pauseSwipe("Nie wiem... ","ciekawe","ciekawe",null,auto = false)

    @Test fun abbreviationCanOverrideStaleCapsAndKeepCaseCorrectionNextToSwipe() {
        val (h,info) = liveFixture(contextText = "Papier, długopisy itp. ")
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.autocapitalisation = true
        config.edit_behavior = EditBehaviorOptions(showCaseVariants = true)
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        every { ic.getSelectedText(any()) } returns null
        every { ic.getCursorCapsMode(any()) } returns InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        every { ic.commitText(any(),any()) } returns true
        h.handleSwipePredictionResults(listOf("kupisz","kopisz","napisz"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator)
        check(barWords.take(2) == listOf("kupisz","Kupisz")) { barWords.toString() }
        check(barMetas[1].preserveExactCase)
        verify(exactly = 1) { ic.commitText("kupisz ",1) }
    }

    @Test fun abbreviationAddsDotWithTheGestureInOneCommit() {
        val (h,info) = liveFixture(contextText = "Kup ")
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.smart_punctuation = true
        every { ic.getSelectedText(any()) } returns null
        every { ic.commitText(any(),any()) } returns true
        h.handleSwipePredictionResults(listOf("np","na","no"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator)
        verify(exactly = 1) { ic.commitText("np. ",1) }
        verify(exactly = 1) { ic.commitText(any(),any()) }
    }

    @Test fun polishKeepActionNeverSavesUntilTheSeparatePlusTap() {
        val (h,info) = liveFixture(contextText = "kottt")
        config.word_prediction_enabled = true
        config.autocorrect_enabled = true
        config.show_exact_typed_word = false
        val ctx = mockk<android.content.Context>(relaxed = true)
        h.setField("context", ctx)
        h.setField("pendingTypedWord", "kottt")
        every { ic.getSelectedText(0) } returns null
        every { ic.commitText(" ",1) } answers {
            every { ic.getTextBeforeCursor(any(),any()) } returns "kottt "
            val after = objenesis.newInstance(ExtractedText::class.java).apply {
                selectionStart = 6
                selectionEnd = 6
                startOffset = 0
            }
            every { ic.getExtractedText(any(),any()) } returns after
            true
        }
        every { predictor.isInDictionary("kottt",false) } returns false
        every { dictionary.addUserWord("kottt") } returns true
        val originalAdd = Suggestion.ExactAdd("kottt").wire
        val words = listOf("kottt","kott",originalAdd,"koty")
        check(h.showTypedChoice(ic,info,"kottt","kott",words,listOf(4,3,2,1),
            words.map { SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX) }))
        check(barWords == listOf("kott","kottt","koty")) { barWords.toString() }
        check(barMetas.map { it.typedChoice } == listOf(TypedChoice.CORRECT,TypedChoice.KEEP,null))
        h.onSuggestionSelected("kottt",ic,info,resources,true)
        verify(exactly = 1) { ic.commitText(" ",1) }
        verify(exactly = 0) { ic.deleteSurroundingText(any(),any()) }
        verify(exactly = 0) { dictionary.addUserWord(any()) }
        verify(exactly = 0) { predictor.addWordToContext(any(),any()) }
        check(barWords == listOf(originalAdd)) { barWords.toString() }
        h.onSuggestionSelected(originalAdd,ic,info,resources,true)
        verify(exactly = 1) { dictionary.addUserWord("kottt") }
    }

    @Test fun polishVetoDoesNotTouchADifferentEditorOrTechnicalToken() {
        val (h,info) = liveFixture(contextText = "kottt")
        h.setField("pendingTypedWord", "kottt")
        config.word_prediction_enabled = true
        config.autocorrect_enabled = true
        every { ic.getSelectedText(0) } returns null
        fun show() = h.showTypedChoice(ic,info,"kottt","kot",emptyList(),emptyList(),emptyList())
        check(show())
        val other = mockk<InputConnection>(relaxed = true)
        h.onSuggestionSelected("kottt",other,info,resources,true)
        verify(exactly = 0) { other.commitText(any(),any()) }
        verify(exactly = 0) { dictionary.addUserWord(any()) }
        every { ic.getTextBeforeCursor(any(),any()) } returns "https://kottt"
        check(!show())
    }

    @Test fun liveReviewOnlyChangesPunctuation() {
        val model = PolishReview.punctuation(
            java.io.File("src/main/assets/pl_tiny/review.bin").inputStream(),
            java.io.File("src/main/assets/pl_tiny/v5.bin").inputStream())
        for ((s, expected) in listOf(
            "Kiedy będziesz w domu" to "Kiedy będziesz w domu",
            "Kiedy będziesz w domu." to "Kiedy będziesz w domu?",
            "Nie wiem kiedy będziesz w domu" to "Nie wiem, kiedy będziesz w domu",
            "Rozmawiam z moja żoną." to "Rozmawiam z moja żoną.",
            "wiem,, że tak." to "wiem, że tak."
        )) {
            val edits = model.suggest(ReviewScope(0, s, true))
            check(edits.all { it.kind in setOf(ReviewKind.COMMA, ReviewKind.DELETE, ReviewKind.TERMINAL) })
            check(ReviewText(s,s.length,s.length).edit(edits).text == expected) { edits.toString() }
        }
    }

    @Test fun systemEndingsReturnWholeWordsInUtf16WithoutPunctuation() {
        val model = java.io.File("src/main/assets/pl_tiny/review.bin").inputStream().use { PolishReview.endings(it) }
        val text = "Rozmawiam z moja żoną."
        val spans = PolishSpellText.spans(text)
        val fix = PolishSpellText.endingWords(text, spans, model)
        check(fix == mapOf(text.indexOf("moja") to "moją")) { fix.toString() }
        check(PolishSpellText.endingWords(text, emptyList(), model).isEmpty())
        check(PolishSpellText.endingWords(text.padEnd(1025), spans, model).isEmpty())
        check(model.suggest(ReviewScope(0, "wiem,, że tak.", true)).none { it.kind != ReviewKind.SPELLING })
    }

    private fun reviewModel() = java.io.File("src/main/assets/pl_tiny/review.bin").inputStream()
        .use { PolishReview.load(it) }

    @Test fun reviewChangesAreIndependentAndCursorFollowsInsertion() {
        val s = "nie wiem który to numer."
        val doc = ReviewText(s,s.length,s.length)
        val edits = reviewModel().suggest(ReviewScope.of(doc,false,true)!!)
        assertWithMessage("whole").that(doc.edit(edits)).isEqualTo(ReviewText("Nie wiem, który to numer.",25,25))
        assertWithMessage("single").that(doc.edit(edits.filter { it.kind == ReviewKind.COMMA }).text)
            .isEqualTo("nie wiem, który to numer.")
        assertWithMessage("unchanged").that(doc.edit(emptyList())).isEqualTo(doc)
    }

    @Test fun reviewKeepsUnfinishedSentenceAndSelection() {
        val s = "Rozmawiam z moja żoną. Dalej"
        val doc = ReviewText(s,s.length,s.length)
        val m = reviewModel()
        val scope = ReviewScope.of(doc,false,true)!!
        assertWithMessage("finished only").that(scope.text).isEqualTo("Rozmawiam z moja żoną.")
        assertWithMessage("ending").that(doc.edit(m.suggest(scope)).text).isEqualTo("Rozmawiam z moją żoną. Dalej")
        val selected = doc.copy(start = 12,end = 16)
        assertWithMessage("selection").that(ReviewScope.of(selected,true,false)?.text).isEqualTo("moja")
        assertWithMessage("manual only").that(ReviewScope.of(selected,false,true)).isNull()
        val duplicate = ReviewText("Wiem,, że tak.",0,0)
        assertWithMessage("duplicate").that(duplicate.edit(m.suggest(ReviewScope.of(duplicate,true,false)!!)).text)
            .isEqualTo("Wiem, że tak.")
    }

    @Test fun reviewReplacesExactRangeWithoutIntermediateSelection() {
        val old = ReviewText("Wiem że tak.",12,12)
        val new = ReviewText("Wiem, że tak.",13,13)
        val edit = ReviewEditor.range(old.text,new.text)
        assertWithMessage("insertion").that(edit).isEqualTo(ReviewEditor.Range(4,4,","))
        assertWithMessage("undo").that(ReviewEditor.range(new.text,old.text))
            .isEqualTo(ReviewEditor.Range(4,5,""))
        every { ic.replaceText(4,4,",",1,null) } returns true
        assertWithMessage("sent").that(ReviewEditor.replace(ic,edit,new)).isTrue()
        verify(exactly = 1) { ic.replaceText(4,4,",",1,null) }
        verify(exactly = 1) { ic.setSelection(13,13) }
        verify(exactly = 0) { ic.getSelectedText(any()) }
        verify(exactly = 1) { ic.endBatchEdit() }
        assertWithMessage("buffered").that(ReviewEditor.status(old,new,old)).isEqualTo(ReviewEditor.Status.WAIT)
        assertWithMessage("unavailable").that(ReviewEditor.status(old,new,null)).isEqualTo(ReviewEditor.Status.WAIT)
        assertWithMessage("applied").that(ReviewEditor.status(old,new,new)).isEqualTo(ReviewEditor.Status.APPLIED)
        assertWithMessage("new typing").that(ReviewEditor.status(old,new,old.copy(text="Inne.")))
            .isEqualTo(ReviewEditor.Status.CONFLICT)
    }

    @Test fun reviewRejectedCommandDoesNotMoveCursor() {
        every { ic.replaceText(any(),any(),any(),any(),any()) } returns false
        val new = ReviewText("Moją",4,4)
        val range = ReviewEditor.range("Moja",new.text)
        assertWithMessage("letter").that(range).isEqualTo(ReviewEditor.Range(3,4,"ą"))
        assertWithMessage("refused").that(ReviewEditor.replace(ic,range,new)).isFalse()
        verify(exactly = 0) { ic.setSelection(any(),any()) }
        verify(exactly = 1) { ic.endBatchEdit() }
    }

    private fun v5Model() = java.io.File("src/main/assets/pl_tiny/review.bin").inputStream()
        .use { PolishReview.load(it,ReviewV5(java.io.File("src/main/assets/pl_tiny/v5.bin").inputStream())) }

    @Test fun v5NeverCompletesAnOpenSentenceAndPreservesCursor() {
        val m = v5Model()
        for ((s,expect) in listOf(
            "Kiedy będziesz w domu" to "Kiedy będziesz w domu",
            "Nie wiem kiedy będziesz w domu" to "Nie wiem, kiedy będziesz w domu",
            "Czy ktoś może mi pomóc " to "Czy ktoś może mi pomóc ",
            "Czy ktoś może mi pomóc?" to "Czy ktoś może mi pomóc?"
        )) {
            val doc = ReviewText(s,s.length,s.length)
            val scope = ReviewScope.paused(doc)!!
            check(m.suggest(scope).none { it.kind == ReviewKind.TERMINAL })
            val after = doc.edit(m.suggest(scope))
            check(after == ReviewText(expect,expect.length,expect.length)) { after.toString() }
        }
        check(m.suggest(ReviewScope(0,"Myślę że",true)).none { it.kind == ReviewKind.TERMINAL })
    }

    @Test fun strongQuestionEvidenceDoesNotChangeThePronoun() {
        val m = v5Model()
        for (word in listOf("mi","mu","nam","jej","im","ci","wam")) {
            val value = "Czy ktoś może $word pomóc"
            val doc = ReviewText(value,value.length,value.length)
            val other = if (word=="mi") "mu" else "mi"
            val gesture = ReviewGesture(word,listOf(other),mapOf(
                word to SwipeEvidence(250,300),other to SwipeEvidence(250,310)))
            val pass = ReviewPass(mapOf("Czy ktoś może ".length to gesture))
            val edits = m.suggest(ReviewScope.paused(doc)!!,pass)
            check(doc.edit(edits).text == value) { "$value $edits" }
        }
    }

    @Test fun v5AlternativeNeedsMatchingSwipeAndRightContext() {
        val m = v5Model()
        val scope = ReviewScope(0,"Nie wiec co to znaczy",true)
        val g = ReviewGesture("wiec",listOf("wiem"),mapOf(
            "wiec" to SwipeEvidence(333,410), "wiem" to SwipeEvidence(250,360)))
        fun suggestions(s: ReviewScope, p: Int) = m.suggest(s,ReviewPass(mapOf(p to g))).filter { it.kind == ReviewKind.ALTERNATIVE }
        check(suggestions(scope,4).single().replacement == "wiem")
        for (weak in listOf(SwipeEvidence(83,360), SwipeEvidence(250,10), SwipeEvidence(0,0))) {
            val rejected = g.copy(scores=g.scores + ("wiem" to weak))
            check(m.suggest(scope,ReviewPass(mapOf(4 to rejected))).none { it.kind == ReviewKind.ALTERNATIVE })
        }
        check(m.suggest(scope,ReviewPass(mapOf(4 to g.copy(scores=emptyMap())))).none {
            it.kind == ReviewKind.ALTERNATIVE
        })
        check(suggestions(scope,3).isEmpty())
        check(suggestions(scope.copy(text="Nie wiec"),4).isEmpty())
        check(suggestions(scope.copy(text="Nie wiem co to znaczy"),4).isEmpty())
        check(m.suggest(scope).none { it.kind == ReviewKind.ALTERNATIVE })
    }

    @Test fun reviewDuringPauseIncludesUnfinishedSentenceWithoutAddingAPeriod() {
        val model = reviewModel()
        val prefix = "Rozmawiam z moją żoną. "
        for (start in listOf("",prefix)) for (tail in listOf(""," ",".")) {
            val value = start+"Szybkość jest dobra a interpunkcja całkiem dobra"+tail
            val doc = ReviewText(value,value.length,value.length)
            val scope = ReviewScope.paused(doc)!!
            val hit = model.latest(scope,emptySet())!!
            val fixed = doc.edit(hit.second)
            assertWithMessage(value).that(fixed.text).isEqualTo(value.replace("dobra a","dobra, a"))
            assertWithMessage("fixed").that(model.latest(ReviewScope.paused(fixed)!!,emptySet())).isNull()
            assertWithMessage("selection").that(ReviewScope.paused(doc.copy(start=0))).isNull()
        }
        assertWithMessage("blank").that(ReviewScope.paused(ReviewText(" ",1,1))).isNull()
    }

    @Test fun reviewSignalSurvivesLaterSentencesAndClearsAfterManualFix() {
        val model = reviewModel()
        fun completed(s: String) = ReviewScope.completed(ReviewText(s,s.length,s.length))
        val first = "Szybkość jest dobra a interpunkcja całkiem dobra."
        val rest = " Rozmawiam z moją żoną. Nie wiem, który to numer. Dalej"
        val scope = completed(first+rest)!!
        val found = model.latest(scope,emptySet())!!
        assertWithMessage("retains earlier warning").that(found.first.text).isEqualTo(first)
        assertWithMessage("dismissed").that(model.latest(scope,setOf(found.first))).isNull()
        val fixed = first.replace("dobra a","dobra, a")+rest
        assertWithMessage("manual edit").that(model.latest(completed(fixed)!!,emptySet())).isNull()
        assertWithMessage("unfinished").that(completed("Nie wiem który")).isNull()
        assertWithMessage("abbreviation").that(completed("To np.")).isNull()
    }

    @Test fun commaCanUseDictionaryOnlySpelling() {
        every { predictor.isInDictionary("że", false) } returns true
        zeSwipe("Myślę, ", listOf("ze", "we"))
        verify(exactly = 1) { ic.commitText("że ", 1) }
        assertWithMessage("dictionary fallback").that(barWords.take(2)).containsExactly("że", "ze").inOrder()
    }

    @Test fun privateDisabledAndNeutralZeStayUnchanged() {
        every { predictor.isInDictionary("że", false) } returns true
        zeSwipe("Wiem, ", listOf("ze", "że"), allowed = false)
        zeSwipe("Idę ", listOf("ze", "że"))
        every { predictor.isWordDisabled("że") } returns true
        zeSwipe("Wiem, ", listOf("ze", "we"))
        verify(exactly = 3) { ic.commitText("ze ", 1) }
    }

    @Test fun zeContextStopsAtNewlineAndSupportsBothSpellings() {
        for (prefix in listOf("Wiem,", "Sądzę,\u00a0", "Mimo ", "pomimo ", "chyba ", "Dlatego ")) {
            assertWithMessage(prefix).that(PolishSuggestionOrder.zeAfter(prefix)).isEqualTo("że")
        }
        for (prefix in listOf("Wiem,\n", "bezpośrednio ", "chyba", "bez ")) {
            assertWithMessage(prefix).that(PolishSuggestionOrder.zeAfter(prefix)).isNull()
        }
        zeSwipe("Wracam ", listOf("że", "ze"))
        verify(exactly = 1) { ic.commitText("ze ", 1) }
    }

    @Test fun optionalCasePickerMovesScoresWithWordsOnlyInAllowedFields() {
        every { dictionary.getCurrentLanguage() } returns "pl"
        config.swipe_engine_mode = "polish_hybrid"
        config.word_prediction_enabled = true
        config.polish_case_ranking = true
        config.herbert_live_enabled = false
        every { ic.getTextBeforeCursor(48, 0) } returns "Idę do "
        var picks = 0
        fun swipeInField(allowed: Boolean) {
            val h = handler()
            h.setFieldPersonalizedLearningAllowed(allowed)
            h.handleSwipePredictionResults(listOf("praca", "pracy", "prawda"),
                listOf(100, 80, 60), ic, noCapsField(), resources, false, false, inputCoordinator,
                polishCasePicker = { _, _, _ -> picks++; 1 })
        }
        swipeInField(true)
        assertWithMessage("approved slot").that(barWords).containsExactly("pracy", "praca", "prawda").inOrder()
        assertWithMessage("aligned scores").that(barScores).containsExactly(80, 100, 60).inOrder()
        swipeInField(false)
        config.polish_case_ranking = false
        swipeInField(true)
        assertWithMessage("blocked in private field and when off").that(picks).isEqualTo(1)
        assertWithMessage("unaltered order").that(barWords.first()).isEqualTo("praca")
    }

    @Test fun correctedPolishSwipeLeadsTheStripAndKeepsTheOriginalWithItsScore() {
        every { dictionary.getCurrentLanguage() } returns "pl"
        config.swipe_final_autocorrect_enabled = true
        every { predictor.autoCorrect("praca") } returns "pracą"
        handler().handleSwipePredictionResults(listOf("praca", "pralka", "prawda", "pracą"),
            listOf(100, 90, 80, 70), ic, noCapsField(), resources, false, false, inputCoordinator)
        verify { ic.commitText("pracą ", 1) }
        assertWithMessage("committed spelling first").that(barWords)
            .containsExactly("pracą", "praca", "pralka", "prawda").inOrder()
        assertWithMessage("scores follow the displayed words").that(barScores)
            .containsExactly(70, 100, 90, 80).inOrder()
    }

    @Test fun swipeCommitsWhileFeedbackOccupiesTheSuggestionStrip() {
        every { bar.setSuggestionsWithScores(any(), any(), any()) } just Runs
        every { bar.getTopSuggestion() } returns null
        every { ic.getCursorCapsMode(any()) } returns 0
        swipe(noCapsField())
        verify(exactly = 1) { ic.commitText("bowie ", 1) }
    }

    @Test
    fun midSentenceTheSwipeCommitStaysLowercase() {
        every { ic.getCursorCapsMode(any()) } returns 0

        swipe(capSentencesField())

        verify { ic.commitText("bowie ", 1) }
    }

    @Test
    fun withAutocapDisabledTheSentenceStartSwipeStaysLowercase() {
        config.autocapitalisation = false
        every { ic.getCursorCapsMode(any()) } returns InputType.TYPE_TEXT_FLAG_CAP_SENTENCES

        swipe(capSentencesField())

        verify { ic.commitText("bowie ", 1) }
    }

    @Test
    fun aFieldWithoutCapFlagsIsNeverQueriedAndStaysLowercase() {
        // Mirrors Autocapitalisation.started(): capsMode == 0 disables the feature outright,
        // so a misbehaving editor's getCursorCapsMode can never flip the casing.
        swipe(noCapsField())

        verify(exactly = 0) { ic.getCursorCapsMode(any()) }
        verify { ic.commitText("bowie ", 1) }
    }

    // ------------------------------------------------- explicit shift still wins

    @Test
    fun capsLockStillUppercasesTheWholeWord() {
        every { ic.getCursorCapsMode(any()) } returns 0

        swipe(capSentencesField(), shiftLocked = true)

        verify { ic.commitText("BOWIE ", 1) }
    }

    @Test
    fun aLatchedShiftStillCapitalizesWithoutConsultingTheCursor() {
        swipe(capSentencesField(), shiftActive = true)

        verify { ic.commitText("Bowie ", 1) }
    }

    @Test
    fun sourceVariantsAutoInsertPrimaryAndLowercaseTapReplacesItExactly() {
        val provider = javaClass.getResource("/language-intelligence-trial.json")!!.openStream().reader().use {
            tribixbite.cleverkeys.langpack.IntelligenceJson.parse(it, "pl", 3, setOf("capitalization"))
        }
        every { dictionary.getCurrentLanguage() } returns "pl"
        every { dictionary.getLanguageIntelligenceProvider("pl") } returns provider
        every { ic.getCursorCapsMode(any()) } returns InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val handler = handler()
        handler.handleSwipePredictionResults(listOf("łódź", "lód"), listOf(100, 80), ic,
            capSentencesField(), resources, false, false, inputCoordinator)
        assertWithMessage("source case alternatives do not displace the other decoded word")
            .that(barWords.take(3)).containsExactly("Łódź", "Lód", "łódź").inOrder()
        verify { ic.commitText("Łódź ", 1) }

        every { contextTracker.getLastCommitSource() } returns PredictionSource.SWIPE
        every { contextTracker.getLastAutoInsertedWord() } returns "Łódź"
        every { contextTracker.getCurrentWord() } returns "Łódź"
        every { ic.getTextBeforeCursor(any(), any()) } returns "Łódź "
        handler.onSuggestionSelected("łódź", ic, capSentencesField(), resources, isManualSelection = true)
        verify { ic.deleteSurroundingText(5, 0) }
        verify { ic.commitText("łódź ", 1) }
    }

    // ----------------------------------------------- complete swipe spacing path

    /** Surrounding text changes immediately on commits, as in an ordinary editor. */
    private fun editorBuffer(initial: String): StringBuilder {
        val text = StringBuilder(initial)
        every { ic.getTextBeforeCursor(any(), any()) } answers {
            text.toString().takeLast(firstArg<Int>())
        }
        every { ic.commitText(any(), any()) } answers {
            text.append(firstArg<CharSequence>())
            true
        }
        every { contextTracker.getCurrentWordLength() } returns 3
        every { contextTracker.getCurrentWord() } returns "hel"
        return text
    }

    @Test fun newSwipeDoesNotInheritCapitalFromPreviousTrackedWord() {
        config.auto_space_before_suggestion = true
        val text = editorBuffer("Praca do ")
        every { contextTracker.getCurrentWord() } returns "Praca"
        every { contextTracker.getCurrentWordLength() } returns 5
        every { dictionary.getCurrentLanguage() } returns "pl"
        handler().handleSwipePredictionResults(listOf("praca", "pracą"), listOf(100, 90),
            ic, noCapsField(), resources, false, false, inputCoordinator)
        assertWithMessage("new word has its own case").that(text.toString()).isEqualTo("Praca do praca ")
        assertWithMessage("bar agrees").that(barWords.first()).isEqualTo("praca")
    }

    @Test
    fun swipeAfterTypedWordAddsItsSeparatorInTheSameCommit() {
        config.auto_space_before_suggestion = true
        val text = editorBuffer("hel")

        swipe(noCapsField())

        assertWithMessage("preserve typed text and apply shared before/after preferences")
            .that(text.toString()).isEqualTo("hel bowie ")
        verify(exactly = 1) { ic.commitText(" bowie ", 1) }
        verify(exactly = 0) { ic.commitText(" ", 1) }
    }

    @Test
    fun swipeAfterTypedWordRespectsDisabledLeadingSpace() {
        config.auto_space_before_suggestion = false
        val text = editorBuffer("hel")

        swipe(noCapsField())

        assertWithMessage("the full swipe wrapper must not override the before preference")
            .that(text.toString()).isEqualTo("helbowie ")
        verify(exactly = 0) { ic.commitText(" ", 1) }
    }

    @Test
    fun searchSwipeAfterTypedWordUsesConfiguredSeparators() {
        config.auto_space_before_suggestion = true
        val text = editorBuffer("hel")
        val field = noCapsField().apply { imeOptions = EditorInfo.IME_ACTION_SEARCH }

        swipe(field)

        assertWithMessage("search swipe applies the configured leading and trailing spaces")
            .that(text.toString()).isEqualTo("hel bowie ")
        verify(exactly = 0) { ic.commitText(" ", 1) }
    }

    @Test fun swipeCompletesBareWwwHostInAnOrdinaryTextField() {
        config.auto_space_before_suggestion = true
        val text = editorBuffer("www.chatgpt.")
        handler().handleSwipePredictionResults(listOf("com"), listOf(100), ic, noCapsField(),
            resources, false, false, inputCoordinator)
        assertWithMessage("domain completion attaches at the second dot").that(text.toString())
            .isEqualTo("www.chatgpt.com")
    }

    @Test fun swipeContinuesAddressAfterPeriodWithoutLeadingSpace() {
        config.auto_space_before_suggestion = true
        val text = editorBuffer("adres.")
        val field = noCapsField().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        swipe(field)
        assertWithMessage("a swipe continues the domain label").that(text.toString()).isEqualTo("adres.bowie ")
    }

    @Test
    fun optedInPasswordSwipeAfterTypedWordUsesConfiguredSeparators() {
        config.auto_space_before_suggestion = true
        config.swipe_on_password_fields = true
        val text = editorBuffer("hel")
        val field = noCapsField().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        swipe(field)

        assertWithMessage("explicitly enabled password swipe uses configured word separators")
            .that(text.toString()).isEqualTo("hel bowie ")
        verify(exactly = 0) { ic.commitText(" ", 1) }
    }

    @Test
    fun staleTrackedWordDoesNotDuplicateAnExistingEditorSpace() {
        config.auto_space_before_suggestion = true
        val text = editorBuffer("hel ")

        swipe(noCapsField())

        assertWithMessage("actual editor whitespace wins over stale tracked typing")
            .that(text.toString()).isEqualTo("hel bowie ")
        verify(exactly = 0) { ic.commitText(" ", 1) }
    }

    @Test
    fun numberEndingPeriodAndNextSwipeWordStartASentence() {
        config.auto_space_before_suggestion = true
        val text = editorBuffer("Mam 3.")
        every { ic.getCursorCapsMode(any()) } returns 0

        swipe(capSentencesField())

        assertWithMessage("the separator is decided after casing, so a next-word swipe needs the boundary fallback")
            .that(text.toString()).isEqualTo("Mam 3. Bowie ")
    }

    @Test
    fun decimalNumberBeforeSwipeDoesNotCapitalizeTheWord() {
        config.auto_space_before_suggestion = true
        val text = editorBuffer("Mam 3.4")
        every { ic.getCursorCapsMode(any()) } returns 0

        swipe(capSentencesField())

        assertWithMessage("the decimal's internal period is not sentence punctuation")
            .that(text.toString()).isEqualTo("Mam 3.4 bowie ")
    }

    @Test
    fun numericBoundaryRespectsSearchSpacingAndAutocap() {
        config.auto_space_before_suggestion = true
        config.autocapitalisation = false
        val text = editorBuffer("3.")
        swipe(capSentencesField())
        assertWithMessage("disabled autocap stays disabled").that(text.toString()).isEqualTo("3. bowie ")

        config.autocapitalisation = true
        val searchText = editorBuffer("3.")
        swipe(capSentencesField().apply { imeOptions = EditorInfo.IME_ACTION_SEARCH })
        assertWithMessage("search keeps a swipe adjacent to the period and preserves lowercase")
            .that(searchText.toString()).isEqualTo("3.bowie ")
    }

    @Test fun shortHintIsOptionalAndNeverReplacesThePreviousSwipeOnAnEmptyResult() {
        val (h, info) = liveFixture()
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.swipe_engine_mode = "polish_hybrid"
        every { predictor.isInDictionary("po", false) } returns true
        every { predictor.isWordDisabled("po") } returns false
        h.handleSwipePredictionResults(emptyList(), emptyList(), ic, info, resources,
            false, false, inputCoordinator, shortPolishHint = "po")
        check(barWords == listOf("po") && barMetas.single().origin == SuggestionOrigin.NEXT_WORD)
        verify(exactly = 0) { ic.commitText(any(), any()) }
        every { predictor.isWordDisabled("po") } returns true
        h.handleSwipePredictionResults(emptyList(), emptyList(), ic, info, resources,
            false, false, inputCoordinator, shortPolishHint = "po")
        verify { bar.clearSuggestions() }
    }

    private fun observationAt(start: Char, end: Char): GestureEndpoints {
        val keys = ArrayList<SwipeKey>()
        listOf("qwertyuiop","asdfghjkl","zxcvbnm").forEachIndexed { row, labels ->
            labels.forEachIndexed { col, ch ->
                keys.add(SwipeKey(keys.size,ch.toString(),(col+0.5f+row*0.5f)/10f,
                    (row+0.5f)/4f,0.1f,0.25f,row,col,true))
            }
        }
        val a = keys.single { it.label.single() == start }
        val b = keys.single { it.label.single() == end }
        return GestureEndpoints(keys,a.cx,a.cy,b.cx,b.cy,0)
    }

    @Test fun shadowRanksBeforeFeedbackAndLearnsOnlyTheFinalChoice() {
        val points = observationAt('g','u')
        val model = GestureProfile()
        val slate = listOf("gestu","gesty","test","żaba")
        fun trial() = checkNotNull(GestureTrial.create(points,"gestu",slate,model))
        repeat(5) {
            val t = trial()
            check(!t.choose("test"))
            check(t.choose("gesty"))
            t.settle(model,GestureLabel.TAP)
        }
        val fixes = model.fixes
        val next = trial()
        check(next.choose("gesty"))
        next.settle(model,GestureLabel.TAP)
        check(model.fixes == fixes+1 && model.total == 6)
        val changed = trial()
        check(changed.choose("gesty") && changed.choose("gestu"))
        changed.settle(model,GestureLabel.TAP)
        check(model.risks == 1 && model.total == 7)
        check(slate == listOf("gestu","gesty","test","żaba"))
    }

    @Test fun profileReadingSeparatesExplicitChoicesFromUnconfirmedWords() {
        val model = GestureProfile()
        val point = checkNotNull(observationAt('g','u').measure("gestu"))
        val before = model.stats()
        model.learn(point,1,1,GestureLabel.TAP)
        model.learn(point,1,0,GestureLabel.TAP)
        model.learn(point,1,2,GestureLabel.RETYPE)
        model.learn(point,1,0,GestureLabel.KEPT)
        model.learn(point,0,0,GestureLabel.KEPT)
        val data = model.stats()
        check(before.total == 0 && before.different == 0 && data.total == 5)
        check(data.picked == 2 && data.typed == 1 && data.kept == 2)
        check(data.different == 4 && data.fixes == 1 && data.unconfirmed == 1)
        check(data.risks - data.unconfirmed == 1)
        check(data.different - data.fixes - data.risks == 1)
        check(data == model.stats() && data == GestureProfile.read(model.encode()).stats())
    }

    @Test fun retainedWordsWeighLessAndStoredProfileContainsNumbersOnly() {
        val model = GestureProfile()
        val points = observationAt('o','i')
        fun trial() = checkNotNull(GestureTrial.create(points,"odpowiedzi",listOf("podpowiedzi"),model))
        repeat(10) { trial().settle(model,GestureLabel.KEPT) }
        check(model.fixes == 0 && model.risks == 0)
        repeat(12) {
            val t = trial()
            check(t.choose("podpowiedzi"))
            t.settle(model,GestureLabel.RETYPE)
        }
        check(model.fixes > 0)
        val encoded = model.encode()
        check(encoded.split(',').size == 55 && encoded.split(',').all { it.toFloat().isFinite() })
        val restored = GestureProfile.read(encoded)
        check(restored.encode() == encoded && restored.total == 22)
        check(GestureProfile.read("broken").total == 0)
    }

    @Test fun observationRequiresBothSwitchesAndARegularPolishField() {
        val (h,info) = liveFixture()
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.swipe_engine_mode = "polish_hybrid"
        config.on_device_learning_enabled = true
        config.polish_gesture_observation = false
        check(!h.observePolishGestures(info))
        config.polish_gesture_observation = true
        check(h.observePolishGestures(info))
        config.on_device_learning_enabled = false
        check(!h.observePolishGestures(info))
        config.on_device_learning_enabled = true
        info.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        check(!h.observePolishGestures(info))
        info.imeOptions = 0
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        check(!h.observePolishGestures(info))
        check(!h.observePolishGestures(null))
    }

    @Test fun missingInitialUsesNearbyKeysAtTheRealGestureStart() {
        val keys = ArrayList<SwipeKey>()
        listOf("qwertyuiop","asdfghjkl","zxcvbnm").forEachIndexed { row, labels ->
            labels.forEachIndexed { col, ch ->
                keys.add(SwipeKey(keys.size,ch.toString(),(col+0.5f+row*0.5f)/10f,
                    (row+0.5f)/4f,0.1f,0.25f,row,col,true))
            }
        }
        fun around(x: Float,w: String) = tribixbite.cleverkeys.swipe.missingStartKeys(
            listOf(TracePoint(x,50f,0L),TracePoint(300f,150f,30L),TracePoint(750f,50f,90L)),
            1000f,400f,keys,w)
        val nearby = around(840f,"odpowiedzi")
        check('p' in nearby && 'q' !in nearby && 'o' !in nearby && nearby.length <= 6)
        check('p' !in around(780f,"odpowiedzi"))
        check(around(100f,"odpowiedzi").isEmpty())
        check(around(850f,"od").isEmpty())
    }

    @Test fun lateStartCanRescueADictionaryWordWithoutChangingAutoInsert() {
        val (h,info) = liveFixture(contextText = "Moje ")
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.swipe_engine_mode = "polish_hybrid"
        every { predictor.isInDictionary(any(),false) } answers { firstArg<String>() == "podpowiedzi" }
        every { predictor.isWordDisabled(any()) } returns false
        every { ic.commitText(any(),any()) } returns true
        fun swipe(keys: String) {
            h.handleSwipePredictionResults(listOf("odpowiedzi","odpowiedź","inne"), listOf(200,150,100),
                ic,info,resources,false,false,inputCoordinator,polishStartKeys = keys)
        }
        swipe("ipkl")
        check(barWords.take(3) == listOf("odpowiedzi","odpowiedź","podpowiedzi")) { barWords.toString() }
        check(barWords.size == barScores.size && barWords.size == barMetas.size)
        swipe("ikl")
        check("podpowiedzi" !in barWords)
        every { predictor.isWordDisabled("podpowiedzi") } returns true
        swipe("ipkl")
        check("podpowiedzi" !in barWords)
        verify(exactly = 3) { ic.commitText("odpowiedzi ",1) }
    }

    @Test fun omittedFirstKeyReusesScoreAndProtectsTheExistingPair() {
        every { predictor.isInDictionary(any(),false) } answers { firstArg<String>() == "potok" }
        every { predictor.isWordDisabled(any()) } returns false
        val w = mutableListOf("otok","raz","rano","potok")
        val s = mutableListOf(100,90,80,40)
        val m = w.map { SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX) }.toMutableList()
        check(PolishSuggestionOrder.missingInitial("p",w,s,m,predictor))
        check(w == listOf("otok","raz","potok","rano") && s == listOf(100,90,40,80))
        w[1] = "która"; w[2] = "którą"
        check(!PolishSuggestionOrder.missingInitial("p",w,s,m,predictor))
        check(w.take(3) == listOf("otok","która","którą"))
    }

    @Test fun shortHintLeavesTheFirstTwoAndTheCommitUnchanged() {
        val (h, info) = liveFixture()
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.swipe_engine_mode = "polish_hybrid"
        every { predictor.isInDictionary("po", false) } returns true
        every { predictor.isWordDisabled("po") } returns false
        every { ic.commitText(any(), any()) } returns true
        h.handleSwipePredictionResults(listOf("pi", "poi", "oko", "po"), listOf(200, 150, 100, 50),
            ic, info, resources, false, false, inputCoordinator, shortPolishHint = "po")
        check(barWords.take(3) == listOf("pi", "poi", "po")) { barWords.toString() }
        check(barWords.count { it == "po" } == 1 && barWords.size == barScores.size)
        verify(exactly = 1) { ic.commitText("pi ", 1) }
    }

    @Test fun deeperInteriorTurnOffersNearbyPolishWordWithoutReplacingTop() {
        val keys = ArrayList<SwipeKey>()
        listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEachIndexed { row, labels ->
            labels.forEachIndexed { col, ch ->
                keys.add(SwipeKey(keys.size, ch.toString(), (col+0.5f+row*0.5f)/10f,
                    (row+0.5f)/4f, 0.1f, 0.25f, row, col, true))
            }
        }
        val words = arrayOf("rośnie","różnie","karta","karma","rożnie","podał","padał","koral","karał")
        val index = checkNotNull(PolishSpelling.build(ArrayBackedDictionary("pl",1L,words),keys))
        fun offer(path: String, rivals: List<String>, blocked: Set<String> = emptySet(), offset: Float = 0f): String? {
            val stroke = path.mapIndexed { i,ch ->
                val key = keys.single { it.label.single() == ch }
                TracePoint(key.cx*1000f,key.cy*400f-(if (ch == 'z') offset else 0f),i*30L)
            }
            return index.suggest(stroke,1000f,400f,rivals,blocked)
        }
        val slate = listOf("rośnie","roślin","rosną")
        check(offer("roznie",slate) == "różnie")
        check(offer("roznie",slate,offset=15f) == "różnie")
        check(offer("roznie",slate + "różnie") == "różnie")
        check(offer("roznie",listOf("rośnie","różnie")) == null)
        check(offer("roznie",slate,setOf("roznie")) == null)
        check(offer("rosnie",slate) == null)
        check(offer("roznie",listOf("roślin")) == null)
        check(offer("rosnie",listOf("różnie")) == "rośnie")
        check(offer("roznie",emptyList()) == null)
        check(offer("karma",listOf("karta")) == null) // distant keys
        val first = listOf("podał")
        check(offer("padal",first) == "padał")
        check(offer("padal",first + listOf("polał","podatki","padał")) == "padał")
        check(offer("padal",first + "padał") == null)
        check(offer("padal",first,setOf("padal")) == null)
        check(offer("podal",first) == null)
        check(offer("pdal",first) == null)
        check(offer("padal",listOf("padał")) == null)
        check(offer("karal",listOf("koral")) == "karał")
        // Near-tied variants from the spelling index must not hide an
        // exact literal reversal. Reproduce the competing v13 spellings.
        val full = checkNotNull(PolishSpelling.build(ArrayBackedDictionary("pl",1L,
            words + arrayOf("poszerzył","pożądał","poszerzał","polał","pchał")),keys))
        fun competing(path: String): String? {
            val stroke = path.mapIndexed { i,ch ->
                val key = keys.single { it.label.single() == ch }
                TracePoint(key.cx*1000f,key.cy*400f,i*30L)
            }
            return full.suggest(stroke,1000f,400f,first,emptySet())
        }
        check(competing("padal") == "padał")
        check(competing("podal") == null)
        check(first.single() == "podał")
        check(slate.first() == "rośnie")
    }

    @Test fun spellingPathsRespectDictionaryAmbiguityAndGeometry() {
        val keys = ArrayList<SwipeKey>()
        listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEachIndexed { row, labels ->
            labels.forEachIndexed { col, ch ->
                keys.add(SwipeKey(keys.size, ch.toString(), (col+0.5f+row*0.5f)/10f,
                    (row+0.5f)/4f, 0.1f, 0.25f, row, col, true))
            }
        }
        val words = arrayOf("który","pomóc","honor","które","rzeka","rzeką","król","Krul",
            "może","morze","mój","kuchnia","żaba","żabą","rzecz","mówić",
            "która","którą","żona","żoną","żonka","żonką","żónka")
        val index = checkNotNull(PolishSpelling.build(ArrayBackedDictionary("pl",1L,words),keys))
        fun suggest(typed: String, rivals: List<String> = emptyList(), blocked: Set<String> = emptySet()): String? {
            val stroke = typed.mapIndexed { i,ch ->
                val key = keys.single { it.label.single() == ch }
                TracePoint(key.cx*1000f,key.cy*400f,i*30L)
            }
            return index.suggest(stroke,1000f,400f,rivals,blocked)
        }
        check(suggest("ktury",listOf("knury","kryty")) == "który")
        check(suggest("pomuc",listOf("polic")) == "pomóc")
        check(suggest("chonor") == "honor")
        check(suggest("kuhnia") == "kuchnia")
        check(suggest("rzaba",listOf("raba","raga","rdzenna")) == "żaba")
        check(suggest("rzaba",blocked=setOf("rzaba")) == null)
        check(suggest("ktura") == "która")
        check(suggest("rzona") == "żona")
        check(suggest("rzonka") == null) // Third form differs outside the ending.
        check(suggest("zeka") == "rzeka")
        check(suggest("zecz") == "rzecz")
        check(suggest("ktory",listOf("który")) == null)
        check(suggest("ktury",listOf("ktury")) == null)
        check(suggest("ktury",blocked=PolishSpelling.protectedPaths(listOf("Ktuury" to 10))) == null)
        for (blocked in listOf("morze","krul","muj")) check(suggest(blocked) == null)
        check(PolishSpelling.build(ArrayBackedDictionary("en",2L,words),keys) == null)
        check(PolishSpelling.build(ArrayBackedDictionary("pl",2L,words),keys.drop(1)) == null)
    }

    @Test fun pairedSpellingUsesTwoSlotsWithoutChangingTheGestureCommit() {
        val (h,info) = liveFixture(contextText = "To jest ")
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.swipe_engine_mode = "polish_hybrid"
        every { predictor.isInDictionary(any(),false) } answers { firstArg<String>() in setOf("żaba","żabą") }
        every { predictor.isWordDisabled(any()) } returns false
        every { ic.commitText(any(),any()) } returns true
        h.handleSwipePredictionResults(listOf("raba","raga","rdzenna"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator,shortPolishHint="żaba")
        check(barWords.take(3) == listOf("raba","żaba","żabą")) { barWords.toString() }
        check(barWords.size == barScores.size && barWords.size == barMetas.size)
        verify(exactly = 1) { ic.commitText("raba ",1) }
        verify(exactly = 1) { ic.commitText(any(),any()) }
    }

    @Test fun endingPairsFollowTheFirstOrSecondCandidateAndRespectDisabledWords() {
        val enabled = setOf("która","którą","pisze","piszę","chce","chcę","żaba","żabą")
        every { predictor.isInDictionary(any(),false) } answers { firstArg<String>() in enabled }
        every { predictor.isWordDisabled(any()) } returns false
        fun strip(vararg source: String): List<String> {
            val words = source.toMutableList()
            val scores = source.indices.map { 20-it }.toMutableList()
            val metas = source.map { SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX, preserveExactCase = true) }.toMutableList()
            PolishSuggestionOrder.pairStrip(words,scores,metas,predictor,null) { _,_ -> false }
            check(words.size == scores.size && words.size == metas.size)
            source.forEachIndexed { i,w -> check(scores[words.indexOf(w)] == 20-i) }
            return words
        }
        check(strip("która","kot","którą") == listOf("która","którą","kot"))
        check(strip("kot","którą","dom","która").take(3) == listOf("kot","którą","która"))
        check(strip("Piszę","dom")[1] == "Pisze")
        check(strip("chce","kot")[1] == "chcę")
        check(strip("żabę","dom") == listOf("żabę","dom"))
        every { predictor.isWordDisabled("którą") } returns true
        check(strip("która","dom") == listOf("która","dom"))
    }

    @Test fun endingModelComparesFormsWithoutTheDecoderPositionPrior() {
        val model = tinyModel()
        check(model.preferEnding(listOf("dziewczyna",",","z"),"która","którą"))
        check(model.preferEnding(listOf("się","z"),"żaba","żabą"))
        check(model.preferEnding(listOf("ja"),"pisze","piszę"))
        check(!model.preferEnding(listOf("to","jest"),"żaba","żabą"))
        check(!model.preferEnding(emptyList(),"która","którą"))
    }

    @Test fun spellingOfferPreservesTheAutomaticCommitAndSecondChoice() {
        val (h,info) = liveFixture()
        config.herbert_live_enabled = false
        config.word_prediction_enabled = true
        config.swipe_engine_mode = "polish_hybrid"
        every { predictor.isInDictionary("który",false) } returns true
        every { predictor.isWordDisabled("który") } returns false
        every { ic.commitText(any(),any()) } returns true
        h.handleSwipePredictionResults(listOf("knury","kryty","jogurty"),listOf(220,170,110),
            ic,info,resources,false,false,inputCoordinator,shortPolishHint="który")
        check(barWords.take(3) == listOf("knury","kryty","który")) { barWords.toString() }
        check(barWords.size == barScores.size && barWords.size == barMetas.size)
        verify(exactly = 1) { ic.commitText("knury ",1) }
        verify(exactly = 1) { ic.commitText(any(),any()) }
    }

    @Test fun polishShortStrokeCanOfferButNotCommitNeighbouringWords() {
        val keys = ArrayList<SwipeKey>()
        listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEachIndexed { row, labels ->
            labels.forEachIndexed { col, ch ->
                keys.add(SwipeKey(keys.size, ch.toString(), (col + 0.5f + row*0.5f)/10f,
                    (row+0.5f)/4f, 0.1f, 0.25f, row, col, true))
            }
        }
        val words = arrayOf("za","po","są","ty","we","ok","aż","pi","poi","ou")
        fun hint(start: Int, end: Int, duration: Long = 110L, bend: Float = 0f, lang: String = "pl"): String? {
            val stroke = listOf(TracePoint(start.toFloat(),50f,1000L),
                TracePoint((start+end)/2f,50f+bend,1000L+duration/2),
                TracePoint(end.toFloat(),50f,1000L+duration))
            return shortPolishHint(stroke,1000f,400f,keys,ArrayBackedDictionary(lang,1L,words))
        }
        check(hint(950,750) == "po")
        check(hint(850,750) == "po")
        check(hint(850,650) == "po")
        check(hint(950,650) == "po")
        check(hint(450,650) == "ty")
        check(hint(950,850) == null)
        check(hint(850,650,350L) == null)
        check(hint(850,650,0L) == null)
        check(hint(950,750,bend=60f) == null)
        check(hint(950,750,lang="en") == null)
        check(hint(950,150) == null)
    }

    @Test fun polishWideTracePreservesCentreTimingAndOriginalPoints() {
        fun path(vararg xs: Int) = xs.mapIndexed { i, x ->
            tribixbite.cleverkeys.swipe.geometric.TracePoint(x.toFloat(), 150f, i.toLong())
        }
        fun widen(xs: List<tribixbite.cleverkeys.swipe.geometric.TracePoint>, key: Float = 0.1f) =
            tribixbite.cleverkeys.swipe.widenPolishTrace(xs, 1000f, key)
        val raw = path(500, 200, 500, 800, 400)
        val result = widen(raw)
        check(result[1].x in 177.99f..178.01f && result[3].x in 821.99f..822.01f)
        check(raw[1].x == 200f && raw[3].x == 800f)
        check(result[2] === raw[2])
        check(result.indices.all { result[it].tMillis == raw[it].tMillis && result[it].y == raw[it].y })
        for (control in listOf(path(100, 500, 900), path(200, 500, 600), path(200, 500, 900))) {
            check(widen(control) === control)
        }
        check(widen(raw, 0.07f) === raw)
    }

    // ------------------------------------------------------------------ reflection

    private fun Any.setField(name: String, value: Any?) {
        val field = javaClass.declaredFields.firstOrNull { it.name == name }
        assertWithMessage(
            "field '$name' not found on ${javaClass.simpleName} — it was renamed or removed; " +
                "declared: ${javaClass.declaredFields.map { it.name }}"
        ).that(field).isNotNull()
        field!!.isAccessible = true
        field.set(this, value)
    }
}
