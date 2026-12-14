package tribixbite.cleverkeys

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import tribixbite.cleverkeys.ai.HerbertLiveRuntime

/** Opt-in live trial manager; the existing benchmark remains separate and unchanged. */
class HerbertLiveActivity : ComponentActivity() {
    private var busy by mutableStateOf(false)
    private var enabled by mutableStateOf(false)
    private var reviewMode by mutableIntStateOf(2)
    private var tiny by mutableStateOf(false)
    private var words by mutableIntStateOf(Defaults.HERBERT_CONTEXT_WORDS)
    private var waitMs by mutableIntStateOf(Defaults.HERBERT_WAIT_MS)
    private var message by mutableIntStateOf(0)
    private val prefs by lazy { DirectBootAwarePreferences.get_shared_preferences(this) }
    private val importModel = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            setLiveEnabled(false); busy = true; message = R.string.herbert_live_importing
            HerbertLiveRuntime.importBundle(this, uri) { success ->
                if (!isDestroyed) { busy = false; message = if (success) R.string.herbert_live_imported else R.string.herbert_benchmark_import_failed }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Config.globalConfigOrNull() == null) Config.initGlobalConfig(prefs, resources, null, null)
        readSettings()
        HerbertLiveRuntime.configure(this, enabled)
        setContent {
            MaterialTheme {
                var state by remember { mutableStateOf(HerbertLiveRuntime.state) }
                var hasModel by remember { mutableStateOf(HerbertLiveRuntime.hasModel(this)) }
                var metrics by remember { mutableStateOf(listOf(0.0, 0.0, 0.0, 0.0)) }
                LaunchedEffect(Unit) {
                    while (true) {
                        state = HerbertLiveRuntime.state
                        hasModel = HerbertLiveRuntime.hasModel(this@HerbertLiveActivity)
                        metrics = listOf(HerbertLiveRuntime.analyses.toDouble(), HerbertLiveRuntime.adopted.toDouble(),
                            HerbertLiveRuntime.fallbacks.toDouble(), HerbertLiveRuntime.lastMs)
                        delay(500)
                    }
                }
                Surface {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.herbert_live_title), style = MaterialTheme.typography.headlineSmall)
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(stringResource(R.string.tiny_pl_label), Modifier.weight(1f))
                            Switch(checked = tiny, enabled = !enabled && !busy, onCheckedChange = {
                                tiny = it
                                prefs.edit().putBoolean("polish_tiny_v3", it).apply()
                                refreshConfig()
                            })
                        }
                        Text(stringResource(R.string.tiny_pl_help))
                        Text(stringResource(R.string.review_title),style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.review_settings))
                        listOf(R.string.review_off, R.string.review_manual, R.string.review_auto)
                            .forEachIndexed { index, label ->
                                Row(Modifier.fillMaxWidth().clickable {
                                    reviewMode = index
                                    prefs.edit().putInt("polish_review_mode", index).apply()
                                    refreshConfig()
                                }, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    RadioButton(selected = reviewMode == index, onClick = null)
                                    Text(stringResource(label), Modifier.padding(12.dp))
                                }
                            }
                        Text(stringResource(R.string.herbert_live_explanation))
                        Text(stringResource(when (state) {
                            HerbertLiveRuntime.State.ABSENT -> R.string.herbert_live_absent
                            HerbertLiveRuntime.State.OFF -> R.string.herbert_live_off
                            HerbertLiveRuntime.State.LOADING -> R.string.herbert_live_loading
                            HerbertLiveRuntime.State.READY -> R.string.herbert_live_ready
                            HerbertLiveRuntime.State.FAILED -> R.string.herbert_live_failed
                        }))
                        if (message != 0) Text(stringResource(message))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.herbert_live_enable), Modifier.weight(1f))
                            Switch(checked = enabled, enabled = !tiny && !busy && hasModel && state != HerbertLiveRuntime.State.LOADING,
                                onCheckedChange = { setLiveEnabled(it); message = 0 })
                        }
                        Text(stringResource(R.string.herbert_live_context, words))
                        Slider(value = words.toFloat(), enabled = !busy,
                            valueRange = Defaults.HERBERT_MIN_CONTEXT.toFloat()..Defaults.HERBERT_MAX_CONTEXT.toFloat(),
                            steps = Defaults.HERBERT_MAX_CONTEXT - Defaults.HERBERT_MIN_CONTEXT - 1,
                            onValueChange = { words = Math.round(it) },
                            onValueChangeFinished = {
                                prefs.edit().putInt("herbert_context_words", words).apply()
                                refreshConfig()
                            })
                        Text(stringResource(R.string.herbert_live_wait, waitMs))
                        Slider(value = waitMs.toFloat(), valueRange = 100f..1000f, steps = 17, enabled = !busy,
                            onValueChange = { waitMs = it.toInt() },
                            onValueChangeFinished = { prefs.edit().putInt("herbert_wait_ms", waitMs).apply(); refreshConfig() })
                        Text(stringResource(R.string.herbert_live_statistics, metrics[0].toLong(), metrics[1].toLong(), metrics[2].toLong(), metrics[3]))
                        Button(enabled = !busy && state != HerbertLiveRuntime.State.LOADING, onClick = {
                            importModel.launch(arrayOf("application/zip", "application/x-zip-compressed"))
                        }) { Text(stringResource(R.string.herbert_benchmark_import)) }
                        OutlinedButton(enabled = !busy && state != HerbertLiveRuntime.State.LOADING && hasModel, onClick = {
                            setLiveEnabled(false); busy = true
                            HerbertLiveRuntime.remove(this@HerbertLiveActivity) {
                                if (!isDestroyed) { busy = false; message = 0 }
                            }
                        }) { Text(stringResource(R.string.herbert_benchmark_remove)) }
                        OutlinedButton(onClick = {
                            setLiveEnabled(false)
                            prefs.edit().remove("polish_review_mode").remove("polish_tiny_v3").remove("herbert_live_enabled").remove("herbert_context_words").remove("herbert_wait_ms").apply()
                            readSettings(); refreshConfig()
                        }, enabled = !busy) { Text(stringResource(R.string.herbert_live_reset)) }
                        OutlinedButton(onClick = { startActivity(Intent(this@HerbertLiveActivity, HerbertBenchmarkActivity::class.java)) },
                            enabled = !enabled && !busy && state != HerbertLiveRuntime.State.LOADING) {
                            Text(stringResource(R.string.herbert_benchmark_title))
                        }
                        Button(onClick = { finish() }) { Text(stringResource(R.string.herbert_benchmark_back)) }
                    }
                }
            }
        }
    }

    override fun onResume() { super.onResume(); readSettings() }
    private fun readSettings() {
        enabled = Config.safeGetBoolean(prefs, "herbert_live_enabled", Defaults.HERBERT_LIVE_ENABLED)
        reviewMode = Config.safeGetInt(prefs,"polish_review_mode",2).coerceIn(0,2)
        tiny = Config.safeGetBoolean(prefs, "polish_tiny_v3", false) && !enabled
        words = Config.safeGetInt(prefs, "herbert_context_words", Defaults.HERBERT_CONTEXT_WORDS)
            .coerceIn(Defaults.HERBERT_MIN_CONTEXT, Defaults.HERBERT_MAX_CONTEXT)
        waitMs = Config.safeGetInt(prefs, "herbert_wait_ms", Defaults.HERBERT_WAIT_MS).coerceIn(100, 1000)
    }
    private fun refreshConfig() { Config.globalConfigOrNull()?.refresh(resources, null) }
    private fun setLiveEnabled(value: Boolean) {
        enabled = value; prefs.edit().putBoolean("herbert_live_enabled", value).apply()
        refreshConfig(); HerbertLiveRuntime.configure(this, value)
    }
}
