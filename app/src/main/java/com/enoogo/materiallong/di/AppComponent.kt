package com.enoogo.materiallong.di

import com.enoogo.materiallong.domain.repository.MaterialLongRepository
import com.enoogo.materiallong.data.draft.DraftStore
import java.io.File

class AppComponent(filesDir: File) {
    val draftStore = DraftStore(File(filesDir, "drafts/current"))
    val materialLongRepository: MaterialLongRepository by lazy { MaterialLongRepository(draftStore) }
}
