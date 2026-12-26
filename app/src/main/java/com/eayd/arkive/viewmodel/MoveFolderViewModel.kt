package com.eayd.arkive.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.eayd.arkive.data.ApiClient
import com.eayd.arkive.data.CreateFolderRequest
import com.eayd.arkive.data.FolderChanges
import com.eayd.arkive.data.FolderDto
import com.eayd.arkive.data.FolderLocations
import com.eayd.arkive.i18n.Txt
import com.eayd.arkive.utils.toApiErrorMessage
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Klasör ağacında sayfanın en üstünün (Ana Sayfa) kimliği; gerçek bir klasörün kimliği boş olamaz. */
const val ROOT_FOLDER_ID = ""

/** Bulunulan klasöre kadar olan yol aranırken en çok çıkılacak kat. */
private const val MAX_DEPTH = 50

/** Klasör ağacındaki bir satır. */
sealed interface FolderTreeRow {

    /** Listedeki yeri belirleyen anahtar. */
    val key: String
    val depth: Int

    data class Folder(
        val id: String,
        /** Sayfanın en üstü ise null. */
        val folder: FolderDto?,
        val name: String,
        override val depth: Int,
        val open: Boolean,
        val loading: Boolean,
        /** Açma okunun gösterilip gösterilmeyeceği; alt klasörü olmadığı bilinen klasörde gösterilmez. */
        val canToggle: Boolean,
        /** Taşınan öğeler zaten burada; hedef olarak seçilemez. */
        val isCurrentPlace: Boolean,
        val selected: Boolean,
    ) : FolderTreeRow {
        override val key: String get() = "folder:$id"
    }

    /** Alt klasörleri yüklenemeyen klasörün altındaki satır. */
    data class LoadError(val parentId: String, override val depth: Int) : FolderTreeRow {
        override val key: String get() = "error:$parentId"
    }
}

/** Listenin kaydırılacağı klasör. Aynı klasör yeniden istenebilsin diye her istek ayrı bir nesnedir. */
class ScrollTarget(val folderId: String)

/** "Yeni klasör" penceresi. [parent] klasörün oluşturulacağı yer; Ana Sayfa ise null. */
data class NewFolderForm(val parent: FolderDto?, val saving: Boolean = false, val error: String? = null)

/** Klasör seçme penceresinin durumu: açılan klasörler, yüklenen alt klasörler ve seçilen hedef. */
data class MoveFolderState(
    /** Klasörleri gösterilen sayfa. */
    val location: String = FolderLocations.HOME,
    /** Taşınan öğelerin şu anki yeri; farklı yerlerdeyseler ya da yükleme ise null. */
    val currentPlaceId: String? = null,
    /** Seçilen hedef; henüz seçilmediyse null. */
    val selectedId: String? = null,
    /** Yüklenmiş alt klasörler; anahtar üst klasörün kimliği. */
    val children: Map<String, List<FolderDto>> = emptyMap(),
    val open: Set<String> = emptySet(),
    val loading: Set<String> = emptySet(),
    /** Alt klasörleri yüklenemeyen klasörler ve hata mesajları. */
    val failed: Map<String, String> = emptyMap(),
    val scrollTarget: ScrollTarget? = null,
    /** "Yeni klasör" penceresi açıksa bilgileri. */
    val newFolder: NewFolderForm? = null,
) {
    /** Sayfanın en üstünün adı. */
    val rootName: String get() = Txt.home.home

    /** En üstteki klasörler geldi mi. */
    val isLoaded: Boolean get() = ROOT_FOLDER_ID in children

    /** En üstteki klasörler yüklenemediyse hata mesajı. */
    val rootError: String? get() = failed[ROOT_FOLDER_ID]

    /** Seçilen klasör; Ana Sayfa seçiliyse ya da seçim yoksa null. */
    val selectedFolder: FolderDto? get() = folderOf(selectedId)

    val isRootSelected: Boolean get() = selectedId == ROOT_FOLDER_ID

    /**
     * Yeni klasörün oluşturulacağı yer: seçilen klasör, seçim yoksa öğelerin şu an bulunduğu klasör, o da yoksa
     * Ana Sayfa (null).
     */
    val newFolderParent: FolderDto?
        get() = if (selectedId != null) selectedFolder else folderOf(currentPlaceId)

    /** Yüklenmiş klasörlerden [id] kimlikli olan. */
    private fun folderOf(id: String?): FolderDto? {
        if (id == null) return null
        return children.values.firstNotNullOfOrNull { list -> list.firstOrNull { it.id == id } }
    }

    /** Ekrandaki satırlar; [excluded] klasörleri (taşınanlar) ve içleri gösterilmez. */
    fun rows(excluded: Set<String> = emptySet()): List<FolderTreeRow> = buildList {
        add(
            FolderTreeRow.Folder(
                id = ROOT_FOLDER_ID,
                folder = null,
                name = rootName,
                depth = 0,
                open = true,
                loading = false,
                canToggle = false,
                isCurrentPlace = currentPlaceId == ROOT_FOLDER_ID,
                selected = isRootSelected,
            ),
        )
        addChildren(ROOT_FOLDER_ID, 1, excluded)
    }

    private fun MutableList<FolderTreeRow>.addChildren(parentId: String, depth: Int, excluded: Set<String>) {
        for (folder in children[parentId].orEmpty()) {
            if (folder.id in excluded) continue
            val known = children[folder.id]
            val isOpen = folder.id in open
            add(
                FolderTreeRow.Folder(
                    id = folder.id,
                    folder = folder,
                    name = folder.name,
                    depth = depth,
                    open = isOpen,
                    loading = folder.id in loading,
                    canToggle = known == null || known.any { it.id !in excluded },
                    isCurrentPlace = folder.id == currentPlaceId,
                    selected = folder.id == selectedId,
                ),
            )
            if (!isOpen) continue
            if (folder.id in failed) add(FolderTreeRow.LoadError(folder.id, depth + 1))
            addChildren(folder.id, depth + 1, excluded)
        }
    }
}

/** Öğelerin ortak klasörü ([ROOT_FOLDER_ID]: Ana Sayfa); farklı klasörlerdeyseler ya da liste boşsa null. */
fun commonPlace(parentIds: List<String?>): String? {
    val places = parentIds.distinct()
    return if (places.size == 1) places.first() ?: ROOT_FOLDER_ID else null
}

/**
 * Klasör seçme penceresindeki ağaç. Klasöre dokununca hem seçilir hem alt klasörleri altında açılır; alt klasörler
 * ilk açılışta sunucudan alınır. Pencere, taşınan öğelerin bulunduğu klasöre kadar açılmış olarak gelir.
 */
class MoveFolderViewModel : ViewModel() {

    private val _state = MutableStateFlow(MoveFolderState())
    val state: StateFlow<MoveFolderState> = _state.asStateFlow()

    private val jobs = mutableListOf<Job>()

    /** Pencere her açıldığında çağrılır. [currentPlaceId] öğelerin şu anki yeri, [selectedId] baştan seçili hedef. */
    fun start(location: String = FolderLocations.HOME, currentPlaceId: String? = null, selectedId: String? = null) {
        clear()
        _state.value = MoveFolderState(location = location, currentPlaceId = currentPlaceId, selectedId = selectedId)
        loadTree()
    }

    /**
     * Klasörü hedef seçer ve alt klasörlerini açar. Öğelerin zaten bulunduğu klasör hedef olamaz: dokununca varsa seçim
     * kalkar, yoksa klasör açılıp kapanır.
     */
    fun choose(id: String) {
        if (id == _state.value.currentPlaceId) {
            if (_state.value.selectedId == null) {
                toggle(id)
            } else {
                _state.update { it.copy(selectedId = null) }
                open(id)
            }
            return
        }
        _state.update { it.copy(selectedId = id) }
        open(id)
    }

    /** Alt klasörleri açar ya da kapatır; seçim değişmez. */
    fun toggle(id: String) {
        if (id == ROOT_FOLDER_ID) return
        if (id in _state.value.open) _state.update { it.copy(open = it.open - id) } else open(id)
    }

    /** Yüklenemeyen klasörü yeniden dener; [id] Ana Sayfa ise ağaç baştan yüklenir. */
    fun retry(id: String = ROOT_FOLDER_ID) {
        if (id == ROOT_FOLDER_ID) loadTree() else launchJob { loadOpened(id) }
    }

    /** "Yeni klasör" penceresini açar; klasör [MoveFolderState.newFolderParent] içinde oluşturulur. */
    fun askNewFolder() = _state.update { it.copy(newFolder = NewFolderForm(it.newFolderParent)) }

    fun cancelNewFolder() = _state.update { it.copy(newFolder = null) }

    /** Yeni klasörü oluşturur, ağaçta gösterir ve hedef olarak seçer. */
    fun createFolder(name: String, color: String?, emoji: String?) {
        val form = _state.value.newFolder ?: return
        if (form.saving) return
        _state.update { it.copy(newFolder = form.copy(saving = true, error = null)) }
        launchJob {
            try {
                val created = ApiClient.api.createFolder(
                    CreateFolderRequest(
                        name = name,
                        parentId = form.parent?.id,
                        location = if (form.parent == null) _state.value.location else null,
                        color = color,
                        emoji = emoji,
                    ),
                )
                FolderChanges.notifyCreated()
                showCreated(created, form.parent?.id ?: ROOT_FOLDER_ID)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(newFolder = form.copy(saving = false, error = e.toApiErrorMessage())) }
            }
        }
    }

    private suspend fun showCreated(created: FolderDto, parentId: String) {
        load(parentId)
        _state.update { state ->
            val siblings = state.children[parentId]
            // Üst klasörün listesi alınamadıysa yalnızca pencere kapanır; hata satırından yeniden denenebilir.
            if (siblings == null) return@update state.copy(open = state.open + parentId, newFolder = null)
            val folders = (siblings.filter { it.id != created.id } + created).sortedFolders(SortOption.NameAsc)
            state.copy(
                children = state.children + (parentId to folders) + (created.id to emptyList()),
                open = state.open + parentId,
                selectedId = created.id,
                scrollTarget = ScrollTarget(created.id),
                newFolder = null,
            )
        }
    }

    /** Pencere kapandı; bekleyen istekler iptal edilir. */
    fun clear() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        _state.value = MoveFolderState(location = _state.value.location)
    }

    private fun loadTree() {
        launchJob { load(ROOT_FOLDER_ID) }
        val place = _state.value.currentPlaceId
        if (place != null && place != ROOT_FOLDER_ID) launchJob { reveal(place) }
    }

    private fun open(id: String) {
        if (id == ROOT_FOLDER_ID) return
        _state.update { it.copy(open = it.open + id) }
        if (id in _state.value.children) showChildren(id) else launchJob { loadOpened(id) }
    }

    private suspend fun loadOpened(id: String) {
        if (load(id)) showChildren(id)
    }

    /** Açılan klasörün alt klasörleri listenin altında kalmasın diye oraya kaydırtır. */
    private fun showChildren(id: String) {
        if (_state.value.children[id].isNullOrEmpty()) return
        _state.update { it.copy(scrollTarget = ScrollTarget(id)) }
    }

    /** Klasörün alt klasörlerini alır; başarılıysa true döner. */
    private suspend fun load(id: String): Boolean {
        val current = _state.value
        if (id in current.loading) return false
        if (id in current.children) return true
        _state.update { it.copy(loading = it.loading + id, failed = it.failed - id) }
        return try {
            val isRoot = id == ROOT_FOLDER_ID
            val folders = ApiClient.api.getFolders(
                parentId = if (isRoot) null else id,
                location = if (isRoot) current.location else null,
            ).sortedFolders(SortOption.NameAsc)
            _state.update { it.copy(children = it.children + (id to folders), loading = it.loading - id) }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(failed = it.failed + (id to e.toApiErrorMessage()), loading = it.loading - id) }
            false
        }
    }

    /** Ağacı [placeId] klasörüne kadar açar. Yolu bulunamazsa ağaç kapalı kalır; kullanıcı yine de gezebilir. */
    private suspend fun reveal(placeId: String) {
        val path = ArrayDeque<String>()
        try {
            var next: String? = placeId
            while (next != null && next !in path && path.size < MAX_DEPTH) {
                path.addFirst(next)
                next = ApiClient.api.getFolder(next).parentId
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
        _state.update { it.copy(open = it.open + path) }
        coroutineScope { path.forEach { id -> launch { load(id) } } }
        // Kullanıcı bu arada bir klasör seçtiyse liste yerinden oynatılmaz.
        _state.update { if (it.selectedId == null) it.copy(scrollTarget = ScrollTarget(placeId)) else it }
    }

    private fun launchJob(block: suspend () -> Unit) {
        jobs.removeAll { it.isCompleted }
        jobs += viewModelScope.launch { block() }
    }
}
