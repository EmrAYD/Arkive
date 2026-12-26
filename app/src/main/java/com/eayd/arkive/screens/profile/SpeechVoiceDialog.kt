package com.eayd.arkive.screens.profile

import android.speech.tts.Voice
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.eayd.arkive.ai.SpeechSettings
import com.eayd.arkive.ai.VoicePreview
import com.eayd.arkive.i18n.AppLanguage
import com.eayd.arkive.i18n.Txt
import com.eayd.arkive.ui.components.openVoiceInstall

/**
 * Özetleri okuyan sesi seçme penceresi.
 *
 * Türkçe özetlerde en üstte telefonda çalışan doğal ses (varsayılan) yer alır; altında metin okuma motorunun
 * telefona yüklü, internetsiz çalışan sesleri listelenir. Her seçenek deneme metniyle dinlenebilir.
 */
@Composable
internal fun SpeechVoiceDialog(language: AppLanguage, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val preview = remember(language) { VoicePreview(context, language) }
    DisposableEffect(preview) {
        preview.open()
        onDispose { preview.close() }
    }
    val phone by preview.state.collectAsState()
    val natural by preview.natural.collectAsState()
    val playing by preview.playing.collectAsState()
    val saved by SpeechSettings.voice(context).collectAsState()
    var selected by remember(saved) { mutableStateOf(saved) }

    val phoneNames = (phone as? VoicePreview.State.Ready)?.voices?.map { it.name }.orEmpty()
    val naturalOffered = natural != VoicePreview.Natural.Hidden
    // Kaydedilen seçim burada gösterilemiyorsa (İngilizce özette doğal ses, silinmiş telefon sesi) otomatik görünür.
    val shown = when {
        selected == SpeechSettings.NATURAL && naturalOffered -> selected
        selected in phoneNames -> selected
        selected == SpeechSettings.NATURAL -> SpeechSettings.PHONE_AUTO
        selected == SpeechSettings.PHONE_AUTO -> selected
        phone is VoicePreview.State.Loading -> selected
        else -> SpeechSettings.PHONE_AUTO
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Txt.speech.voiceTitle) },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                Text(Txt.speech.voiceHint, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                if (naturalOffered) {
                    VoiceRow(
                        title = Txt.speech.voiceNatural,
                        detail = Txt.speech.voiceNaturalDetail,
                        note = if (natural == VoicePreview.Natural.Missing) Txt.speech.voiceNaturalMissing else null,
                        selected = shown == SpeechSettings.NATURAL,
                        playing = playing == SpeechSettings.NATURAL,
                        canPlay = natural == VoicePreview.Natural.Available,
                        onSelect = { selected = SpeechSettings.NATURAL },
                        onPlay = { preview.toggle(SpeechSettings.NATURAL) },
                    )
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text(Txt.speech.voicePhoneHeader, style = MaterialTheme.typography.titleSmall)
                }
                when (val s = phone) {
                    VoicePreview.State.Loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.padding(8.dp).size(24.dp))
                        Text(Txt.speech.voiceLoading)
                    }
                    VoicePreview.State.NoEngine -> Text(Txt.speech.noEngine, color = MaterialTheme.colorScheme.error)
                    VoicePreview.State.NoVoice -> {
                        Text(Txt.speech.noVoice(languageName(language)), color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { openVoiceInstall(context) }) { Text(Txt.speech.installVoice) }
                    }
                    is VoicePreview.State.Ready -> {
                        VoiceRow(
                            title = Txt.speech.voiceAuto,
                            detail = Txt.speech.voiceAutoDetail,
                            selected = shown == SpeechSettings.PHONE_AUTO,
                            playing = playing == SpeechSettings.PHONE_AUTO,
                            onSelect = { selected = SpeechSettings.PHONE_AUTO },
                            onPlay = { preview.toggle(SpeechSettings.PHONE_AUTO) },
                        )
                        s.voices.forEachIndexed { index, option ->
                            VoiceRow(
                                title = Txt.speech.voiceName(index + 1),
                                detail = "${qualityText(option.quality)} · ${option.name}",
                                selected = shown == option.name,
                                playing = playing == option.name,
                                onSelect = { selected = option.name },
                                onPlay = { preview.toggle(option.name) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = phone is VoicePreview.State.Ready || (naturalOffered && shown == SpeechSettings.NATURAL),
                onClick = {
                    SpeechSettings.setVoice(context, shown)
                    onDismiss()
                },
            ) { Text(Txt.common.save) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(Txt.common.cancel) } },
    )
}

@Composable
private fun VoiceRow(
    title: String,
    detail: String,
    selected: Boolean,
    playing: Boolean,
    onSelect: () -> Unit,
    onPlay: () -> Unit,
    note: String? = null,
    canPlay: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            if (note != null) {
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
        IconButton(onClick = onPlay, enabled = canPlay || playing) {
            if (playing) {
                Icon(Icons.Filled.Stop, contentDescription = Txt.speech.stop)
            } else {
                Icon(Icons.Filled.PlayArrow, contentDescription = Txt.speech.listen)
            }
        }
    }
}

private fun qualityText(quality: Int): String = when {
    quality >= Voice.QUALITY_VERY_HIGH -> Txt.speech.qualityVeryHigh
    quality >= Voice.QUALITY_HIGH -> Txt.speech.qualityHigh
    quality >= Voice.QUALITY_NORMAL -> Txt.speech.qualityNormal
    else -> Txt.speech.qualityLow
}

private fun languageName(language: AppLanguage): String = when (language) {
    AppLanguage.Turkish -> Txt.speech.turkish
    AppLanguage.English -> Txt.speech.english
}
