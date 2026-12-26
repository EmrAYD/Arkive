package com.eayd.arkive.screens.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.eayd.arkive.data.VisualMatchDto
import com.eayd.arkive.i18n.Txt
import com.eayd.arkive.ui.components.AiIcons
import com.eayd.arkive.ui.components.FileGlyph
import com.eayd.arkive.utils.SearchText
import com.eayd.arkive.utils.formatBytes
import com.eayd.arkive.utils.formatServerDateTime
import com.eayd.arkive.viewmodel.AssistantViewModel
import com.eayd.arkive.viewmodel.ChatMessage
import com.eayd.arkive.viewmodel.FoundFile

/**
 * Asistan (sohbet) ekranı: "son yüklediğim 5 dosya", "PDF'leri göster", "özeti çıkarılmış belgeler" gibi sorular.
 * Bulunan dosyaya dokununca ön izlemesi açılır.
 */
@Composable
fun AssistantScreen(
    onBack: () -> Unit,
    onOpenFile: (fileId: String) -> Unit,
    viewModel: AssistantViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsState()
    val keyboard = LocalSoftwareKeyboardController.current
    // Asistana geri dönülünce sohbet en alttan açılır.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = state.messages.lastIndex.coerceAtLeast(0))
    val last = state.messages.lastOrNull()

    // Yeni mesajda ve cevap gelince en alta kayar.
    LaunchedEffect(state.messages.size, (last as? ChatMessage.Bot)?.loading) {
        if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.lastIndex)
    }

    fun send(text: String) {
        viewModel.send(text)
        keyboard?.hide()
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = Txt.common.back)
            }
            BotAvatar()
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(Txt.assistant.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = Txt.assistant.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            IconButton(onClick = viewModel::clear, enabled = state.messages.size > 1) {
                Icon(Icons.Outlined.DeleteSweep, contentDescription = Txt.assistant.clear)
            }
        }
        HorizontalDivider()

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            items(state.messages, key = { it.id }) { message ->
                when (message) {
                    is ChatMessage.User -> UserBubble(message.text)
                    is ChatMessage.Bot -> BotReply(
                        message = message,
                        onOpenFile = onOpenFile,
                        onRetry = { viewModel.retry(message.id) },
                        onMore = { viewModel.showMore(message.id) },
                    )
                }
            }
        }

        HorizontalDivider()
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        ) {
            items(Txt.assistant.suggestions) { suggestion ->
                SuggestionChip(onClick = { send(suggestion) }, label = { Text(suggestion) }, enabled = !state.busy)
            }
        }
        OutlinedTextField(
            value = state.input,
            onValueChange = viewModel::setInput,
            placeholder = { Text(Txt.assistant.inputHint) },
            shape = RoundedCornerShape(28.dp),
            maxLines = 4,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (!state.busy) send(state.input) }),
            trailingIcon = {
                IconButton(onClick = { send(state.input) }, enabled = state.input.isNotBlank() && !state.busy) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = Txt.assistant.send)
                }
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

/** Asistanın yuvarlak simgesi. */
@Composable
private fun BotAvatar() {
    Box(
        modifier = Modifier.size(32.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.SmartToy,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(18.dp),
        )
    }
}

/** Kullanıcının sorusu: sağda, ana renkte balon. */
@Composable
private fun UserBubble(text: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Surface(
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 4.dp),
            modifier = Modifier.widthIn(max = 300.dp),
        ) {
            Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
        }
    }
}

/** Asistanın cevabı: solda balon, altında bulunan dosyalar ve gerekirse "Daha fazla göster" ya da "Tekrar dene". */
@Composable
private fun BotReply(
    message: ChatMessage.Bot,
    onOpenFile: (String) -> Unit,
    onRetry: () -> Unit,
    onMore: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        BotAvatar()
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                color = if (message.failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (message.failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                shape = RoundedCornerShape(topStart = 4.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 18.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (message.loading) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(message.text, style = MaterialTheme.typography.bodyLarge)
                }
            }

            if (message.failed) {
                TextButton(onClick = onRetry) { Text(Txt.assistant.retry) }
            }

            if (!message.loading) {
                message.files.forEach { found -> FoundFileRow(found, onClick = { onOpenFile(found.file.id) }) }
            }

            val more = message.moreCount
            if (more != null && !message.loading) {
                if (message.loadingMore) {
                    CircularProgressIndicator(Modifier.padding(start = 12.dp).size(20.dp), strokeWidth = 2.dp)
                } else {
                    TextButton(onClick = onMore) { Text(Txt.assistant.showMore(more)) }
                }
            }
        }
    }
}

/**
 * Bulunan bir dosya: simge, ad (özeti varsa yapay zeka simgesiyle), yeri, boyutu ve yüklenme tarihi. Görselde
 * bulunduysa eşleşen parça (sayfa, video saniyesi...) ve Gemma'nın onayı da yazılır.
 */
@Composable
private fun FoundFileRow(found: FoundFile, onClick: () -> Unit) {
    val file = found.file
    Card(
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FileGlyph(file.mimeType)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = file.name,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (file.hasSummary) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            imageVector = AiIcons.Filled,
                            contentDescription = Txt.assistant.hasSummary,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Text(
                    text = "${SearchText.place(Txt.home.home, found.path)} · ${formatBytes(file.size)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formatServerDateTime(file.createdAt),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                )
                found.match?.let { match ->
                    Text(
                        text = matchLabel(match),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** Görselde eşleşen parça, ör. "Sayfa 3 · Gemma doğruladı". */
private fun matchLabel(match: VisualMatchDto): String {
    val place = when (match.kind) {
        "page" -> Txt.assistant.matchPage(match.position ?: 1)
        "embedded" -> Txt.assistant.matchEmbedded(match.position ?: 1)
        "frame" -> Txt.assistant.matchFrame(clock(match.position ?: 0))
        else -> Txt.assistant.matchImage
    }
    return if (match.verified == true) "$place · ${Txt.assistant.verified}" else place
}

/** Saniyeyi "0:35" ya da "1:02:05" biçiminde yazar. */
internal fun clock(seconds: Int): String {
    val s = seconds.coerceAtLeast(0)
    return if (s >= 3600) {
        "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60)
    } else {
        "%d:%02d".format(s / 60, s % 60)
    }
}
