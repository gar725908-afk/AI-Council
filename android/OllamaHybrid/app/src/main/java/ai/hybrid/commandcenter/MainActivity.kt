package ai.hybrid.commandcenter

import androidx.compose.foundation.layout.asPaddingValues
import ai.hybrid.commandcenter.ui.ThemeState
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import ai.hybrid.commandcenter.ui.PixelRunway
import ai.hybrid.commandcenter.ui.BackdropScene
import ai.hybrid.commandcenter.ui.CyberBackdrop
import ai.hybrid.commandcenter.ui.LocalEffects
import ai.hybrid.commandcenter.ui.NexusTheme
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel

/** Targets other screens may ask the shell to open. */
enum class DeckTarget { STUDIO, COUNCIL, MODELS, DEVICE, BROWSER, ARCHIVE, REPAIRS, SETTINGS, MISSIONS }

internal class NexusDraftState : ViewModel() {
    val text = mutableStateOf("")
}

class MainActivity : ComponentActivity() {
    private var pluginReturn by mutableStateOf<String?>(null)

    private fun receiveLogin(incoming: android.content.Intent?) {
        val uri = incoming?.data ?: return
        if (incoming.action == android.content.Intent.ACTION_VIEW &&
            uri.scheme == "ai.hybrid.commandcenter" && uri.host == "oauth") {
            pluginReturn = uri.toString()
            incoming.data = null
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        receiveLogin(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        receiveLogin(intent)
        setContent {
            val light = ThemeState.theme.isLight
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = light
                    isAppearanceLightNavigationBars = light
                }
            }
            NexusApp(loginCallback = pluginReturn, onLoginHandled = { pluginReturn = null })
        }
    }
}

/**
 * NEXUS shell: Command Deck first, with Studio, Council, Modules and Settings
 * one tap away. The voice core stays central; tools open as pages over the
 * selected space and Back returns to the previous workspace.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NexusApp(
    startTab: AppTab = AppTab.HOME,
    startModule: ModulePage? = null,
    startSetup: Boolean = false,
    startVoice: Boolean = false,
    loginCallback: String? = null,
    onLoginHandled: () -> Unit = {}
) {
    NexusTheme {
        val chat = rememberChatController()
        var tab by rememberSaveable { mutableStateOf(startTab) }
        var module by remember { mutableStateOf(startModule) }
        var setupOpen by remember { mutableStateOf(startSetup) }
        var voiceOpen by remember { mutableStateOf(startVoice) }
        var draft by viewModel<NexusDraftState>().text
        // A Command Deck submission is a one-shot intent, not just text to prefill Studio.
        // Keep it transient so process recreation can never replay a device action.
        var pendingDeckSubmission by remember { mutableStateOf<String?>(null) }
        var pendingDeckCouncil by remember { mutableStateOf(false) }
        val context = LocalContext.current

        LaunchedEffect(loginCallback) {
            if (loginCallback != null) {
                module = ModulePage.CONNECTORS
                setupOpen = false
                voiceOpen = false
                (context.applicationContext as NexusApplication).deviceToolRuntime.plugins.finish(loginCallback)
                onLoginHandled()
            }
        }

        // First launch with nothing connected: open the setup by itself, once.
        LaunchedEffect(chat.settingsLoaded) {
            if (chat.settingsLoaded && chat.needsSetup && !NexusProfile.setupPrompted(context)) {
                NexusProfile.markSetupPrompted(context)
                setupOpen = true
            }
        }

        fun toChat(text: String? = null, council: Boolean = false) {
            if (text != null) draft = text
            if (council) chat.councilMode = true
            module = null
            tab = AppTab.CHAT
        }

        fun openTarget(target: DeckTarget) {
            when (target) {
                DeckTarget.STUDIO -> toChat()
                DeckTarget.COUNCIL -> { module = null; tab = AppTab.COUNCIL }
                DeckTarget.BROWSER -> module = ModulePage.BROWSER
                DeckTarget.ARCHIVE -> module = ModulePage.ARCHIVE
                DeckTarget.MODELS -> module = ModulePage.MODELS
                DeckTarget.DEVICE -> module = ModulePage.DEVICE
                DeckTarget.REPAIRS -> module = ModulePage.REPAIRS
                DeckTarget.SETTINGS -> { module = null; tab = AppTab.SETTINGS }
                DeckTarget.MISSIONS -> module = ModulePage.MISSIONS
            }
        }

        // Sending from Command Deck must actually submit the task. Wait for the
        // shared chat controller to restore its conversation, then use the same
        // send path as Studio (including local commands and setup gating).
        LaunchedEffect(pendingDeckSubmission, pendingDeckCouncil, chat.settingsLoaded, chat.conversationId, chat.isRunning) {
            val prompt = pendingDeckSubmission ?: return@LaunchedEffect
            if (!chat.settingsLoaded || chat.conversationId == null || chat.isRunning) return@LaunchedEffect
            chat.councilMode = pendingDeckCouncil
            if (chat.send(prompt)) {
                draft = ""
            } else {
                // Preserve the prompt while the owner connects a model.
                draft = prompt
                setupOpen = true
            }
            pendingDeckSubmission = null
        }

        BackHandler(enabled = module == null && !setupOpen && !voiceOpen && tab != AppTab.HOME) { tab = AppTab.HOME }
        BackHandler(enabled = module != null && !setupOpen && !voiceOpen) { module = null }

        val scene = when {
            voiceOpen -> BackdropScene.CITY
            setupOpen || module != null -> BackdropScene.PLAIN
            tab == AppTab.HOME -> BackdropScene.CITY
            tab == AppTab.CHAT -> chatScene(chat)
            else -> BackdropScene.DIM
        }
        // Keep the skyline in the open space next to the greeting, with or without a slider.
        val horizon = if (tab == AppTab.HOME && scene == BackdropScene.CITY && !voiceOpen) {
            val inlineContext = chat.supportsChatContext && chat.conversationId != null
            WindowInsets.statusBars.asPaddingValues().calculateTopPadding() +
                if (inlineContext) 226.dp else 178.dp
        } else 280.dp
        CyberBackdrop(Modifier.fillMaxSize(), scene = scene, focalHeight = horizon) {
            val frame = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars)
            Column(frame.imePadding()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (tab) {
                        AppTab.HOME -> CommandDeckScreen(
                            chat = chat,
                            onNavigate = ::openTarget,
                            onCompose = { text, target ->
                                if (text.isNotBlank()) {
                                    draft = text
                                    pendingDeckCouncil = target == DeckTarget.COUNCIL
                                    pendingDeckSubmission = text
                                    module = null
                                    tab = AppTab.CHAT
                                }
                            },
                            onConnectCore = { setupOpen = true },
                            companionCard = { PetStage(chat, LocalEffects.current.effective) },
                            modifier = Modifier.fillMaxSize()
                        )
                        AppTab.CHAT -> ChatTab(
                            chat = chat,
                            draft = draft,
                            onDraftChange = { draft = it },
                            onOpenSetup = { setupOpen = true },
                            onVoice = { voiceOpen = true },
                            onOpenDevice = { module = ModulePage.DEVICE },
                            modifier = Modifier.fillMaxSize()
                        )
                        AppTab.COUNCIL -> CouncilTab(
                            chat = chat,
                            onAsk = { toChat(council = true) },
                            onRepeat = { goal -> toChat(goal, council = true) },
                            modifier = Modifier.fillMaxSize()
                        )
                        AppTab.MODULES -> ModulesTab(onOpen = { module = it }, modifier = Modifier.fillMaxSize())
                        AppTab.SETTINGS -> SettingsTab(
                            chat = chat,
                            onOpenSetup = { setupOpen = true },
                            onOpenModule = { module = it },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                if (!WindowInsets.isImeVisible) {
                    if (module == null && !setupOpen && !voiceOpen) PixelRunway()
                    CyberDock(
                        selected = tab,
                        onSelect = { tab = it; module = null },
                        coreState = chat.nexState,
                        onCore = { voiceOpen = true }
                    )
                }
            }
            module?.let { page ->
                CyberBackdrop(Modifier.fillMaxSize(), scene = BackdropScene.PLAIN) {
                    ToolPage(page.title, onBack = { module = null }, modifier = frame.imePadding()) {
                        ModuleContent(page, chat, onToChat = ::toChat, onTarget = ::openTarget)
                    }
                }
            }
            if (setupOpen) {
                CyberBackdrop(Modifier.fillMaxSize(), scene = BackdropScene.PLAIN) {
                    CoreSetupScreen(
                        chat,
                        onClose = { setupOpen = false },
                        modifier = frame.imePadding(),
                        // After core setup, land on the Command Deck.
                        onFinish = { setupOpen = false; module = null; tab = AppTab.HOME }
                    )
                }
            }
            if (voiceOpen) {
                Box(frame) {
                    VoiceOverlay(chat, onClose = { voiceOpen = false }, onNeedSetup = { setupOpen = true })
                }
            }
            // NEX's state around the front camera, above everything (draws nothing without a punch hole)
            if (ai.hybrid.commandcenter.ui.ThemeState.cameraRing) {
                ai.hybrid.commandcenter.ui.CameraRing(chat.nexState, chat.speaking)
            }
        }
    }
}

/** The tool behind each module tile. */
@Composable
private fun ModuleContent(page: ModulePage, chat: ChatController, onToChat: (String?, Boolean) -> Unit, onTarget: (DeckTarget) -> Unit) {
    val fill = Modifier.fillMaxSize()
    when (page) {
        ModulePage.BROWSER -> BrowserScreen(fill, onSendToStudio = { onToChat(it, false) }, onSendToCouncil = { onToChat(it, true) })
        ModulePage.ARCHIVE -> ArchiveScreen(fill, onSendToStudio = { onToChat(it, false) }, onSendToCouncil = { onToChat(it, true) })
        ModulePage.MODELS -> ModelCenterScreen(fill, chat)
        ModulePage.MESH -> MeshCenterScreen(fill)
        ModulePage.DEVICE -> DeviceCoreScreen(fill)
        ModulePage.REPAIRS -> RepairPanel(fill, onSendToCouncil = { onToChat(it, true) })
        ModulePage.CONNECTORS -> PluginMarket(fill)
        ModulePage.STATUS -> CommandDeckScreen(
            chat = chat,
            onNavigate = onTarget,
            onCompose = { text, target -> onToChat(text, target == DeckTarget.COUNCIL) },
            modifier = fill
        )
        ModulePage.PLATFORM -> PlatformCenterScreen(fill)
        ModulePage.SYSTEM -> SettingsPanel(fill)
        ModulePage.MISSIONS -> MissionConsoleScreen(fill, chat, onTarget)
    }
}
