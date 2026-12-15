package ai.hybrid.commandcenter.nexus

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MaterialLibraryWindowTest {
    @Test
    fun textLargerThanCursorWindowReachesChatAndIsSearchableToTheEnd() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val marker = UUID.randomUUID().toString().replace("-", "")
        val text = "  Начало\n" + "я".repeat(1_600_000) + "\n$marker\n "
        MaterialLibrary(context).use { library ->
            val item = (library.import("window-$marker.txt", text.toByteArray()) as LibraryImportResult.Imported).item
            try {
                assertEquals(text, library.getText(item.id))
                val match = library.search(marker).single { it.itemId == item.id }
                assertEquals(text.indexOf(marker), match.positionChars)
                assertEquals(text, match.snippet)
            } finally {
                library.delete(item.id)
            }
            assertNull(library.getText(item.id))
        }
    }
}
