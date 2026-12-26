package com.eayd.arkive.viewmodel

import com.eayd.arkive.data.FolderDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Klasör seçme penceresindeki ağacın satırları. */
class FolderTreeTest {

    private fun folder(id: String, parent: String? = null) = FolderDto(
        id = id, parentId = parent, name = id, location = "home", color = null, favorite = false,
        createdAt = "2026-12-22T10:00:00Z",
    )

    /** Ana Sayfa > okul > (tez, notlar), Ana Sayfa > is */
    private val loaded = MoveFolderState(
        children = mapOf(
            ROOT_FOLDER_ID to listOf(folder("is"), folder("okul")),
            "okul" to listOf(folder("notlar", "okul"), folder("tez", "okul")),
        ),
    )

    private fun MoveFolderState.folders(excluded: Set<String> = emptySet()) =
        rows(excluded).filterIsInstance<FolderTreeRow.Folder>()

    private fun MoveFolderState.row(id: String, excluded: Set<String> = emptySet()) = folders(excluded).first { it.id == id }

    @Test
    fun kapaliKlasorunAltKlasorleriGorunmez() {
        assertEquals(listOf(ROOT_FOLDER_ID, "is", "okul"), loaded.folders().map { it.id })
    }

    @Test
    fun acilanKlasorunAltKlasorleriHemenAltindaVeIceridenBaslar() {
        val rows = loaded.copy(open = setOf("okul")).folders()
        assertEquals(listOf(ROOT_FOLDER_ID, "is", "okul", "notlar", "tez"), rows.map { it.id })
        assertEquals(listOf(0, 1, 1, 2, 2), rows.map { it.depth })
    }

    @Test
    fun altKlasoruOlmadigiBilinenKlasordeOkYok() {
        val state = loaded.copy(children = loaded.children + ("is" to emptyList()))
        assertFalse(state.row("is").canToggle)
        assertTrue(state.row("okul").canToggle)
        assertTrue("alt klasörleri henüz bilinmeyen klasör açılabilmeli", loaded.row("is").canToggle)
        assertFalse("Ana Sayfa kapatılamaz", state.row(ROOT_FOLDER_ID).canToggle)
    }

    @Test
    fun tasinanKlasorListedeGorunmez() {
        val state = loaded.copy(open = setOf("okul"))
        assertEquals(listOf(ROOT_FOLDER_ID, "is"), state.folders(setOf("okul")).map { it.id })
        assertFalse(
            "içinde yalnızca taşınan klasörler varsa açılacak bir şey yok",
            state.row("okul", setOf("tez", "notlar")).canToggle,
        )
    }

    @Test
    fun suAnkiYerVeSecimIsaretlenir() {
        val state = loaded.copy(open = setOf("okul"), currentPlaceId = "tez", selectedId = "is")
        assertEquals(listOf("tez"), state.folders().filter { it.isCurrentPlace }.map { it.id })
        assertEquals(listOf("is"), state.folders().filter { it.selected }.map { it.id })
        assertEquals("is", state.selectedFolder?.id)
        assertFalse(state.isRootSelected)
    }

    @Test
    fun anaSayfaSecilebilir() {
        val state = loaded.copy(selectedId = ROOT_FOLDER_ID)
        assertTrue(state.isRootSelected)
        assertNull(state.selectedFolder)
        assertTrue(state.row(ROOT_FOLDER_ID).selected)
    }

    @Test
    fun yuklenemeyenKlasorunAltindaHataSatiriCikar() {
        val state = loaded.copy(open = setOf("is"), failed = mapOf("is" to "hata"))
        assertEquals(FolderTreeRow.LoadError("is", 2), state.rows()[2])
        assertEquals("anahtarlar benzersiz olmalı", state.rows().size, state.rows().map { it.key }.toSet().size)
    }

    @Test
    fun yeniKlasorSecilenYerdeAcilir() {
        val state = loaded.copy(currentPlaceId = "okul")
        assertEquals("seçim yoksa öğelerin bulunduğu klasörde", "okul", state.newFolderParent?.id)
        assertEquals("is", state.copy(selectedId = "is").newFolderParent?.id)
        assertNull("Ana Sayfa seçiliyse en üstte", state.copy(selectedId = ROOT_FOLDER_ID).newFolderParent)
        assertNull("yer bilinmiyorsa en üstte", loaded.newFolderParent)
        assertNull("bulunulan klasör ağaçta bulunamadıysa en üstte", loaded.copy(currentPlaceId = "yok").newFolderParent)
    }

    @Test
    fun ortakYer() {
        assertEquals("okul", commonPlace(listOf("okul", "okul")))
        assertEquals(ROOT_FOLDER_ID, commonPlace(listOf(null)))
        assertNull("farklı klasörlerdeki öğelerin ortak yeri yok", commonPlace(listOf(null, "okul")))
        assertNull(commonPlace(emptyList()))
    }
}
