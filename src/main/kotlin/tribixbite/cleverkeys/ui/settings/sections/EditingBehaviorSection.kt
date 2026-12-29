package tribixbite.cleverkeys.ui.settings.sections

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.Defaults
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.readEditBehaviorPreferences
import tribixbite.cleverkeys.ui.settings.SettingsSwitch
import tribixbite.cleverkeys.ui.settings.saveSetting

@Composable
internal fun SettingsActivity.EditingFormatControls() {
    Text(stringResource(R.string.edit_format_header))
    val line = remember { mutableStateOf(prefs.getBoolean("polish_review_line",true)) }
    SettingsSwitch(
        title = stringResource(R.string.pl_line_title),
        description = stringResource(R.string.pl_line_desc),
        checked = line.value,
        onCheckedChange = {
            line.value = it
            saveSetting("polish_review_line",it)
        }
    )
    val categories = listOf(
        "pl_review_spelling" to R.string.pl_review_spelling,
        "pl_review_accents" to R.string.pl_review_accents,
        "pl_review_endings" to R.string.pl_review_endings,
        "pl_review_context" to R.string.pl_review_context,
        "pl_review_punctuation" to R.string.pl_review_punctuation,
    )
    val actions = remember {
        categories.map { (key,_) ->
            mutableStateOf(runCatching { prefs.getInt(key,Defaults.REVIEW_ACTION) }.getOrDefault(1)
                .let { if (it in 0..2) it else 1 })
        }
    }
    if (line.value) {
        Text(stringResource(R.string.pl_review_help))
        val labels = listOf(R.string.review_off,R.string.pl_review_suggest,R.string.pl_review_apply)
        categories.forEachIndexed { index, (key,title) ->
            val action = actions[index]
            OutlinedButton(onClick = {
                action.value = (action.value+1)%3
                when (key) {
                    "pl_review_spelling" -> saveSetting("pl_review_spelling",action.value)
                    "pl_review_accents" -> saveSetting("pl_review_accents",action.value)
                    "pl_review_endings" -> saveSetting("pl_review_endings",action.value)
                    "pl_review_context" -> saveSetting("pl_review_context",action.value)
                    "pl_review_punctuation" -> saveSetting("pl_review_punctuation",action.value)
                    else -> Unit
                }
            }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(title)+" · "+stringResource(labels[action.value]))
            }
        }
    }
    val selectedSpelling = remember { mutableStateOf(prefs.getBoolean("polish_selected_spelling",false)) }
    SettingsSwitch(
        title = stringResource(R.string.pl_selected_spelling),
        description = stringResource(R.string.pl_selected_spelling_desc),
        checked = selectedSpelling.value,
        onCheckedChange = {
            selectedSpelling.value = it
            saveSetting("polish_selected_spelling",it)
        }
    )
    val numbers = remember { mutableStateOf(prefs.getBoolean("polish_number_layer",true)) }
    SettingsSwitch(
        title = stringResource(R.string.pl_number_layer),
        description = stringResource(R.string.pl_number_layer_desc),
        checked = numbers.value,
        onCheckedChange = {
            numbers.value = it
            saveSetting("polish_number_layer",it)
        }
    )
    SettingsSwitch(
        title = stringResource(R.string.edit_punctuation_remove_space_title), description = "",
        checked = editBehavior.punctuationRemoveSpace, enabled = smartPunctuationEnabled,
        onCheckedChange = {
            editBehavior = editBehavior.copy(punctuationRemoveSpace = it)
            saveSetting("punctuation_remove_space", it)
        }
    )
    SettingsSwitch(
        title = stringResource(R.string.edit_punctuation_add_space_title), description = "",
        checked = editBehavior.punctuationAddSpace, enabled = smartPunctuationEnabled,
        onCheckedChange = {
            editBehavior = editBehavior.copy(punctuationAddSpace = it)
            saveSetting("punctuation_add_space", it)
        }
    )
    SettingsSwitch(
        title = stringResource(R.string.edit_format_search_fields_title), description = "",
        checked = editBehavior.formatSearchFields, enabled = true,
        onCheckedChange = {
            editBehavior = editBehavior.copy(formatSearchFields = it)
            saveSetting("format_search_fields", it)
        }
    )
    SettingsSwitch(
        title = stringResource(R.string.edit_numeric_period_caps_title), description = "",
        checked = editBehavior.numericPeriodCaps, enabled = autoCapitalizationEnabled,
        onCheckedChange = {
            editBehavior = editBehavior.copy(numericPeriodCaps = it)
            saveSetting("numeric_period_caps", it)
        }
    )
    SettingsSwitch(
        title = stringResource(R.string.edit_shift_word_case_title), description = "",
        checked = editBehavior.shiftWordCase, enabled = true,
        onCheckedChange = {
            editBehavior = editBehavior.copy(shiftWordCase = it)
            saveSetting("shift_word_case", it)
        }
    )
    SettingsSwitch(
        title = stringResource(R.string.edit_shift_word_end_title), description = "",
        checked = editBehavior.shiftWordEnd, enabled = editBehavior.shiftWordCase,
        onCheckedChange = {
            editBehavior = editBehavior.copy(shiftWordEnd = it)
            saveSetting("shift_word_end", it)
        }
    )
    Text(stringResource(R.string.edit_format_help))
    OutlinedButton(onClick = {
        val editor = prefs.edit()
        editor.remove("polish_review_line")
        line.value = true
        categories.forEachIndexed { i,(key,_) ->
            editor.remove(key)
            actions[i].value = Defaults.REVIEW_ACTION
        }
        editor.remove("polish_selected_spelling")
        selectedSpelling.value = false
        editor.remove("polish_number_layer")
        numbers.value = true
        editor.remove("punctuation_remove_space")
        editor.remove("punctuation_add_space")
        editor.remove("format_search_fields")
        editor.remove("numeric_period_caps")
        editor.remove("shift_word_case")
        editor.remove("shift_word_end")
        editor.apply()
        editBehavior = readEditBehaviorPreferences(prefs)
    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.extra_keys_reset)) }
}

@Composable
internal fun SettingsActivity.EditingSuggestionControls() {
    SettingsSwitch(
        title = stringResource(R.string.edit_show_case_variants_title), description = "",
        checked = editBehavior.showCaseVariants, enabled = true,
        onCheckedChange = {
            editBehavior = editBehavior.copy(showCaseVariants = it)
            saveSetting("show_case_variants", it)
        }
    )
    SettingsSwitch(
        title = stringResource(R.string.edit_exact_add_first_title), description = "",
        checked = editBehavior.exactAddFirst, enabled = showExactTypedWord,
        onCheckedChange = {
            editBehavior = editBehavior.copy(exactAddFirst = it)
            saveSetting("exact_add_first", it)
        }
    )
    SettingsSwitch(
        title = stringResource(R.string.edit_reset_suggestions_on_delete_title), description = "",
        checked = editBehavior.resetSuggestionsOnDelete, enabled = true,
        onCheckedChange = {
            editBehavior = editBehavior.copy(resetSuggestionsOnDelete = it)
            saveSetting("reset_suggestions_on_delete", it)
        }
    )
    OutlinedButton(onClick = {
        val editor = prefs.edit()
        editor.remove("show_case_variants")
        editor.remove("exact_add_first")
        editor.remove("reset_suggestions_on_delete")
        editor.apply()
        editBehavior = readEditBehaviorPreferences(prefs)
    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.extra_keys_reset)) }
}
