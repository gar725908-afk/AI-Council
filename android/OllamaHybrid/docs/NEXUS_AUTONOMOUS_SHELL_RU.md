# Автоматические команды локального ИИ в NEXUS 0.8.7

```mermaid
flowchart LR
    V[Текст / офлайн-голос] --> A[AI-core · ChatController]
    A --> P[AgentToolCallProtocol]
    P --> D[NexusAgentToolRuntime / BridgeGateway]
    D --> F[FileTool · documents.*]
    D --> B[ShellTool · shell.exec]
    D --> S[ShizukuTool · shizuku.shell]
    D --> T[TermuxTool · termux.exec]
    D --> R[RootTool · root.shell]
    F & B & S & T & R --> O[Результат / stdout / stderr / exit_code / UID]
    O --> A
```

Команды выполняет приложение из tool-call модели. Вводить их в ручную консоль или подтверждать повторно в NEXUS не требуется. Общий runtime не содержит списка разрешённых shell-команд, максимального количества вызовов или тайм-аута команды по умолчанию. Существующий `shell.query` сохранён для совместимости; полный shell доступен через новые инструменты.

## 1. Модули и контракт

| Модуль | Реализация | Назначение |
|---|---|---|
| AI-core | `ChatController`, локальный gateway | Генерация ответа или вызова инструмента |
| Dispatcher | `NexusDeviceToolRuntime`, `BridgeGateway` | Выбор исполнителя, однократное выполнение, журнал |
| FileTool | `NexusDocumentTool`, `NexusDocumentTree` | Файлы и папки выбранного SAF-дерева |
| ShellTool | `ShellCommandTool` | Android `sh`, выбор `backend` |
| ShizukuTool | `ShizukuShellTool`, `ShizukuTransport`, `NexusPrivilegedService` | Shell под UID сервера Shizuku |
| TermuxTool | `TermuxTool`, `TermuxTransport` | Bash и установленные пакеты Termux |
| RootTool | `PrivilegedShellTool`, `RootShellExecutor` | UID 0 через Shizuku Root или прямой `su` |

Используется существующий интерфейс `AndroidBridgeTool`, а не отдельный runtime для консоли. Его основной метод:

```kotlin
suspend fun execute(request: BridgeRequest, transport: BridgeTransport): BridgeResult
```

Пример фактического вызова модели:

```xml
<nexus_tool_call>{"toolId":"shizuku.shell","arguments":{"command":"getprop ro.product.model; df -h /data"}}</nexus_tool_call>
```

Аргументы shell-инструментов:

```json
{
  "command": "id",
  "backend": "root",
  "workingDirectory": "/data/local/tmp",
  "timeoutSeconds": 0
}
```

Обязателен только `command`. `backend` имеет значения `auto`, `builtin`, `shizuku`, `termux`, `root`. Совместимость конкретного инструмента с исполнителем проверяется как часть его контракта. `timeoutSeconds=0` и отсутствие поля означают отсутствие срока завершения команды.

## 2. Shizuku

В сборке используются `dev.rikka.shizuku:api:13.1.5` и `provider:13.1.5`. Публичный API этой версии использует `UserService`; `newProcess` не является доступным публичным методом в подключённом артефакте. `ShizukuBinderWrapper` предназначен для оборачивания Binder системных служб, а не для создания shell-процесса. Это разные способы использования Shizuku. [Документация API](https://github.com/RikkaApps/Shizuku-API)

Подключение в Gradle:

```kotlin
implementation("dev.rikka.shizuku:api:13.1.5")
implementation("dev.rikka.shizuku:provider:13.1.5")
```

Объявления NEXUS в Manifest:

```xml
<uses-permission android:name="moe.shizuku.manager.permission.API_V23" />
<!-- Внутри application -->
<provider
    android:name="rikka.shizuku.ShizukuProvider"
    android:authorities="${applicationId}.shizuku"
    android:exported="true"
    android:enabled="true"
    android:multiprocess="false"
    android:permission="android.permission.INTERACT_ACROSS_USERS_FULL" />
```

Первичное системное разрешение запрашивает существующая кнопка в разделе «Устройство». Если оно уже выдано, повторного диалога NEXUS не добавляет:

```kotlin
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

fun requestShizukuAccess() {
    if (Shizuku.pingBinder() &&
        Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
        Shizuku.requestPermission(7301)
    }
}
```

Рабочий Kotlin-вызов исполнителя внутри этого проекта:

```kotlin
import android.content.Context
import ai.hybrid.commandcenter.androidbridge.ShizukuTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

suspend fun shizukuExec(context: Context, command: String) =
    runInterruptible(Dispatchers.IO) {
        ShizukuTransport.run(context, command, timeoutSeconds = 0, requiredUid = -1)
    }
```

Результат содержит `stdout`, `stderr`, `exitCode`, `uid`, `success`, `detail`. ADB-запуск Shizuku обычно даёт UID 2000, root-запуск — UID 0. UserService проверяет запрошенный UID перед запуском. Вывод идёт через `ParcelFileDescriptor`, поэтому его размер не ограничивается размером одной Binder-транзакции.

Для интерфейса системной службы обёртка выглядит так; сам Binder и интерфейс конкретной службы нужно получать по её API:

```kotlin
import android.os.IBinder
import rikka.shizuku.ShizukuBinderWrapper

fun viaShizuku(serviceBinder: IBinder): IBinder = ShizukuBinderWrapper(serviceBinder)
```

## 3. Termux

Реализован официальный `RUN_COMMAND` через экспортируемый `com.termux.app.RunCommandService`. Для получения результата нужен Termux 0.109+. Tasker и отдельный коннектор не нужны. Один раз должны быть выданы `com.termux.permission.RUN_COMMAND` и включено `allow-external-apps=true` в настройках Termux. [Контракт RUN_COMMAND](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent)

```kotlin
import android.content.Context
import ai.hybrid.commandcenter.androidbridge.TermuxTransport

suspend fun termuxExec(context: Context, command: String) =
    TermuxTransport.run(context, command, directory = null, timeoutSeconds = 0)
```

Внутри отправляется настоящий Intent с такими полями; `callback` — созданный NEXUS одноразовый mutable PendingIntent на неэкспортируемый `TermuxResultReceiver`:

```kotlin
import android.app.PendingIntent
import android.content.Intent

fun termuxIntent(command: String, callback: PendingIntent): Intent =
    Intent("com.termux.RUN_COMMAND")
        .setClassName("com.termux", "com.termux.app.RunCommandService")
        .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
        .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c", command))
        .putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
        .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
        .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", callback)
```

Полный код создания callback, корреляции одновременных запросов и разбора результата находится в [TermuxTransport.kt](../app/src/main/java/ai/hybrid/commandcenter/androidbridge/TermuxTransport.kt). Он также получает UID фактического интерпретатора и удаляет служебный маркер из пользовательского stdout.

| Способ | Поведение |
|---|---|
| RUN_COMMAND | Реализован. После первичной настройки команды и результат идут автоматически |
| Termux:Tasker | Дополнительный плагин для Tasker, для NEXUS избыточен |
| termux-am | Вспомогательная утилита отправки Android Intent; не отдельный транспорт NEXUS |
| Прямой TermuxService | Внутренняя служба Termux; стороннее приложение использует RunCommandService |
| Запуск бинарников Termux через Shizuku | ADB UID не становится UID Termux. Root способен работать с дополнительными UID и окружением, но это не заменяет штатную инициализацию Termux |

Termux является дополнительным исполнителем. Встроенный shell, Shizuku и root уже находятся в NEXUS и не требуют установки Termux.

## 4. Root

Наличие файла `su` само по себе не доказывает доступ. Диагностика запускает `su -c id -u`, а рабочий вызов получает UID из того же процесса, который выполняет команду. Если получен не UID 0, тело root-команды не запускается. Отказ менеджера, отсутствие `su` и ненулевой exit возвращаются результатом инструмента.

```kotlin
import ai.hybrid.commandcenter.androidbridge.RootAccessProbe
import ai.hybrid.commandcenter.androidbridge.RootShellExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

suspend fun detectRoot() = runInterruptible(Dispatchers.IO) { RootAccessProbe.check() }
suspend fun rootExec(command: String) = runInterruptible(Dispatchers.IO) {
    RootShellExecutor.run(command, timeoutSeconds = 0)
}
```

Обычный вызов агента не делает дополнительный `su`-пробник перед каждой командой. Он сразу вызывает исполнителя. `root.shell` выбирает Shizuku Root, если доступен, затем прямой root. Для обязательного прямого `su` модель указывает `backend=root`.

## 5. Полный поток выполнения

Выбор по приоритету выполняется среди подходящих исполнителей: native → Shizuku → Termux → root. У `shell.exec` с `backend=auto` native пригоден всегда, поэтому используется обычный Android sh. Для системного действия модель выбирает `shizuku.shell`, `root.shell` или явный `backend`. Это не означает повторный запуск уже выполнившейся команды на всех четырёх исполнителях.

```kotlin
import android.content.Context
import ai.hybrid.commandcenter.NexusApplication
import ai.hybrid.commandcenter.androidbridge.AgentToolOrigin
import ai.hybrid.commandcenter.androidbridge.AgentToolProposal

suspend fun executeFromAgent(context: Context) =
    (context.applicationContext as NexusApplication).deviceToolRuntime.propose(
        AgentToolProposal("root.shell", mapOf("command" to "id", "backend" to "root")),
        AgentToolOrigin.NEX
    )
```

Текстовый и голосовой чат вызывают один `resolveChatTools`. После исполнения он передаёт модели JSON с результатом, включая ошибку. Модель может выполнить следующий шаг или сформировать ответ. Журнал фиксирует попытку до выполнения и фактический результат после него.

Ошибка формата tool-call также возвращается модели автоматически: `status=invalid_call`, `executed=false`. Модель получает свой предыдущий вызов и исправляет его формат. Некорректный вызов не исполняется; выполненные до него действия сохраняются в истории и автоматически не повторяются. Отмена владельцем прерывает и этот этап.

В шапке чата нажми «Контекст · ∞». По умолчанию стоит галочка «Без ограничений». Чтобы задать размер вручную, сдвинь ползунок до нужного значения от 1 до 1 000 000 токенов или введи точное число. Для возврата к динамическому окну поставь галочку снова. Нажми «Применить». Выбор сохраняется для этого чата и действует со следующего запроса. История, запрос и ответ делят одно окно.

В режиме «Без ограничений» GGUF начинает с 512 позиций и увеличивает память по мере поступления текста и генерации, в том числе за пределами обучающего окна и отметки 1 000 000. Отдельной квоты на ответ нет. При расширении ядро освобождает старую память и воспроизводит токены с сохранением состояния сэмплера и границ пакетов. За пределами обучающего окна качество может снижаться. Для моделей с фиксированной таблицей позиций нужны соответствующие строки в самом файле. При включённой галочке LiteRT-LM и Ollama выбирают окно сами, при ручном выборе NEXUS передаёт им заданный размер.

## 6. Android и файлы

Manifest содержит объявления, необходимые для реального вызова API. Это не дополнительный запрет ИИ-слоя. Удаление объявления permission не выдаёт приложению полномочия.

| Возможность | Механизм |
|---|---|
| Выбранная папка | SAF, persistable URI grant, `documents.*` |
| Общие файлы по пути | MANAGE_EXTERNAL_STORAGE, если выдан; либо shell соответствующего UID |
| Shizuku / Termux | Их permissions и точечные `<queries>` для пакетов |
| Все пакеты через PackageManager | QUERY_ALL_PACKAGES, если требуется такой способ; Shizuku/root также умеет `pm list packages` |
| Уведомления | POST_NOTIFICATIONS на Android 13+ |
| Фоновая служба | FOREGROUND_SERVICE и разрешение конкретного типа FGS |
| Голос | RECORD_AUDIO; для фонового микрофона — соответствующий FGS |

MANAGE_EXTERNAL_STORAGE не открывает приватные данные других приложений и все каталоги Android/data. SAF подходит для выбранных пользователем документов, а операции с иными правами идут через запущенный Shizuku или разрешённый root. `requestLegacyExternalStorage` не отключает Scoped Storage у приложения с targetSdk 35. [All-files access](https://developer.android.com/training/data-storage/manage-all-files), [видимость пакетов](https://developer.android.com/training/package-visibility/declaring)

Минимальные файловые вызовы через тот же runtime:

```kotlin
import ai.hybrid.commandcenter.androidbridge.AgentToolOrigin
import ai.hybrid.commandcenter.androidbridge.AgentToolProposal
import ai.hybrid.commandcenter.androidbridge.NexusDeviceToolRuntime

suspend fun moveDocument(runtime: NexusDeviceToolRuntime) = runtime.propose(
    AgentToolProposal("documents.move", mapOf("path" to "отчёт.txt", "folder" to "Архив")),
    AgentToolOrigin.NEX
)
suspend fun renameDocument(runtime: NexusDeviceToolRuntime) = runtime.propose(
    AgentToolProposal("documents.rename", mapOf("path" to "Архив/отчёт.txt", "name" to "итог.txt")),
    AgentToolOrigin.NEX
)
suspend fun deleteDocument(runtime: NexusDeviceToolRuntime) = runtime.propose(
    AgentToolProposal("documents.delete", mapOf("path" to "Архив/итог.txt")),
    AgentToolOrigin.NEX
)
```

## 7. Встроенный shell

Минимальный вызов, выполняющийся с UID самого приложения:

```kotlin
import android.content.Context
import ai.hybrid.commandcenter.NexusApplication
import ai.hybrid.commandcenter.androidbridge.AgentToolOrigin
import ai.hybrid.commandcenter.androidbridge.AgentToolProposal

suspend fun builtinExec(context: Context, command: String) =
    (context.applicationContext as NexusApplication).deviceToolRuntime.propose(
        AgentToolProposal("shell.exec", mapOf("command" to command, "backend" to "builtin")),
        AgentToolOrigin.NEX
    )
```

Полная исполняемая реализация находится в [ShellCommandTool.kt](../app/src/main/java/ai/hybrid/commandcenter/androidbridge/ShellCommandTool.kt) и [PrivilegedProcessRunner.kt](../app/src/main/java/ai/hybrid/commandcenter/androidbridge/PrivilegedProcessRunner.kt). stdout и stderr читаются параллельно с процессом. Отсутствие вывода при exit 0 считается успехом. Ненулевой exit сохраняет оба потока. Неверный workingDirectory останавливает весь скрипт до его тела.

## 8. Жизненный цикл и технические особенности

- Shizuku через wireless debugging нужно снова запускать после перезагрузки. Root-запуск и автозапуск зависят от его настроек и root-менеджера. NEXUS отслеживает Binder и создаёт отдельный UserService для каждого вызова. [Руководство Shizuku](https://shizuku.rikka.app/guide/setup/)
- Ожидание подключения UserService завершается ошибкой через 30 секунд. Это срок установления соединения, не лимит работающей команды.
- При отмене builtin/Shizuku останавливается принадлежащая вызову сессия процессов. Намеренно отделённые процессы и особенности su-демона требуют собственной обработки жизненного цикла.
- RUN_COMMAND не предоставляет команду отмены. Отмена или тайм-аут NEXUS прекращает ожидание Termux; удалённый процесс может продолжать работу. Журнал прямо это сообщает. При большом результате Termux может уменьшить callback-пакет; NEXUS сохраняет сведения об исходной длине.
- UID 0 не отменяет SELinux, свойства монтирования разделов и особенности прошивки. Фактическая ошибка возвращается модели, а не подменяется сообщением «готово».
- Android 13 вводит runtime permission уведомлений. Для запуска FGS само по себе разрешение POST_NOTIFICATIONS не обязательно, но уведомление службы требуется. [Документация](https://developer.android.com/develop/ui/compose/notifications/notification-permission)
- Android 14 требует тип foreground service и соответствующее разрешение; microphone имеет дополнительные условия while-in-use. [Типы FGS](https://developer.android.com/about/versions/14/changes/fgs-types-required)
- На targetSdk 35 Android 15 ограничивает время фоновых dataSync/mediaProcessing FGS шестью часами за сутки. Это не универсальный тайм-аут shell и не правило NEXUS. [Изменения Android 15](https://developer.android.com/about/versions/15/behavior-changes-15#fgs-timeout)

## Проверки

`NexusShellToolsTest` проверяет видимость инструментов локальной модели, маршрутизацию, возврат ошибки в голосовой цикл и независимые callbacks Termux. `PrivilegedProcessRunnerTest` проверяет реальные процессы и отдельные потоки. `NexusShellE2ETest` выполняет файловый скрипт на Android, передаёт более 2 МБ через UserService pipe, проверяет UID перед действием и отмену дочерней команды. Отдельный тест реального Shizuku требует установленной, запущенной и авторизованной службы; без неё он явно пропускается. Итоговые числа тестов и сборочный артефакт фиксируются в отчёте выпуска.
