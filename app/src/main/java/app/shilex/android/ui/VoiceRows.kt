package app.shilex.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.shilex.android.Branding
import app.shilex.android.assistant.VoiceService
import app.shilex.android.data.Settings as AppSettings

/** One choice from a short list, as a settings row with a menu. */
@Composable
fun <T> ChoiceRow(title: String, detail: String, choices: List<Pair<T, String>>, current: T, onChange: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var value by remember { mutableStateOf(current) }
    InfoRow(title, detail) {
        Box {
            TextButton(onClick = { open = true }) { Text(choices.firstOrNull { it.first == value }?.second?.substringBefore(" (") ?: "") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                choices.forEach { (choice, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = {
                        value = choice
                        onChange(choice)
                        open = false
                    })
                }
            }
        }
    }
}

/** Settings rows: Gemini's voice, how loud Shilex speaks, and the listening sign. */
@Composable
fun VoiceRows() {
    val context = LocalContext.current
    val prefs = remember { AppSettings(context) }
    var wakeWord by remember { mutableStateOf(prefs.wakeWord) }
    SwitchRow(
        "Wake word (\"Hey Shilex\" / \"Hey Siri\")",
        "Listen in standby so you can wake ${Branding.ASSISTANT_NAME} hands-free.",
        wakeWord,
    ) {
        wakeWord = it
        prefs.wakeWord = it
        if (it) VoiceService.startStandby(context) else VoiceService.stop(context)
    }
    ChoiceRow(
        "${Branding.ASSISTANT_NAME}'s voice",
        "The voice ${Branding.ASSISTANT_NAME} uses for longer answers. Short replies use the phone's voice.",
        GEMINI_VOICES,
        prefs.voice.takeIf { v -> GEMINI_VOICES.any { it.first == v } } ?: "Puck",
    ) { prefs.voice = it }
    ChoiceRow(
        "Listening sign",
        "The sign at the top of the screen while ${Branding.ASSISTANT_NAME} listens in other apps.",
        listOf(AppSettings.SIGN_SMALL to "Small", AppSettings.SIGN_BIG to "Big", AppSettings.SIGN_OFF to "Off"),
        prefs.listeningSign,
    ) { prefs.listeningSign = it }
}

/** Gemini Live's built-in voices. */
private val GEMINI_VOICES = listOf(
    "Puck" to "Puck (male, upbeat)",
    "Charon" to "Charon (male, calm)",
    "Fenrir" to "Fenrir (male, lively)",
    "Orus" to "Orus (male, firm)",
    "Kore" to "Kore (female, firm)",
    "Aoede" to "Aoede (female, easy-going)",
    "Leda" to "Leda (female, young)",
    "Zephyr" to "Zephyr (female, bright)",
)
