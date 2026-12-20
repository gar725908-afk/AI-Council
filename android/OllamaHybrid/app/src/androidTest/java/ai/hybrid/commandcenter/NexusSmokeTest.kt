package ai.hybrid.commandcenter

import androidx.test.espresso.IdlingPolicies
import java.util.concurrent.TimeUnit
import ai.hybrid.commandcenter.ui.ThemeState
import ai.hybrid.commandcenter.ui.NexusTheme
import android.graphics.Bitmap
import android.util.Log
import ai.hybrid.commandcenter.nexus.MissionStatus
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters
import org.junit.runner.RunWith
import java.io.File

/**
 * NEXUS on a real Android system (an emulator in CI): first launch, the core
 * setup against a real Ollama server on the host (10.0.2.2), a real answer
 * in the chat, the council, every tab and the voice overlay. Screenshots of
 * each step land in the app's files/smoke folder for the workflow to collect.
 *
 * Arguments: ollamaUrl (default http://10.0.2.2:11434), ollamaModel.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class NexusSmokeTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val ollamaUrl = args.getString("ollamaUrl") ?: "http://10.0.2.2:11434"
    private val ollamaModel = args.getString("ollamaModel") ?: "qwen2.5:0.5b"

    private fun shot(name: String, idle: Boolean = true) {
        if (idle) compose.waitForIdle()
        // the emulator renders in software: give the display a moment to catch up
        Thread.sleep(1_500)
        val bitmap: Bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val dir = File(instrumentation.targetContext.filesDir, "smoke").apply { mkdirs() }
        try {
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
        Log.i("NexusSmoke", "screenshot $name")
    }

    private fun awaitTag(tag: String, timeout: Long = 30_000) {
        compose.waitUntil(timeout) { compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun awaitText(text: String, timeout: Long = 30_000) {
        compose.waitUntil(timeout) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun count(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun openEmptyChat() {
        val journal = (instrumentation.targetContext.applicationContext as NexusApplication).missionJournal
        val previous = journal.getLatestConversationId()
        compose.onNode(hasContentDescription("Новый чат")).performClick()
        // newChat() creates the conversation on IO before clearing the old chat on screen.
        compose.waitUntil(30_000) {
            val current = journal.getLatestConversationId()
            current != null && current != previous && count("nex-message") == 0 &&
                count("user-message") == 0 && count("nex-streaming") == 0
        }
        awaitTag("composer")
    }

    // While text streams, polling the semantics tree from the instrumentation
    // thread can race an AndroidComposeView draw. Wait for this specific turn
    // in the journal first, then assert that the answer is actually on screen.
    private fun sendAndAwaitAnswer(timeout: Long, fromHome: Boolean = false, thinkingShot: String? = null) {
        val journal = (instrumentation.targetContext.applicationContext as NexusApplication).missionJournal
        val previous = journal.getRecentMissions().mapTo(mutableSetOf()) { it.id }
        val send = compose.onNodeWithTag("send")
        if (fromHome) {
            send.performScrollTo().performClick()
            // Advance the frame clock through the tab switch and pending submission.
            awaitTag("chat-agent")
        } else {
            send.performClick()
        }
        if (thinkingShot != null) {
            Thread.sleep(5_000)
            shot(thinkingShot, idle = false)
        }
        compose.waitUntil(timeout) {
            val result = journal.getRecentMissions().firstOrNull { it.id !in previous }
            if (result != null && result.status !in setOf(
                    MissionStatus.DRAFT, MissionStatus.QUEUED, MissionStatus.RUNNING, MissionStatus.VERIFYING
                )) {
                assertTrue("Answer failed: ${result.status} ${result.error}", result.status == MissionStatus.COMPLETED)
                assertTrue("Missing answer in journal", !result.result.isNullOrBlank())
                true
            } else {
                Thread.sleep(100)
                false
            }
        }
        awaitTag("nex-message")
        assertTrue("Unexpected chat error", count("error-panel") == 0)
    }

    @Test
    fun a_ownerJourney() {
        // 1. First launch: the core setup opens by itself.
        awaitTag("core-setup")
        shot("01_first_launch_setup")

        // 2. Ollama on the "PC" (the CI host), with a real check of /api/tags.
        compose.onNodeWithTag("path-pc").performClick()
        awaitTag("ollama-address")
        compose.onNodeWithTag("ollama-address").performTextInput(ollamaUrl.removePrefix("http://"))
        compose.onNodeWithTag("ollama-check").performClick()
        awaitTag("ollama-connect", timeout = 60_000)
        awaitText(ollamaModel)
        shot("02_setup_pc_models")
        compose.onNodeWithTag("ollama-connect").performScrollTo().performClick()
        awaitTag("setup-done")
        shot("03_setup_done")
        compose.onNodeWithTag("setup-finish").performClick()

        // 3. Command Deck with a connected core.
        awaitTag("composer")
        awaitText("ЯДРО ПОДКЛЮЧЕНО")
        awaitTag("pixel-runway")
        shot("04_home_ready")
        shot("04_pet_run")
        val initialTheme = ThemeState.theme
        try {
            for (theme in NexusTheme.entries.filterNot { it == initialTheme }) {
                compose.runOnIdle { ThemeState.theme = theme }
                shot("04_theme_" + theme.id)
            }
        } finally {
            compose.runOnIdle { ThemeState.theme = initialTheme }
        }

        // Change the real chat setting, reopen it, then return to Auto for the journey.
        awaitTag("chat-context-inline")
        compose.onNodeWithTag("chat-context-inline").performSemanticsAction(SemanticsActions.SetProgress) { it(6f) }
        awaitText("Контекст · 16К")
        compose.onNodeWithTag("chat-context-infinity").performClick()
        awaitText("Контекст · ∞")
        compose.onNodeWithTag("chat-context").performClick()
        awaitTag("chat-context-slider")
        compose.onNodeWithTag("chat-context-auto").assertIsOn()
        compose.onNodeWithTag("chat-context-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(5f) }
        awaitText("16384")
        compose.onNodeWithTag("chat-context-auto").assertIsOff()
        compose.onNodeWithTag("chat-context-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(12f) }
        awaitText("1000000")
        shot("04_context_slider")
        compose.onNodeWithTag("chat-context-apply").performScrollTo().performClick()
        awaitText("Контекст · 1 млн")
        compose.onNodeWithTag("tab-chat").performClick()
        awaitTag("chat-agent")
        awaitTag("chat-context-inline")
        awaitText("Контекст · 1 млн")
        compose.onNodeWithTag("chat-context").performClick()
        awaitTag("chat-context-tokens")
        awaitText("1000000")
        compose.onNodeWithTag("chat-context-tokens").performTextReplacement("48001")
        compose.onNodeWithTag("chat-context-apply").performScrollTo().performClick()
        awaitText("Контекст · 48001")
        compose.onNodeWithTag("chat-context").performClick()
        awaitTag("chat-context-auto")
        compose.onNodeWithTag("chat-context-auto").performClick()
        compose.onNodeWithTag("chat-context-auto").assertIsOn()
        shot("04_context_unlimited")
        compose.onNodeWithTag("chat-context-apply").performScrollTo().performClick()
        awaitText("Контекст · ∞")
        compose.onNodeWithTag("tab-home").performClick()
        awaitTag("composer")
        awaitText("Контекст · ∞")
        awaitText("ЯДРО ПОДКЛЮЧЕНО")

        // 4. A real question, a real streamed answer.
        val question = "Привет! Ответь одним коротким предложением: кто ты?"
        compose.onNodeWithTag("composer").performScrollTo().performTextInput(question)
        awaitText(question)
        awaitTag("send")
        sendAndAwaitAnswer(300_000, fromHome = true)
        shot("05_chat_answer")
        assertTrue("NEX must answer through Ollama, got an error panel instead", count("error-panel") == 0)

        // 5. The council (best effort: a 0.5B model may not follow every format).
        compose.onNodeWithTag("mode-council").performClick()
        compose.onNodeWithTag("composer").performTextInput("Составь план из трёх шагов: как выучить 100 английских слов за неделю.")
        awaitTag("send")
        compose.onNodeWithTag("send").performClick()
        Thread.sleep(4_000)
        shot("06_council_running")
        runCatching {
            compose.waitUntil(540_000) {
                count("nex-streaming") == 0 && (count("nex-message") >= 2 || count("error-panel") > 0)
            }
        }
        shot("07_council_result")
        compose.onNodeWithTag("mode-nex").performClick()

        // 6. Every tab.
        compose.onNodeWithTag("tab-council").performClick()
        awaitTag("council-ask")
        shot("08_tab_council")
        compose.onNodeWithTag("tab-modules").performClick()
        awaitTag("module-browser")
        shot("09_tab_modules")
        compose.onNodeWithTag("module-connectors").performClick()
        awaitTag("plugin-github")
        awaitTag("plugin-search")
        shot("09_plugin_store")
        compose.onNodeWithTag("plugin-search").performTextReplacement("Notion")
        awaitTag("plugin-notion")
        assertTrue("Token form must stay out of the store", count("plugin-github") == 0)
        compose.onNodeWithTag("plugin-search").performTextReplacement("")
        awaitTag("plugin-github")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        awaitTag("module-browser")
        compose.onNodeWithTag("module-browser").performClick()
        awaitText("Адрес или поиск")
        shot("10_module_browser")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("tab-settings").performClick()
        awaitTag("settings-core")
        shot("11_tab_settings")
        compose.onNodeWithTag("tab-home").performClick()
        awaitTag("composer")
        shot("12_tab_home")
        compose.onNodeWithTag("tab-chat").performClick()
        awaitTag("composer")

        // 7. Voice overlay (the emulator may have no speech recogniser — the overlay says so honestly).
        compose.onNodeWithTag("voice-core").performClick()
        awaitTag("voice-overlay")
        // the live microphone level keeps Compose busy on purpose — no idle wait here
        shot("12_voice", idle = false)
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        awaitTag("composer")
        shot("13_back_to_chat")
    }

    /**
     * The path most owners will pick: a model on the phone itself. Downloads
     * Qwen3 0.6B (≈409 MB) through the wizard, checks SHA-256, activates it and
     * gets an answer from llama.cpp with no server at all.
     */
    @Test
    fun b_onDeviceModelJourney() {
        awaitTag("tab-settings")
        compose.onNodeWithTag("tab-settings").performClick()
        awaitTag("settings-change-core")
        compose.onNodeWithTag("settings-change-core").performClick()
        awaitTag("path-phone")
        compose.onNodeWithTag("path-phone").performClick()
        awaitTag("download-qwen3-0.6b")
        val downloadButton = compose.onNodeWithTag("download-qwen3-0.6b")
        downloadButton.assertHasClickAction()
        downloadButton.performScrollTo().performClick()
        compose.waitUntil(30_000) {
            count("download-busy-qwen3-0.6b") > 0 ||
                count("setup-done") > 0 ||
                count("setup-error") > 0
        }
        assertTrue(
            "Qwen download tap must enter a visible busy state or finish with a result",
            count("download-busy-qwen3-0.6b") > 0 || count("setup-done") > 0 || count("setup-error") > 0
        )
        Thread.sleep(6_000)
        shot("14_phone_downloading", idle = false)
        // Download progress can invalidate frames continuously on a software-rendered device.
        // Keep the setup result and local-answer assertions, allowing a longer Espresso idle wait.
        val originalIdle = IdlingPolicies.getDynamicIdlingResourceErrorPolicy()
        val master = IdlingPolicies.getMasterIdlingPolicy()
        try {
            IdlingPolicies.setMasterPolicyTimeout(6, TimeUnit.MINUTES)
            IdlingPolicies.setIdlingResourceTimeout(5, TimeUnit.MINUTES)
            compose.waitUntil(1_200_000) {
                count("setup-done") > 0 || count("setup-error") > 0
            }
        } finally {
            IdlingPolicies.setIdlingResourceTimeout(originalIdle.idleTimeout, originalIdle.idleTimeoutUnit)
            IdlingPolicies.setMasterPolicyTimeout(master.idleTimeout, master.idleTimeoutUnit)
        }
        shot("15_phone_model_ready")
        assertTrue("the on-device model must download and activate", count("setup-error") == 0)
        compose.onNodeWithTag("setup-finish").performClick()
        compose.onNodeWithTag("tab-chat").performClick()
        awaitTag("composer")
        openEmptyChat()
        awaitText("Контекст · ∞")
        compose.onNodeWithTag("composer").performTextInput("Привет! Ответь одним предложением: что такое NEXUS?")
        awaitTag("send")
        sendAndAwaitAnswer(600_000, thinkingShot = "16_phone_thinking")
        shot("17_phone_answer")
        assertTrue("NEX must answer from the on-device model", count("error-panel") == 0)
    }

    /**
     * The recommended phone model (Gemma 4 E2B on LiteRT-LM, ≈2.4 GB). Heavy, so
     * it runs only when the workflow is started with gemma=true.
     */
    @Test
    fun c_gemmaJourney() {
        org.junit.Assume.assumeTrue(args.getString("gemma") == "true")
        awaitTag("tab-settings")
        compose.onNodeWithTag("tab-settings").performClick()
        awaitTag("settings-change-core")
        compose.onNodeWithTag("settings-change-core").performClick()
        awaitTag("path-phone")
        compose.onNodeWithTag("path-phone").performClick()
        awaitTag("download-google-gemma-4-e2b-it")
        compose.onNodeWithTag("download-google-gemma-4-e2b-it").performScrollTo().performClick()
        compose.waitUntil(1_800_000) {
            compose.onAllNodesWithTag("setup-done", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithTag("setup-error", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        shot("18_gemma_ready")
        assertTrue("Gemma must download and activate", count("setup-error") == 0)
        compose.onNodeWithTag("setup-finish").performClick()
        compose.onNodeWithTag("tab-chat").performClick()
        awaitTag("chat-agent")
        openEmptyChat()
        awaitText("Контекст · ∞")
        awaitTag("chat-context-inline")
        // Gemma tokenizes decimal digits separately. Exercise a full input above 4096.
        val input = "0123456789".repeat(430) + "\nОтветь одним словом: готово."
        compose.onNodeWithTag("composer").performTextInput(input)
        awaitTag("send")
        sendAndAwaitAnswer(1_200_000)
        val journal = (instrumentation.targetContext.applicationContext as NexusApplication).missionJournal
        val id = checkNotNull(journal.getLatestConversationId())
        assertTrue("Long input changed", journal.getChatMessages(id, 2).any { it.role == "user" && it.content == input })
        shot("19_gemma_answer")
        assertTrue("NEX must answer from Gemma on LiteRT-LM", count("error-panel") == 0)
    }

    private fun openPhoneSetup() {
        awaitTag("tab-settings")
        compose.onNodeWithTag("tab-settings").performClick()
        awaitTag("settings-change-core")
        compose.onNodeWithTag("settings-change-core").performClick()
        awaitTag("path-phone")
        compose.onNodeWithTag("path-phone").performClick()
    }

    private fun awaitSetupResult(timeout: Long) {
        compose.waitUntil(timeout) {
            compose.onAllNodesWithTag("setup-done", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithTag("setup-error", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun askInNewChat(question: String, shotName: String, timeout: Long = 600_000) {
        compose.onNodeWithTag("setup-finish").performClick()
        compose.onNodeWithTag("tab-chat").performClick()
        awaitTag("composer")
        openEmptyChat()
        compose.onNodeWithTag("composer").performTextInput(question)
        awaitTag("send")
        sendAndAwaitAnswer(timeout)
        shot(shotName)
        assertTrue("NEX must answer ($shotName)", count("error-panel") == 0)
    }

    /**
     * «Скачивать не надо»: the CI script puts two GGUF files into the phone's
     * Download folder. Qwen3.5 0.8B must be recognised as a catalog model
     * (size + SHA-256) and run in place; Gemma 3 270M is unknown to the catalog
     * and must run with the chat template stored inside the file.
     */
    @Test
    fun d_foundModelsJourney() {
        org.junit.Assume.assumeTrue(args.getString("found") == "true")
        openPhoneSetup()
        awaitTag("run-found-qwen3.5-0.8b", timeout = 180_000)
        Thread.sleep(1_000)
        shot("22_found_on_phone")
        compose.onNodeWithTag("run-found-qwen3.5-0.8b").performScrollTo().performClick()
        awaitSetupResult(900_000)
        shot("23_found_ready")
        assertTrue("the found catalog model must verify and activate", count("setup-error") == 0)
        askInNewChat("Привет! Ответь одним предложением: что ты умеешь?", "24_found_answer")

        openPhoneSetup()
        val gemma3 = "found-run-gemma-3-270m-it-Q8_0.gguf"
        awaitTag(gemma3, timeout = 180_000)
        compose.onNodeWithTag(gemma3).performScrollTo().performClick()
        awaitSetupResult(300_000)
        shot("25_unknown_ready")
        assertTrue("an unknown GGUF must activate in place", count("setup-error") == 0)
        askInNewChat("Hi! Answer in one short sentence: what is the capital of France?", "26_unknown_answer")
    }

    /**
     * A local model must continue to answer when Android has no active network.
     * The CI script enables airplane mode after the local model has already been
     * downloaded and activated; this test deliberately does not use a remote endpoint.
     */
    @Test
    fun f_offlineOnDeviceAnswer() {
        org.junit.Assume.assumeTrue(args.getString("offline") == "true")
        val connectivity = instrumentation.targetContext.getSystemService(
            android.content.Context.CONNECTIVITY_SERVICE
        ) as android.net.ConnectivityManager
        compose.waitUntil(30_000) { connectivity.activeNetwork == null }
        assertTrue("airplane mode must leave no active Android network", connectivity.activeNetwork == null)

        awaitTag("tab-chat")
        compose.onNodeWithTag("tab-chat").performClick()
        awaitTag("composer")
        openEmptyChat()
        val previousMessages = count("nex-message")
        compose.onNodeWithTag("composer").performTextInput(
            "Ответь одним коротким предложением без доступа к интернету: что такое NEXUS?"
        )
        awaitTag("send")
        sendAndAwaitAnswer(600_000)
        compose.waitUntil(30_000) {
            count("nex-message") >= previousMessages + 1 && count("nex-streaming") == 0
        }
        assertTrue("the local model must answer without network access", count("error-panel") == 0)
        // nex-message tags belong only to assistant transmissions; user-message has its own tag.
        assertTrue("a new assistant response must appear", count("nex-message") >= previousMessages + 1)
    }

    /**
     * NEXUS Mesh between two real machines: this emulator (Android Keystore key,
     * foreground worker) and a second node on the CI host that connects through
     * `adb forward`. Pairing is confirmed here by pressing the button, then the
     * host sends a real task that this phone's AI core executes.
     */
    @Test
    fun e_meshJourney() {
        org.junit.Assume.assumeTrue(args.getString("mesh") == "true")
        // the task history is persistent: start from a clean one so an old result cannot pass this test
        ai.hybrid.commandcenter.mesh.MeshRuntime.node(instrumentation.targetContext).clearHistory()
        awaitTag("tab-modules")
        compose.onNodeWithTag("tab-modules").performClick()
        awaitTag("module-mesh")
        compose.onNodeWithTag("module-mesh").performScrollTo().performClick()
        awaitTag("mesh-node")
        // The E2E owner explicitly grants compute consent through the real profile control.
        compose.onNodeWithText("Баланс").performScrollTo().performClick()
        if (count("mesh-start") > 0) compose.onNodeWithTag("mesh-start").performClick()
        awaitTag("mesh-stop", timeout = 30_000)
        compose.onNodeWithTag("mesh-invite").performScrollTo().performClick()
        awaitTag("mesh-invite-link")
        val link = compose.onNodeWithTag("mesh-invite-link").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("") { it.text }
        File(instrumentation.targetContext.filesDir, "mesh-link.txt").writeText(link)
        shot("30_mesh_invite")
        // the host peer connects through adb forward and asks to pair
        awaitTag("mesh-sas", timeout = 600_000)
        shot("31_mesh_sas")
        compose.onNodeWithTag("mesh-confirm").performScrollTo().performClick()
        awaitTag("mesh-paired", timeout = 120_000)
        shot("32_mesh_paired")
        // the host asks for status and a benchmark first, then the model answer — wait for that one
        val inference = "mesh-task-in-inference_run-"
        compose.waitUntil(900_000) {
            count(inference + "done") > 0 || count(inference + "failed") > 0 || count(inference + "rejected") > 0
        }
        Thread.sleep(2_000)
        shot("33_mesh_task_done")
        assertTrue("the remote model task must complete on this phone", count(inference + "done") > 0)
        assertTrue("the status task must complete too", count("mesh-task-in-node_status-done") > 0)
        File(instrumentation.targetContext.filesDir, "mesh-done.txt").writeText("ok")
    }
}
