package tribixbite.cleverkeys.ui.settings.sections

import tribixbite.cleverkeys.GestureProfiles
import tribixbite.cleverkeys.GestureProfile
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.popover.SubkeyUsage
import tribixbite.cleverkeys.SwipeCorrectionStore
import tribixbite.cleverkeys.SwipePerformanceStats
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.UserAdaptationManager
import tribixbite.cleverkeys.contextaware.BigramStore
import tribixbite.cleverkeys.contextaware.TrigramStore
import tribixbite.cleverkeys.personalization.UserVocabulary
import tribixbite.cleverkeys.ui.settings.CollapsibleSettingsSection
import tribixbite.cleverkeys.ui.settings.SettingsSwitch
import tribixbite.cleverkeys.ui.settings.io.deleteCollectedData
import tribixbite.cleverkeys.ui.settings.io.exportPerfStats
import tribixbite.cleverkeys.ui.settings.io.exportSwipeDataJSON
import tribixbite.cleverkeys.ui.settings.io.exportSwipeDataNDJSON
import tribixbite.cleverkeys.ui.settings.io.viewCollectedData
import tribixbite.cleverkeys.ui.settings.io.viewPerfStats
import tribixbite.cleverkeys.ui.settings.saveSetting
import tribixbite.cleverkeys.ui.settings.scrollToSetting

/**
 * Live totals for the three stores the master learning gate can erase. Summed
 * across every language the stores know about — the per-language breakdown lives
 * in the Learning Data manager (Input Behaviour → Advanced Prediction), which
 * also owns browse and per-entry delete.
 */
private data class LearnedCounts(val pairs: Int, val triples: Int, val words: Int, val hasSubkeys: Boolean) {
    val isEmpty: Boolean get() = pairs == 0 && triples == 0 && words == 0 && !hasSubkeys
}

/**
 * Erase every store fed by the on-device learning gate. Shared by the master
 * switch's "forget what's already learned" prompt and the explicit
 * "Forget learned data" button so the two can never diverge on what "forget"
 * covers. Blocking — call from a background thread.
 *
 * Includes the swipe-correction counts and declined words behind the "Prefer “Y”
 * when swiping?" offer (learning-system audit 2026-09-26, Resolution): they are
 * typing-derived and written only under the same master gate.
 */
private fun clearLearnedLanguageData(context: Context) {
    BigramStore.getInstance(context).clearAll()
    TrigramStore.getInstance(context).clearAll()
    UserVocabulary.getInstance(context).clearAll()
    UserAdaptationManager.getInstance(context).resetAdaptation()
    SwipeCorrectionStore.getInstance(context).clearAll()
    SubkeyUsage.store(context).clear()
    GestureProfiles.reset(context)
}

@Composable
internal fun SettingsActivity.PrivacySection() {
            // Privacy Section (Collapsible)
            CollapsibleSettingsSection(
                title = stringResource(R.string.settings_section_privacy),
                expanded = privacySectionExpanded,
                onExpandChange = { privacySectionExpanded = it },
                // The "Privacy" search entry's id (it predates the section and kept the FAQ name).
                sectionId = "faq_privacy"
            ) {
                Text(
                    text = stringResource(R.string.privacy_section_intro),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                // ── MASTER on-device learning gate (Task A 2026-08-06) ──────
                // One clear switch that stops ALL typing-behavior learning at
                // the write layer: context LM (bigrams/trigrams), personalization
                // vocabulary, selection adaptation, and swipe-ML collection.
                var showForgetLearnedDialog by remember { mutableStateOf(false) }
                // Bumped whenever anything below erases a learned store, so the
                // counts re-read instead of reporting pre-delete totals.
                var learnedRefreshKey by remember { mutableIntStateOf(0) }
                Text(
                    text = stringResource(R.string.privacy_on_device_learning_header),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                )
                SettingsSwitch(
                    title = stringResource(R.string.privacy_on_device_learning_title),
                    description = stringResource(R.string.privacy_on_device_learning_desc),
                    checked = onDeviceLearningEnabled,
                    onCheckedChange = { enabled ->
                        onDeviceLearningEnabled = enabled
                        saveSetting("on_device_learning_enabled", enabled)
                        Config.globalConfig()?.on_device_learning_enabled = enabled
                        GestureProfiles.invalidate()
                        if (!enabled) {
                            // Offer a one-tap "and forget what's already learned"
                            showForgetLearnedDialog = true
                        }
                    }
                )
                val profileAvailable = remember(learnedRefreshKey) { GestureProfiles.available(applicationContext) }
                var observing by remember { mutableStateOf(prefs.getBoolean("polish_gesture_observation",false)) }
                var forgetProfile by remember { mutableStateOf(false) }
                var refresh by remember { mutableIntStateOf(0) }
                var reviewed by remember { mutableIntStateOf(0) }
                var gestureCounts by remember { mutableStateOf<GestureProfile.Stats?>(null) }
                var baseline by remember(learnedRefreshKey) { mutableStateOf<Int?>(null) }
                var changed by remember { mutableStateOf<Int?>(null) }
                var checked by remember { mutableStateOf("") }
                var reportOpen by remember { mutableStateOf(false) }
                var reading by remember { mutableStateOf(true) }
                var failed by remember { mutableStateOf(false) }
                var live by remember { mutableStateOf(false) }
                var resumed by remember { mutableIntStateOf(0) }
                DisposableEffect(this@PrivacySection) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) resumed++
                    }
                    lifecycle.addObserver(observer)
                    onDispose { lifecycle.removeObserver(observer) }
                }
                LaunchedEffect(learnedRefreshKey, observing, onDeviceLearningEnabled, refresh, resumed) {
                    reading = true
                    val app = applicationContext
                    val result = withContext(Dispatchers.IO) { runCatching { GestureProfiles.stats(app) } }
                    live = runCatching { prefs.getBoolean("herbert_live_enabled",false) }.getOrDefault(false)
                    failed = result.isFailure
                    val updated = result.getOrNull()
                    val prior = baseline
                    if (prior == null || refresh != reviewed) baseline = updated?.total
                    if (refresh != reviewed) {
                        changed = if (updated != null && prior != null && updated.total >= prior)
                            updated.total - prior else null
                        checked = android.text.format.DateFormat.getTimeFormat(app).format(java.util.Date())
                        reviewed = refresh
                        reportOpen = true
                    }
                    gestureCounts = updated
                    reading = false
                }
                SettingsSwitch(
                    title = stringResource(R.string.pl_gesture_profile),
                    description = stringResource(R.string.pl_gesture_profile_desc),
                    checked = observing && onDeviceLearningEnabled && profileAvailable,
                    enabled = onDeviceLearningEnabled && profileAvailable,
                    onCheckedChange = {
                        observing = it
                        saveSetting("polish_gesture_observation",it)
                        Config.globalConfig()?.polish_gesture_observation = it
                        GestureProfiles.invalidate()
                    }
                )
                val data = gestureCounts
                val status = stringResource(when {
                    reading -> R.string.pl_profile_wait
                    failed -> R.string.pl_profile_error
                    data == null -> R.string.pl_profile_unlocked
                    !onDeviceLearningEnabled -> R.string.pl_profile_master_off
                    !observing -> R.string.pl_profile_off
                    !swipeTypingEnabled -> R.string.pl_profile_swipe_off
                    swipeEngineMode != "geometric" && swipeEngineMode != "polish_hybrid" -> R.string.pl_profile_mode
                    live -> R.string.pl_profile_live
                    data.total == 0 -> R.string.pl_profile_idle
                    else -> R.string.pl_profile_active
                })
                val summary = if (data == null) "" else stringResource(R.string.pl_profile_stats,
                    data.total, data.picked, data.typed, data.kept, data.different, data.fixes, data.risks, data.unconfirmed)
                if (summary.isNotEmpty()) Text(summary,style = MaterialTheme.typography.bodySmall)
                if (data != null) Text(stringResource(R.string.pl_motion_heading,data.motions),
                    style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                Text(status,style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                Row {
                    TextButton(onClick = { refresh++ }, enabled = !reading && refresh == reviewed) {
                        Text(stringResource(R.string.pl_profile_refresh))
                    }
                    TextButton(enabled = profileAvailable, onClick = { forgetProfile = true }) { Text(stringResource(R.string.pl_profile_reset)) }
                }
                if (reportOpen) {
                    val detail = if (data == null) "" else stringResource(R.string.pl_profile_breakdown,
                        data.fixes, data.risks - data.unconfirmed,
                        data.different - data.fixes - data.risks, data.unconfirmed)
                    val motionReport = if (data == null) null else {
                        val names = listOf(stringResource(R.string.pl_motion_position),
                            stringResource(R.string.pl_motion_bends),stringResource(R.string.pl_motion_loops),
                            stringResource(R.string.pl_motion_pace))
                        val lines = mutableListOf(stringResource(R.string.pl_motion_heading,data.motions))
                        for ((index,score) in data.channels.withIndex()) {
                            lines.add(stringResource(R.string.pl_motion_row,names[index],score.measured,
                                score.compared,score.different,score.matched,score.original,score.other,score.unknown))
                        }
                        lines.add(stringResource(R.string.pl_motion_explain))
                        lines.joinToString("\n\n")
                    }
                    val delta = changed
                    val report = listOfNotNull(
                        if (data != null) stringResource(R.string.pl_profile_checked,checked) else null,
                        when (delta) {
                            null -> null
                            0 -> stringResource(R.string.pl_profile_unchanged)
                            else -> stringResource(R.string.pl_profile_added,delta)
                        }, status, summary, detail, motionReport,
                        if (data != null) stringResource(R.string.pl_profile_note) else null
                    ).filter { it.isNotBlank() }.joinToString("\n\n")
                    var copied by remember(report) { mutableStateOf(false) }
                    AlertDialog(
                        onDismissRequest = { reportOpen = false },
                        title = { Text(stringResource(R.string.pl_gesture_profile)) },
                        text = { Text(report, modifier = Modifier.verticalScroll(rememberScrollState())) },
                        confirmButton = {
                            TextButton(onClick = { reportOpen = false }) { Text(stringResource(R.string.common_close)) }
                        },
                        dismissButton = {
                            if (data != null) TextButton(onClick = {
                                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("CleverKeysPL",report))
                                copied = true
                            }) { Text(stringResource(if (copied) R.string.pl_profile_copied else R.string.pl_profile_copy)) }
                        }
                    )
                }
                if (forgetProfile) AlertDialog(
                    onDismissRequest = { forgetProfile = false },
                    title = { Text(stringResource(R.string.pl_profile_confirm)) },
                    text = { Text(stringResource(R.string.pl_profile_forget)) },
                    confirmButton = { TextButton(onClick = {
                        GestureProfiles.reset(applicationContext)
                        learnedRefreshKey++
                        forgetProfile = false
                    }) { Text(stringResource(R.string.pl_profile_clear)) } },
                    dismissButton = { TextButton(onClick = { forgetProfile = false }) { Text(stringResource(R.string.pl_profile_cancel)) } }
                )
                if (showForgetLearnedDialog) {
                    AlertDialog(
                        onDismissRequest = { showForgetLearnedDialog = false },
                        title = { Text(stringResource(R.string.privacy_forget_learned_title)) },
                        text = {
                            Text(stringResource(R.string.privacy_forget_learned_body))
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                showForgetLearnedDialog = false
                                val appContext = applicationContext
                                Thread {
                                    clearLearnedLanguageData(appContext)
                                    runOnUiThread { learnedRefreshKey++ }
                                }.start()
                            }) { Text(stringResource(R.string.privacy_forget_learned_confirm)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { showForgetLearnedDialog = false }) {
                                Text(stringResource(R.string.privacy_forget_learned_keep))
                            }
                        }
                    )
                }

                // ── Learned language data (context LM + personalization) ────
                // The master gate above can already ERASE these stores, but until
                // 2026-09-09 the section never SHOWED them: the largest body of
                // learned text on the device — bigrams, trigrams and the
                // personalization vocabulary — had no counts here, so "forget"
                // was unverifiable and the user could not tell what was held.
                // Counts only; browse and per-entry delete stay in the Learning
                // Data manager rather than being duplicated.
                var learnedCounts by remember { mutableStateOf<LearnedCounts?>(null) }
                var showForgetLearnedDataDialog by remember { mutableStateOf(false) }

                LaunchedEffect(learnedRefreshKey) {
                    val appContext = applicationContext
                    learnedCounts = withContext(Dispatchers.IO) {
                        val bigrams = BigramStore.getInstance(appContext)
                        val trigrams = TrigramStore.getInstance(appContext)
                        LearnedCounts(
                            pairs = bigrams.getKnownLanguages()
                                .sumOf { bigrams.getTotalBigramCount(it) },
                            triples = trigrams.getKnownLanguages()
                                .sumOf { trigrams.getTotalTrigramCount(it) },
                            words = UserVocabulary.getInstance(appContext).getStats().totalWords,
                            hasSubkeys = SubkeyUsage.store(appContext).hasData()
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.privacy_learned_data_header),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
                )
                Text(
                    text = stringResource(R.string.privacy_learned_data_desc),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 4.dp)
                )

                val counts = learnedCounts
                Text(
                    text = when {
                        counts == null -> stringResource(R.string.learning_data_loading)
                        counts.isEmpty -> stringResource(R.string.privacy_learned_none)
                        else -> stringResource(
                            R.string.privacy_learned_counts,
                            counts.pairs, counts.triples, counts.words
                        )
                    },
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 4.dp)
                )

                // Which learn paths are live right now. The two source toggles are
                // configured in Input Behaviour → Advanced Prediction; naming their
                // state here (and offering a jump) keeps this section a truthful
                // account of what is being recorded without duplicating controls
                // that would then need two-way sync and a second search entry.
                // Next-Word Prediction is NOT listed: it only READS (the shipped model,
                // and the learned phrases the context-aware source records) and writes
                // nothing of its own. Selection history (UserAdaptationManager) and swipe
                // corrections (SwipeCorrectionStore, the "Prefer X when swiping?" counts)
                // have no toggle of their own — they record whenever the master gate is on
                // (swipe corrections skip incognito and password fields) — so they are
                // always listed under it.
                val sourceLabels = listOfNotNull(
                    stringResource(R.string.input_context_aware_title)
                        .takeIf { contextAwarePredictionsEnabled },
                    stringResource(R.string.input_personalized_learning_title)
                        .takeIf { personalizedLearningEnabled },
                    stringResource(R.string.privacy_learned_source_selections),
                    stringResource(R.string.privacy_learned_source_swipe_corrections)
                )
                // The master gate outranks every source, so with it off nothing is
                // recording regardless of the toggles.
                val recordingNow = if (onDeviceLearningEnabled) sourceLabels else emptyList()
                Text(
                    text = if (recordingNow.isEmpty()) {
                        stringResource(R.string.privacy_learned_sources_none)
                    } else {
                        stringResource(
                            R.string.privacy_learned_sources,
                            recordingNow.joinToString(", ")
                        )
                    },
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            // Open the panel that owns the three source toggles. The
                            // scroll only lands once the target has been composed (it
                            // registers its position then); expanding is the part that
                            // always works, so the control is reachable either way.
                            inputSectionExpanded = true
                            wordPredictionAdvancedExpanded = true
                            scrollToSetting("context_aware_predictions")
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.privacy_learned_manage)) }
                    OutlinedButton(
                        onClick = { showForgetLearnedDataDialog = true },
                        enabled = counts != null && !counts.isEmpty,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    ) { Text(stringResource(R.string.privacy_learned_forget)) }
                }

                if (showForgetLearnedDataDialog) {
                    AlertDialog(
                        onDismissRequest = { showForgetLearnedDataDialog = false },
                        title = { Text(stringResource(R.string.privacy_forget_learned_title)) },
                        text = { Text(stringResource(R.string.privacy_learned_forget_body)) },
                        confirmButton = {
                            TextButton(onClick = {
                                showForgetLearnedDataDialog = false
                                val appContext = applicationContext
                                Thread {
                                    clearLearnedLanguageData(appContext)
                                    runOnUiThread { learnedRefreshKey++ }
                                }.start()
                            }) { Text(stringResource(R.string.common_delete)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { showForgetLearnedDataDialog = false }) {
                                Text(stringResource(R.string.common_cancel))
                            }
                        }
                    )
                }

                Text(
                    text = stringResource(R.string.privacy_local_collection_header),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
                )

                SettingsSwitch(
                    title = stringResource(R.string.privacy_swipe_pattern_title),
                    description = stringResource(R.string.privacy_swipe_pattern_desc),
                    checked = privacyCollectSwipe,
                    onCheckedChange = {
                        privacyCollectSwipe = it
                        saveSetting("privacy_collect_swipe", it)
                    }
                )

                SettingsSwitch(
                    title = stringResource(R.string.privacy_performance_metrics_title),
                    description = stringResource(R.string.privacy_performance_metrics_desc),
                    checked = privacyCollectPerformance,
                    onCheckedChange = {
                        privacyCollectPerformance = it
                        saveSetting("privacy_collect_performance", it)
                    }
                )

                // DEFERRED BY DESIGN (was a TODO; clarified 2026-08-06): the Error
                // Reports toggle stays hidden because no error-logging pipeline
                // exists — shipping the switch would be a placebo control, which
                // this settings screen must never do. If an error-report feature
                // is ever built, it should use async file logging (no keystroke
                // latency impact) and surface its toggle here, behind the same
                // privacy framing as the other collection switches.

                // Collected Data Stats and Export
                Text(
                    text = stringResource(R.string.privacy_collected_data_header),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
                )

                // Show stats. Keyed on a refresh counter: a keyless remember{} froze
                // the totals for the whole composition, so after Delete emptied the
                // store the old count and the export buttons stayed on screen. The
                // handler used to paper over that by recreate()-ing the activity,
                // which collapsed every section and threw away the user's scroll
                // position — bumping the key re-reads just this block instead.
                var collectedRefreshKey by remember { mutableIntStateOf(0) }
                val stats = remember(collectedRefreshKey) {
                    try {
                        tribixbite.cleverkeys.ml.SwipeMLDataStore.getInstance(this@PrivacySection).getStatistics()
                    } catch (e: Exception) {
                        null
                    }
                }

                if (stats != null && stats.totalCount > 0) {
                    Text(
                        text = stringResource(
                            R.string.privacy_swipe_stats,
                            stats.totalCount,
                            stats.uniqueWords
                        ),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )

                    // Export buttons row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { exportSwipeDataJSON() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.privacy_export_json))
                        }
                        OutlinedButton(
                            onClick = { exportSwipeDataNDJSON() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.privacy_export_ndjson))
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // View and Delete buttons row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { viewCollectedData() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.common_view))
                        }
                        OutlinedButton(
                            onClick = { deleteCollectedData { collectedRefreshKey++ } },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Text(stringResource(R.string.common_delete))
                        }
                    }
                } else {
                    Text(
                        text = stringResource(R.string.privacy_no_swipe_data),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }

                // Performance Metrics Section
                Text(
                    text = stringResource(R.string.privacy_performance_header),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
                )

                val perfStats = remember {
                    try {
                        SwipePerformanceStats.getInstance(this@PrivacySection)
                    } catch (e: Exception) {
                        null
                    }
                }

                if (perfStats != null && perfStats.hasStats()) {
                    Text(
                        text = stringResource(
                            R.string.privacy_perf_stats,
                            perfStats.getTotalPredictions(),
                            perfStats.getAverageInferenceTime(),
                            perfStats.getTop1Accuracy()
                        ),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { viewPerfStats() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.common_view))
                        }
                        OutlinedButton(
                            onClick = { exportPerfStats() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.common_export))
                        }
                    }
                } else {
                    Text(
                        text = stringResource(R.string.privacy_no_perf_data),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }
            }
}
