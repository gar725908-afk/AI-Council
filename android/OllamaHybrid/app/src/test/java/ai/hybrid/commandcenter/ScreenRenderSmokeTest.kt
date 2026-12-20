package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.ui.NexState
import ai.hybrid.commandcenter.ui.NexusTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * JVM render smoke tests: every primary NEXUS screen must compose without
 * crashing against the real application class, stores and journal. This is
 * not a substitute for physical-device QA — it catches render-time crashes
 * and broken wiring before an APK ever reaches a phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = NexusApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenRenderSmokeTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun narrowDockKeepsVoiceAndTabsInSeparateTouchAreas() {
        var target = ""
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.5f)) {
                NexusTheme {
                    Box(Modifier.width(320.dp)) {
                        CyberDock(AppTab.CHAT, { target = it.name }, NexState.STANDBY, { target = "voice" })
                    }
                }
            }
        }
        val tabs = AppTab.entries.map { compose.onNodeWithTag("tab-${it.name.lowercase()}") }
        val voice = compose.onNodeWithTag("voice-core")
        val bounds = (tabs + voice).map { it.fetchSemanticsNode().boundsInRoot }
        bounds.forEachIndexed { index, a ->
            assertTrue("Empty touch target $index", a.width > 0 && a.height > 0)
            bounds.drop(index + 1).forEach { b ->
                assertTrue("Dock buttons overlap: $a and $b", a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top)
            }
        }
        voice.performClick()
        compose.runOnIdle { assertEquals("voice", target) }
        tabs[AppTab.COUNCIL.ordinal].performClick()
        compose.runOnIdle { assertEquals("COUNCIL", target) }
    }

    @Test
    fun commandDeckRendersAgainstRealStores() {
        compose.setContent { CommandDeckScreen(onNavigate = {}) }
        compose.onRoot().assertExists()
    }

    @Test
    fun deviceCoreRendersWithRealInspector() {
        compose.setContent { DeviceCoreScreen() }
        compose.onRoot().assertExists()
    }

    @Test
    fun systemSpaceRendersDeviceTab() {
        compose.setContent { SystemScreen(initialTab = SystemTab.DEVICE.ordinal) }
        compose.onRoot().assertExists()
    }

    @Test
    fun settingsPanelRendersRealCounts() {
        compose.setContent { SettingsPanel() }
        compose.onRoot().assertExists()
    }

    @Test
    fun repairPanelRendersWithEmptyJournal() {
        compose.setContent { RepairPanel() }
        compose.onRoot().assertExists()
    }

    @Test
    fun pluginMarketSearchAndMyPluginsWorkWithoutKeys() {
        compose.setContent { NexusTheme { PluginMarket() } }
        compose.onNodeWithTag("plugin-github").assertExists()
        compose.onNodeWithText("Ключ доступа").assertDoesNotExist()
        compose.onNodeWithTag("plugin-search").performTextReplacement("notion")
        compose.onNodeWithTag("plugin-notion").assertExists()
        compose.onNodeWithTag("plugin-github").assertDoesNotExist()
        compose.onNodeWithText("Мои · 0").performClick()
        compose.onNodeWithText("Здесь появятся подключённые плагины.").assertExists()
    }

    @Test
    fun connectorsPanelRendersEmpty() {
        compose.setContent { McpConnectorsPanel() }
        compose.onRoot().assertExists()
    }

    @Test
    fun browserRendersWithoutPage() {
        compose.setContent { BrowserScreen() }
        compose.onRoot().assertExists()
    }

    @Test
    fun archiveRendersWithEmptyLibrary() {
        compose.setContent { ArchiveScreen() }
        compose.onRoot().assertExists()
    }

    @Test
    fun councilCommandCenterRendersFromJournal() {
        compose.setContent { CouncilScreen() }
        compose.onRoot().assertExists()
    }
}
