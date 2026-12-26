package com.eayd.arkive.data

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Klasör seçme penceresinde yeni klasör oluşturulduğunu arkadaki dosya listesine bildirir; liste kendini yeniler. */
object FolderChanges {
    private val _created = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val created: SharedFlow<Unit> = _created.asSharedFlow()

    fun notifyCreated() {
        _created.tryEmit(Unit)
    }
}
