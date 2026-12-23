package com.rejowan.linky.data.export

import android.app.Application
import android.net.Uri
import androidx.room.Room
import com.rejowan.linky.data.local.database.AppDatabase
import com.rejowan.linky.data.local.database.entity.LinkEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ImportSameAddressTest {

    @Test
    fun `two videos whose ids differ only in capitals are two links`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val links = database.linkDao()
        fun link(id: String, url: String) =
            LinkEntity(id = id, title = id, url = url, createdAt = 1, updatedAt = 1)
        val export = ExportManager(context, links, database.collectionDao(), database.snapshotDao())
        val import = ImportManager(context, links, database.collectionDao(), database.snapshotDao())
        val backup = File(context.cacheDir, "one.linky")

        links.insert(link("theirs", "https://youtu.be/ABcd"))
        backup.outputStream().use { export.exportToStream(it).getOrThrow() }
        links.deleteAll()
        links.insert(link("mine", "https://youtu.be/abcD"))

        val summary = import.importFromUri(Uri.fromFile(backup)).getOrThrow()

        assertEquals(1, summary.linksImported)
        assertEquals(2, links.countLinks())
        database.close()
    }
}
