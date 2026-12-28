package org.futo.voiceinput.shared.whisper

import android.content.Context
import kotlinx.coroutines.Job
import org.futo.voiceinput.shared.ggml.WhisperGGML
import org.futo.voiceinput.shared.types.ModelLoader


class ModelManager(
    val context: Context
) {
    private val loadedModels: HashMap<Any, WhisperGGML> = hashMapOf()

    /** Transcribing the last words of a dictation whose window has closed. */
    @Volatile var finishingJob: Job? = null

    fun obtainModel(model: ModelLoader): WhisperGGML {
        val key = model.key(context)
        if (!loadedModels.contains(key)) {
            loadedModels[key] = model.loadGGML(context)
        }

        return loadedModels[key]!!
    }

    fun cancelAll() {
        loadedModels.forEach {
            it.value.cancel()
        }
    }

    suspend fun cleanUp() {
        finishingJob?.join()
        for (model in loadedModels.entries) {
            model.value.cancel()
            model.value.close()
        }

        loadedModels.clear()
    }
}
