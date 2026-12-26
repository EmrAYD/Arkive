package com.eayd.arkive.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import com.eayd.arkive.data.FolderLocations
import com.eayd.arkive.i18n.Txt
import com.eayd.arkive.utils.shortenMiddle
import com.eayd.arkive.viewmodel.FolderTreeRow
import com.eayd.arkive.viewmodel.MoveFolderState
import com.eayd.arkive.viewmodel.MoveFolderViewModel
import com.eayd.arkive.viewmodel.ROOT_FOLDER_ID
import com.eayd.arkive.viewmodel.commonPlace

/** Bir alt katın satırı ne kadar içeriden başlar; çok derin klasörlerde ada yer kalsın diye sınırlıdır. */
private val INDENT = 16.dp
private const val MAX_INDENT_DEPTH = 6

/**
 * Klasör seçme penceresi: bütün klasörler tek bir ağaçta görünür, dokunulan klasör hedef olarak işaretlenir ve alt
 * klasörleri altında açılır. Hedef, düğmelerin üstünde cümleyle de yazılır ("“Tez” klasörüne taşınacak.").
 *
 * "Taşı" için ve [uploading] true ise "Paylaş > Arkive" ile gelen dosyaların yükleneceği klasör için kullanılır.
 */
@Composable
fun MoveFolderDialog(
    /** Taşınan ya da yüklenen öğeler, ör. "“rapor.pdf”" ya da "3 öğe". */
    summary: String,
    currentParentIds: List<String?>,
    excludedFolderIds: Set<String>,
    moving: Boolean,
    error: String?,
    onMove: (targetFolderId: String?, targetName: String) -> Unit,
    onDismiss: () -> Unit,
    /** Hangi sayfanın klasörleri gösterilir. */
    location: String = FolderLocations.HOME,
    uploading: Boolean = false,
    viewModel: MoveFolderViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsState()
    LaunchedEffect(viewModel, location) {
        viewModel.start(
            location = location,
            currentPlaceId = if (uploading) null else commonPlace(currentParentIds),
            // Yüklemede Ana Sayfa baştan seçilidir; taşımada hedefi kullanıcı seçer.
            selectedId = if (uploading) ROOT_FOLDER_ID else null,
        )
    }
    DisposableEffect(viewModel) { onDispose { viewModel.clear() } }

    val rows = remember(state, excludedFolderIds) { state.rows(excludedFolderIds) }
    val what = shortenMiddle(summary)

    AlertDialog(
        onDismissRequest = { if (!moving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.padding(horizontal = 16.dp),
        title = { Text(if (uploading) Txt.browser.shareTitle else Txt.common.move) },
        text = {
            Column {
                Text(
                    text = if (uploading) Txt.browser.uploadQuestion(what) else Txt.browser.moveQuestion(what),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))

                // Yükseklik sabit: klasörler açılınca pencere büyüyüp satırlar parmağın altından kaymasın.
                Box(Modifier.fillMaxWidth().weight(1f, fill = false).height(280.dp)) {
                    val rootError = state.rootError
                    when {
                        rootError != null -> ErrorRetry(rootError, { viewModel.retry() }, Modifier.align(Alignment.Center))

                        !state.isLoaded -> ListSkeleton(Modifier.fillMaxWidth(), rows = 4, contentPadding = PaddingValues(0.dp))

                        else -> FolderTree(state, rows, enabled = !moving, viewModel = viewModel)
                    }
                }

                TextButton(enabled = !moving && state.isLoaded, onClick = viewModel::askNewFolder) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(Txt.browser.newFolder)
                }
                Spacer(Modifier.height(4.dp))
                TargetText(state, rows, uploading)
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !moving && state.isLoaded && state.selectedId != null,
                onClick = {
                    val folder = state.selectedFolder
                    if (folder != null) onMove(folder.id, folder.name)
                    else if (state.isRootSelected) onMove(null, state.rootName)
                },
            ) { Text(if (uploading) Txt.browser.upload else Txt.common.move) }
        },
        dismissButton = { TextButton(enabled = !moving, onClick = onDismiss) { Text(Txt.common.cancel) } },
    )

    state.newFolder?.let { form ->
        NameDialog(
            title = form.parent?.let { Txt.browser.newFolderIn(shortenMiddle(it.name, 24)) } ?: Txt.browser.newFolderInHome,
            confirmLabel = Txt.common.create,
            label = Txt.browser.folderName,
            initialName = "",
            saving = form.saving,
            serverError = form.error,
            onConfirm = viewModel::createFolder,
            onDismiss = viewModel::cancelNewFolder,
        )
    }
}

/** Seçilen hedefi cümleyle yazar; seçim yoksa ne yapılacağını söyler. */
@Composable
private fun TargetText(state: MoveFolderState, rows: List<FolderTreeRow>, uploading: Boolean) {
    val folder = state.selectedFolder
    val nothingToChoose = state.isLoaded && rows.none { it is FolderTreeRow.Folder && !it.isCurrentPlace }
    val chosen = folder != null || state.isRootSelected
    val text = when {
        folder != null -> {
            val name = shortenMiddle(folder.name)
            if (uploading) Txt.browser.willUploadTo(name) else Txt.browser.willMoveTo(name)
        }
        state.isRootSelected -> if (uploading) Txt.browser.willUploadToHome else Txt.browser.willMoveToHome
        nothingToChoose -> Txt.browser.noOtherFolder
        else -> Txt.browser.pickFolderHint
    }
    // Hep iki satırlık yer ayrılır: seçim değişince pencerenin boyu oynamasın.
    Text(
        text = text,
        style = if (chosen) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
        color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        minLines = 2,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun BoxScope.FolderTree(
    state: MoveFolderState,
    rows: List<FolderTreeRow>,
    enabled: Boolean,
    viewModel: MoveFolderViewModel,
) {
    val listState = rememberLazyListState()
    val scrollTarget = state.scrollTarget
    LaunchedEffect(scrollTarget) {
        val target = scrollTarget ?: return@LaunchedEffect
        val index = rows.indexOfFirst { it is FolderTreeRow.Folder && it.id == target.folderId }
        if (index < 0) return@LaunchedEffect
        // Yeni satırlar yerleşsin; görünen satırlar ondan sonra doğru okunur.
        withFrameNanos { }
        val visible = listState.layoutInfo.visibleItemsInfo
        val first = visible.firstOrNull()?.index ?: 0
        val last = visible.lastOrNull()?.index ?: 0
        // Klasörün kendisi ve ilk iki alt klasörü görünmüyorsa klasör listenin üstüne yakın bir yere kaydırılır.
        if (index < first || minOf(index + 2, rows.lastIndex) >= last) {
            listState.animateScrollToItem((index - 1).coerceAtLeast(0))
        }
    }
    // Listenin ayrı bir zemini yok; yalnızca devamı varsa o kenarda ince bir çizgi çıkar.
    val moreAbove by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val moreBelow by remember(listState) { derivedStateOf { listState.canScrollForward } }
    LazyColumn(state = listState) {
        items(rows, key = { it.key }) { row ->
            when (row) {
                is FolderTreeRow.Folder -> FolderRow(
                    row = row,
                    enabled = enabled,
                    onChoose = { viewModel.choose(row.id) },
                    onToggle = { viewModel.toggle(row.id) },
                )

                is FolderTreeRow.LoadError -> Text(
                    text = Txt.browser.subfoldersFailed,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = enabled) { viewModel.retry(row.parentId) }
                        .padding(start = indentOf(row.depth) + 12.dp, top = 12.dp, end = 12.dp, bottom = 12.dp),
                )
            }
        }
    }
    if (moreAbove) HorizontalDivider(Modifier.align(Alignment.TopCenter))
    if (moreBelow) HorizontalDivider(Modifier.align(Alignment.BottomCenter))
}

private fun indentOf(depth: Int) = INDENT * minOf(depth, MAX_INDENT_DEPTH)

/** Ağaçtaki bir klasör: açma oku, simge, ad ve seçim düğmesi. Öğelerin şu an bulunduğu klasör seçilemez. */
@Composable
private fun FolderRow(
    row: FolderTreeRow.Folder,
    enabled: Boolean,
    onChoose: () -> Unit,
    onToggle: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val action = when {
        !row.isCurrentPlace ->
            Modifier.selectable(selected = row.selected, enabled = enabled, role = Role.RadioButton, onClick = onChoose)
        row.canToggle -> Modifier.clickable(enabled = enabled, onClick = onToggle)
        else -> Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .then(if (row.selected) Modifier.background(colors.primaryContainer) else Modifier)
            .then(action)
            .heightIn(min = 48.dp)
            .padding(start = indentOf(row.depth), end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (row.folder == null) {
            Spacer(Modifier.width(12.dp))
            Icon(Icons.Filled.Home, contentDescription = null, tint = colors.primary, modifier = Modifier.size(24.dp))
        } else {
            ToggleArrow(row, enabled, onToggle)
            FolderIcon(folderAccent(row.folder.color), row.folder.emoji, 24.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(
                text = row.name,
                style = MaterialTheme.typography.bodyLarge,
                color = if (row.selected) colors.onPrimaryContainer else colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (row.isCurrentPlace) {
                Text(Txt.browser.currentPlace, style = MaterialTheme.typography.bodySmall, color = colors.outline)
            }
        }
        if (!row.isCurrentPlace) {
            Spacer(Modifier.width(8.dp))
            RadioButton(selected = row.selected, onClick = null, enabled = enabled)
        }
    }
}

/** Alt klasörleri açıp kapatan ok; yüklenirken dönen halka. Alt klasörü olmadığı bilinen klasörde yeri boş kalır. */
@Composable
private fun ToggleArrow(row: FolderTreeRow.Folder, enabled: Boolean, onToggle: () -> Unit) {
    val size = Modifier.size(width = 36.dp, height = 48.dp)
    when {
        row.loading -> Box(size, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        }

        row.canToggle -> Box(
            modifier = size.clip(RoundedCornerShape(8.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onToggle),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (row.open) Icons.Filled.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = if (row.open) Txt.browser.hideSubfolders(row.name) else Txt.browser.showSubfolders(row.name),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        }

        else -> Spacer(size)
    }
}
