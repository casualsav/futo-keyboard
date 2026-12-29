package org.futo.inputmethod.latin.uix.utils

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.futo.inputmethod.latin.uix.OffMainThreadWrites
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class OffMainThreadWritesTest {
    @get:Rule val folder = TemporaryFolder()

    /** The settings screen saves something, then the keyboard starts and saves its first language. */
    @Test
    fun blockingWriteFinishesWhileAnEarlierWriteFromTheSameThreadIsWaiting() {
        val store = OffMainThreadWrites(
            PreferenceDataStoreFactory.create { folder.root.resolve("settings.preferences_pb") }
        )
        val checkFailed = stringPreferencesKey("checkFailed")
        val language = stringPreferencesKey("language")

        val mainThread = Executors.newSingleThreadExecutor()
        try {
            val saved = mainThread.submit(Callable {
                CoroutineScope(mainThread.asCoroutineDispatcher()).launch(start = CoroutineStart.UNDISPATCHED) {
                    store.edit { it[checkFailed] = "yes" }
                }
                runBlocking {
                    withTimeoutOrNull(5000) { store.edit { it[language] = "en_US:" } }
                }
            }).get()

            assertEquals("yes", saved?.get(checkFailed))
            assertEquals("en_US:", saved?.get(language))
        } finally {
            mainThread.shutdownNow()
        }
    }
}
