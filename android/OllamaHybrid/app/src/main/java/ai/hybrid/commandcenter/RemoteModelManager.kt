package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.nexus.LanScanner
import ai.hybrid.commandcenter.nexus.OllamaModelHub
import ai.hybrid.commandcenter.nexus.ProviderKind
import ai.hybrid.commandcenter.nexus.defaultProviderEndpoint
import ai.hybrid.commandcenter.ui.Cyber
import ai.hybrid.commandcenter.ui.HudPanel
import ai.hybrid.commandcenter.ui.HudSectionTitle
import ai.hybrid.commandcenter.ui.NexusTypography
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call

/**
 * Remote provider management embedded in Model Center.
 * Provider credentials remain in ChatController's Android Keystore vault;
 * model discovery uses the same provider catalog as the setup wizard.
 */
@Composable
fun RemoteModelManager(chat: ChatController?) {
    if (chat == null) {
        HudPanel(Modifier.fillMaxWidth(), accent = Cyber.Amber, title = "Чат не подключён") {
            Text("Открой Model Center из основного приложения, чтобы управлять провайдерами.", style = NexusTypography.bodySmall)
        }
        return
    }

    val scope = rememberCoroutineScope()
    val providers = remember {
        listOf(CloudOption(ProviderKind.OLLAMA, "Ollama", "Модели на домашнем ПК по LAN", null)) + cloudOptions
    }
    var selectedOption by remember {
        mutableStateOf(providers.firstOrNull { it.kind == chat.providerKind } ?: providers.first())
    }
    var providerMenuExpanded by remember { mutableStateOf(false) }
    var endpoint by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var hasSavedKey by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf(emptyList<String>()) }
    var selectedModel by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf("Выберите провайдера и проверьте доступный каталог моделей.") }

    var customPullTag by remember { mutableStateOf("") }
    var pullingTag by remember { mutableStateOf<String?>(null) }
    var pullStatus by remember { mutableStateOf("") }
    var pullProgress by remember { mutableFloatStateOf(0f) }
    var pullCall by remember { mutableStateOf<Call?>(null) }

    val isOllama = selectedOption.kind == ProviderKind.OLLAMA
    val isCustom = selectedOption.kind == ProviderKind.OPENAI_COMPATIBLE

    fun effectiveEndpoint(): String =
        if (isOllama) LanScanner.normalizeOllamaEndpoint(endpoint)
        else endpoint.trim().ifBlank { defaultProviderEndpoint(selectedOption.kind) }

    suspend fun refreshModels(): List<String> {
        val target = effectiveEndpoint()
        require(target.isNotBlank()) {
            if (isOllama) "Укажи LAN-адрес компьютера с Ollama."
            else "Укажи адрес API-сервера."
        }
        val key = apiKey.trim().ifBlank { chat.storedKey(selectedOption.kind) }
        return withContext(Dispatchers.IO) {
            chat.modelCatalog.listModels(selectedOption.kind, target, key)
        }.also { list ->
            models = list
            selectedModel = list.firstOrNull { it == chat.model && target == chat.endpoint }
                ?: preferredModel(selectedOption.kind, list)
            info = "Каталог обновлён: ${list.size} моделей · ${selectedOption.title}"
            error = null
        }
    }

    LaunchedEffect(selectedOption.kind) {
        endpoint = when {
            selectedOption.kind == chat.providerKind -> chat.endpoint
            selectedOption.kind == ProviderKind.OLLAMA -> ""
            else -> defaultProviderEndpoint(selectedOption.kind)
        }
        apiKey = ""
        models = emptyList()
        selectedModel = null
        filter = ""
        error = null
        info = "Провайдер выбран. Проверь соединение, чтобы получить его актуальный каталог."
        hasSavedKey = runCatching { chat.storedKey(selectedOption.kind).isNotBlank() }.getOrDefault(false)
    }

    HudSectionTitle("Удалённые модели и провайдеры", accent = Cyber.Cyan, trailing = "LIVE")
    Text(
        "Управление выполняется из одного места. Ollama хранит веса на компьютере; облачный каталог возвращает модели, доступные именно твоему API-ключу.",
        style = NexusTypography.bodySmall,
        color = Cyber.TextDim
    )

    Box {
        OutlinedButton(onClick = { providerMenuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text("Провайдер: ${selectedOption.title}")
        }
        DropdownMenu(
            expanded = providerMenuExpanded,
            onDismissRequest = { providerMenuExpanded = false },
            modifier = Modifier.fillMaxWidth(0.9f)
        ) {
            providers.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.title + " · " + option.note) },
                    onClick = {
                        selectedOption = option
                        providerMenuExpanded = false
                    }
                )
            }
        }
    }

    OutlinedTextField(
        value = endpoint,
        onValueChange = { endpoint = it.take(2_048) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(if (isOllama) "Адрес Ollama на компьютере" else if (isCustom) "Свой API endpoint" else "Endpoint") },
        placeholder = { Text(if (isOllama) "192.168.1.10:11434" else defaultProviderEndpoint(selectedOption.kind)) }
    )

    if (!isOllama) {
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it.take(16_384) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            label = { Text(if (hasSavedKey) "API-ключ сохранён · введи новый для замены" else "API-ключ") },
            placeholder = { Text(if (hasSavedKey) "••••••••" else "Вставь ключ провайдера") }
        )
        if (hasSavedKey) {
            Text("Ключ уже хранится в Android Keystore. Пустое поле оставит сохранённый ключ без изменений.",
                style = NexusTypography.bodySmall, color = Cyber.TextDim)
            OutlinedButton(onClick = {
                scope.launch {
                    runCatching { chat.removeKey(selectedOption.kind) }
                        .onSuccess {
                            hasSavedKey = false
                            apiKey = ""
                            error = null
                            info = "Сохранённый ключ удалён из защищённого хранилища."
                        }
                        .onFailure { error = ChatController.friendlyError(it) }
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("Удалить сохранённый API-ключ") }
        }
    } else {
        Text("Скачивание и удаление моделей выполняются на компьютере через его Ollama API. Телефон передаёт только команду и показывает статус.",
            style = NexusTypography.bodySmall, color = Cyber.TextDim)
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            enabled = !checking && pullingTag == null,
            onClick = {
                scope.launch {
                    checking = true
                    error = null
                    info = "Проверяю соединение и загружаю каталог…"
                    runCatching { refreshModels() }
                        .onFailure { error = ChatController.friendlyError(it); info = "Каталог не получен." }
                    checking = false
                }
            },
            modifier = Modifier.weight(1f)
        ) { Text(if (checking) "Проверяю…" else "Проверить каталог") }
        if (models.isNotEmpty()) {
            OutlinedButton(
                enabled = !checking && pullingTag == null,
                onClick = {
                    scope.launch {
                        checking = true
                        runCatching { refreshModels() }
                            .onFailure { error = ChatController.friendlyError(it) }
                        checking = false
                    }
                },
                modifier = Modifier.weight(1f)
            ) { Text("Обновить") }
        }
    }

    Text(info, style = NexusTypography.bodySmall, color = Cyber.TextDim)
    error?.let {
        HudPanel(Modifier.fillMaxWidth(), accent = Cyber.Red, title = "Ошибка провайдера") {
            Text(it, style = NexusTypography.bodySmall)
        }
    }

    if (models.isNotEmpty()) {
        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it.take(80) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Фильтр моделей · ${models.size} доступно") }
        )
        Text("Доступные модели", style = NexusTypography.bodyMedium, color = Cyber.Text)
        val visibleModels = models.filter { filter.isBlank() || it.contains(filter.trim(), ignoreCase = true) }.take(100)
        visibleModels.forEach { modelId ->
            Row(
                modifier = Modifier.fillMaxWidth().clickable { selectedModel = modelId }.padding(vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RadioButton(selected = selectedModel == modelId, onClick = { selectedModel = modelId })
                Text(modelId, modifier = Modifier.weight(1f), style = NexusTypography.bodySmall)
            }
        }
        Button(
            enabled = selectedModel != null && !checking && pullingTag == null,
            onClick = {
                val modelId = selectedModel ?: return@Button
                scope.launch {
                    runCatching {
                        chat.applyProvider(
                            selectedOption.kind,
                            effectiveEndpoint(),
                            modelId,
                            apiKey.trim().ifBlank { null }
                        )
                    }.onSuccess {
                        hasSavedKey = chat.storedKey(selectedOption.kind).isNotBlank()
                        apiKey = ""
                        info = "Активное ядро переключено: ${selectedOption.title} · $modelId"
                    }.onFailure { error = ChatController.friendlyError(it) }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Сделать активным ядром") }
    }

    if (isOllama) {
        Spacer(Modifier.height(6.dp))
        HudSectionTitle("Каталог Ollama", accent = Cyber.Violet)
        Text("Подборка моделей до 9B и ручной ввод любого тега Ollama. Файл модели скачивает сам компьютер; телефон не тянет гигабайты через себя.",
            style = NexusTypography.bodySmall, color = Cyber.TextDim)

        OutlinedTextField(
            value = customPullTag,
            onValueChange = { customPullTag = it.take(256) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Скачать по тегу Ollama") },
            placeholder = { Text("qwen3.5:4b или hf.co/owner/model:Q4_K_M") }
        )
        Button(
            enabled = customPullTag.isNotBlank() && pullingTag == null && !checking,
            onClick = { startOllamaPull(
                endpoint = effectiveEndpoint(),
                tag = customPullTag.trim(),
                scope = scope,
                onStart = { tag ->
                    pullingTag = tag; pullProgress = 0f; pullStatus = "Запрос отправлен Ollama…"; error = null
                },
                onProgress = { progress -> pullProgress = progress.fraction; pullStatus = progress.status },
                onCall = { call -> pullCall = call },
                onFinish = {
                    pullingTag = null; pullCall = null; customPullTag = ""
                    scope.launch { runCatching { refreshModels() }.onFailure { error = ChatController.friendlyError(it) } }
                },
                onError = { message -> pullingTag = null; pullCall = null; error = message }
            ) },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Скачать указанную модель на ПК") }

        OllamaModelHub.offers.forEach { offer ->
            val installedName = OllamaModelHub.installedName(offer, models)
            HudPanel(
                Modifier.fillMaxWidth(),
                accent = if (offer.russianTuned) Cyber.Violet else Cyber.Cyan,
                title = offer.title,
                index = offer.tier.title
            ) {
                Text(offer.note, style = NexusTypography.bodySmall, color = Cyber.TextDim)
                Text("Тег: ${offer.tag} · ${formatSize(offer.downloadBytes)}",
                    style = NexusTypography.bodySmall, color = Cyber.TextFaint)
                if (offer.isNew) Text("НОВАЯ МОДЕЛЬ", style = NexusTypography.bodySmall, color = Cyber.Amber)
                if (installedName != null) {
                    Text("Установлена: $installedName", style = NexusTypography.bodySmall, color = Cyber.Green)
                } else {
                    Button(
                        enabled = pullingTag == null && !checking && endpoint.isNotBlank(),
                        onClick = { startOllamaPull(
                            endpoint = effectiveEndpoint(),
                            tag = offer.tag,
                            scope = scope,
                            onStart = { tag ->
                                pullingTag = tag; pullProgress = 0f; pullStatus = "Запрос отправлен Ollama…"; error = null
                            },
                            onProgress = { progress -> pullProgress = progress.fraction; pullStatus = progress.status },
                            onCall = { call -> pullCall = call },
                            onFinish = {
                                pullingTag = null; pullCall = null
                                scope.launch { runCatching { refreshModels() }.onFailure { error = ChatController.friendlyError(it) } }
                            },
                            onError = { message -> pullingTag = null; pullCall = null; error = message }
                        ) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (pullingTag == offer.tag) "Скачивается…" else "Скачать на ПК") }
                }
            }
        }

        if (pullingTag != null) {
            HudPanel(Modifier.fillMaxWidth(), accent = Cyber.Amber, title = "Загрузка модели", index = "OLLAMA /api/pull") {
                Text(pullingTag.orEmpty(), style = NexusTypography.bodySmall, color = Cyber.Text)
                Text(pullStatus, style = NexusTypography.bodySmall, color = Cyber.TextDim)
                if (pullProgress > 0f) LinearProgressIndicator(progress = { pullProgress }, modifier = Modifier.fillMaxWidth())
                OutlinedButton(
                    onClick = {
                        pullCall?.cancel()
                        pullingTag = null
                        pullCall = null
                        pullStatus = "Загрузка отменена владельцем."
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Отменить загрузку") }
            }
        }

        if (models.isNotEmpty()) {
            HudSectionTitle("Установлено на компьютере", accent = Cyber.Green)
            models.forEach { modelId ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(modelId, modifier = Modifier.weight(1f), style = NexusTypography.bodySmall)
                    if (chat.providerKind == ProviderKind.OLLAMA && chat.model == modelId) {
                        Text("Активное ядро — сначала переключи NEX на другую модель.", 
                            style = NexusTypography.bodySmall, color = Cyber.Amber)
                    }
                    TextButton(onClick = {
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) { OllamaModelHub.delete(effectiveEndpoint(), modelId) }
                            }.onSuccess {
                                info = "Модель удалена на компьютере: $modelId"
                                runCatching { refreshModels() }.onFailure { error = ChatController.friendlyError(it) }
                            }.onFailure { error = ChatController.friendlyError(it) }
                        }
                    }, enabled = pullingTag == null && !checking &&
                        !(chat.providerKind == ProviderKind.OLLAMA && chat.model == modelId)) { Text("Удалить") }
                }
            }
        }
    }

    if (pullingTag != null) {
        Text("Загрузка: ${pullingTag} · ${(pullProgress * 100).toInt()}%", style = NexusTypography.bodySmall, color = Cyber.Amber)
    }
}

private fun startOllamaPull(
    endpoint: String,
    tag: String,
    scope: kotlinx.coroutines.CoroutineScope,
    onStart: (String) -> Unit,
    onProgress: (OllamaModelHub.PullProgress) -> Unit,
    onCall: (Call) -> Unit,
    onFinish: () -> Unit,
    onError: (String) -> Unit
) {
    onStart(tag)
    scope.launch {
        try {
            OllamaModelHub.pull(endpoint, tag, onProgress, onCall)
            onFinish()
        } catch (cancelled: CancellationException) {
            onError("Загрузка отменена.")
            throw cancelled
        } catch (error: Exception) {
            onError(ChatController.friendlyError(error))
        }
    }
}
