package org.futo.inputmethod.latin.uix.settings.pages

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import org.futo.inputmethod.latin.R
import org.futo.inputmethod.latin.uix.LEARN_FROM_VOICE_EDITS
import org.futo.inputmethod.latin.uix.VoiceEditTracker
import org.futo.inputmethod.latin.uix.settings.ScreenTitle
import org.futo.inputmethod.latin.uix.settings.ScrollableList
import org.futo.inputmethod.latin.uix.settings.SettingItem
import org.futo.inputmethod.latin.uix.settings.Tip
import org.futo.inputmethod.latin.uix.settings.useDataStoreValue
import org.futo.inputmethod.latin.uix.theme.Typography
import org.futo.inputmethod.latin.uix.utils.MyFixes
import org.futo.inputmethod.latin.uix.utils.SpokenPunctuation

/** A correction as shown: a mark with its spoken word, ", (comma)", else the word itself. */
private fun shown(correction: String): String =
    SpokenPunctuation.wordFor(correction)?.let { "$correction  ($it)" } ?: correction

/** A correction as written in the edit box: a mark as its spoken word. */
private fun editable(correction: String): String =
    SpokenPunctuation.wordFor(correction) ?: correction

@Composable
private fun SectionHeading(text: String) {
    Text(
        text,
        style = Typography.Heading.Regular,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(16.dp, 24.dp, 16.dp, 8.dp)
    )
}

/**
 * Misheard word fixes: the ones the user wrote, which they can add, change and delete, and the
 * ones learned from their edits, which they can delete. Everything stays on the phone.
 */
@Composable
fun VoiceFixesScreen(navController: NavHostController = rememberNavController()) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val learning = useDataStoreValue(LEARN_FROM_VOICE_EDITS)

    var mine by remember { mutableStateOf(VoiceEditTracker.myFixes(context)) }
    var learned by remember { mutableStateOf(VoiceEditTracker.learnedFixes(context)) }

    // The fix being edited: null when the dialog is closed, a blank fix when adding one.
    var editing by remember { mutableStateOf<MyFixes.Fix?>(null) }
    var confirmForget by remember { mutableStateOf(false) }

    fun saveMine(fixes: MyFixes) {
        mine = fixes
        VoiceEditTracker.setMyFixes(context, scope, fixes)
    }

    ScrollableList {
        ScreenTitle(stringResource(R.string.voice_input_settings_learned_fixes), showBack = true, navController)
        Tip(stringResource(R.string.voice_fixes_tip))

        SectionHeading(stringResource(R.string.voice_fixes_mine))
        SettingItem(
            title = stringResource(R.string.voice_fixes_add),
            onClick = { editing = MyFixes.Fix("", emptyList()) }
        ) {
            Icon(Icons.Default.Add, contentDescription = null)
        }
        if (mine.fixes.isEmpty()) {
            Tip(stringResource(R.string.voice_fixes_mine_none))
        }
        mine.fixes.forEach { fix ->
            SettingItem(
                title = stringResource(R.string.voice_fixes_arrow, fix.heard.joinToString(", "), shown(fix.correction)),
                subtitle = stringResource(R.string.voice_fixes_mine_subtitle),
                onClick = { editing = fix }
            ) {
                IconButton(onClick = { saveMine(mine.without(fix.correction)) }) {
                    Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.voice_fixes_remove))
                }
            }
        }

        SectionHeading(stringResource(R.string.voice_fixes_learned))
        if (!learning && learned.isNotEmpty()) {
            Tip(stringResource(R.string.voice_fixes_learned_off))
        }
        if (learned.isEmpty()) {
            Tip(stringResource(R.string.voice_fixes_learned_none))
        }
        learned.forEach { fix ->
            SettingItem(
                title = stringResource(R.string.voice_fixes_arrow, fix.heard, shown(fix.correction)),
                subtitle = if (fix.active) {
                    stringResource(R.string.voice_fixes_learned_active, fix.times)
                } else {
                    stringResource(R.string.voice_fixes_learned_waiting, fix.times)
                }
            ) {
                IconButton(onClick = {
                    VoiceEditTracker.removeLearned(context, scope, fix.heard, fix.correction)
                    learned = VoiceEditTracker.learnedFixes(context)
                }) {
                    Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.voice_fixes_remove))
                }
            }
        }

        if (learned.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            SettingItem(
                title = stringResource(R.string.voice_fixes_forget_all),
                onClick = { confirmForget = true }
            ) { }
        }
        Spacer(modifier = Modifier.height(32.dp))
    }

    editing?.let { fix ->
        EditFixDialog(
            fix = fix,
            onDismiss = { editing = null },
            onSave = { updated ->
                saveMine(mine.with(updated, replacing = fix.correction.ifEmpty { null }))
                editing = null
            },
            onDelete = if (fix.correction.isNotEmpty()) {
                {
                    saveMine(mine.without(fix.correction))
                    editing = null
                }
            } else null
        )
    }

    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text(stringResource(R.string.voice_input_settings_learned_fixes_forget_title)) },
            text = { Text(stringResource(R.string.voice_input_settings_learned_fixes_forget_text)) },
            confirmButton = {
                TextButton(onClick = {
                    VoiceEditTracker.forget(context)
                    learned = VoiceEditTracker.learnedFixes(context)
                    confirmForget = false
                }) { Text(stringResource(R.string.voice_input_settings_learned_fixes_forget)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmForget = false }) {
                    Text(stringResource(R.string.voice_input_settings_learned_fixes_keep))
                }
            }
        )
    }
}

@Composable
private fun EditFixDialog(
    fix: MyFixes.Fix,
    onDismiss: () -> Unit,
    onSave: (MyFixes.Fix) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var target by remember { mutableStateOf(editable(fix.correction)) }
    var heard by remember { mutableStateOf(fix.heard.joinToString(", ")) }
    val correction = MyFixes.normalizeCorrection(target)
    val heardList = MyFixes.splitHeard(heard)
    val canSave = correction.isNotEmpty() && heardList.isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.voice_fixes_dialog_title)) },
        text = {
            Column {
                TextField(
                    value = heard,
                    onValueChange = { heard = it },
                    label = { Text(stringResource(R.string.voice_fixes_dialog_heard)) },
                    supportingText = { Text(stringResource(R.string.voice_fixes_dialog_heard_hint)) },
                )
                Spacer(modifier = Modifier.height(8.dp))
                TextField(
                    value = target,
                    onValueChange = { target = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.voice_fixes_dialog_target)) },
                    supportingText = { Text(stringResource(R.string.voice_fixes_dialog_target_hint)) },
                )
            }
        },
        confirmButton = {
            TextButton(enabled = canSave, onClick = { onSave(MyFixes.Fix(correction, heardList)) }) {
                Text(stringResource(R.string.voice_fixes_save))
            }
        },
        dismissButton = {
            if (onDelete != null) {
                TextButton(onClick = onDelete) { Text(stringResource(R.string.voice_fixes_delete)) }
            }
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.voice_fixes_cancel)) }
        }
    )
}
