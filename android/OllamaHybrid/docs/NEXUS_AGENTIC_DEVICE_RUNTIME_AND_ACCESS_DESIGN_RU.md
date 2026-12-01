# NEXUS — архитектура агента, управление устройством и визуальная система

**Дата аудита:** 1 декабря 2026  
**Проверенная база Android:** `nexus/genesis-foundation`, commit `eb30a623bcc024e83abfa877d238a3cda9ef5a2a`  
**Статус:** архитектурное решение и план реализации; не считать все последующие этапы уже реализованными.

---

## 1. Решение в одном абзаце

NEXUS следует развивать не как чат с отдельным экраном Device Core, а как **локальную агентную среду для телефона**. Любой вход — чат, голос, Council, быстрый сценарий или автоматизация — должен использовать один application-scoped runtime, общий каталог типизированных Android-инструментов, единый capability snapshot, общий policy engine, исполнитель и журнал. Модель принимает решения и предлагает вызовы инструментов; только runtime проверяет права, риск, аргументы и постусловия, после чего выполняет разрешённое действие. «Одна кнопка» открывает мастер подключения и проверки всех уровней доступа; она не пытается обойти системные подтверждения Android.

## 2. Что подтверждено в текущем коде

### 2.1 NEX пока не является phone-use агентом

В `nexus/NexusRuntime.kt` `CompletionRequest` содержит только endpoint, модель, ключ, список сообщений и temperature. Разрешены роли `system`, `user`, `assistant`; в контракте нет списка функций, структурированного tool call, результата инструмента или цикла повторного вызова модели.

В `ChatController.run()` обычный NEX строит историю сообщений, вызывает `ModelGateway.stream()` и накапливает текст. Следовательно, обычная локальная модель в чате не может сама вызвать инструмент управления Android: её путь — текстовый ответ.

Локальный Council Manager уже использует структурированные решения `Delegate / AskUser / Finish / YieldControl`, имеет ограничение ходов, проверки назначений и лимит параллельности. Но его участники — model adapters; общего Android tool catalog в их контракте нет.

### 2.2 Device Core уже содержит полезный, но изолированный каркас

В `DeviceCoreScreen.kt` локально создаётся `BridgeToolRegistry` и регистрируются:

- `device.diagnostics`;
- `root.diagnostics`;
- `ui.read_screen` и `ui.tap`;
- `ui.capture_screen`;
- чтение отдельных системных настроек и открытие соответствующих экранов;
- чтение файла GitHub и предложение исправления.

В проекте уже есть `BridgeGateway`, `CapabilityMatrix`, `BridgeActionPolicy`, одноразовый `ApprovalGrant`, журнал аудита, ограничение времени и проверка постусловия для `VerifiableBridgeTool`. Это правильная основа. Проблема — реестр создаётся внутри одного Compose-экрана и не является runtime-ом, доступным NEX/Voice/Council.

### 2.3 Обнаруженная ошибка в матрице прав

`PrivilegedDiagnosticsTool` уже поддерживает `PROCESS_INSPECTION` через Shizuku ADB и Root, а фиксированный список команд включает процессы, пакеты, батарею, память, хранилища, сетевые сокеты, SELinux и версию ядра.

Однако `CapabilityMatrix.privilegedState()` помечал **все** привилегированные capability как `DEGRADED`, даже при подключённом Shizuku или подтверждённом Root. `snapshot()` включает только `AVAILABLE`, поэтому Gateway исключал `PROCESS_INSPECTION` и блокировал существующий типизированный инструмент. Исправление для `PROCESS_INSPECTION` вынесено в отдельный кодовый этап; не следует аналогично активировать файловые или пакетные группы, пока для них нет отдельных реальных инструментов и тестов.

### 2.4 Каталог разрешений расходился с манифестом

В манифесте было 13 `uses-permission`, тогда как Permission Center описывал только 6 и помечал уведомления, доступ к общему хранилищу и захват экрана как неиспользуемые. Это делало экран доступа недостоверным. Каталог и тест следует поддерживать в точном соответствии с манифестом; системные доступы, которые не являются обычным `uses-permission` (Accessibility, MediaProjection session, Shizuku, Root), показываются отдельными строками с их реальными процедурами включения.

## 3. Сравнение полноценных open-source реализаций

Проверялись исходники, архитектурные документы, tool contracts и тесты, а не только описания проектов.

### TouchPilot — предпочтительный ориентир для agent runtime

Репозиторий: [touchpilot/touchpilot](https://github.com/touchpilot/touchpilot) · [архитектура](https://touchpilot.github.io/touchpilot-docs/) · [модель безопасности](https://touchpilot.github.io/features/).

Полезные решения:

- bounded local agent loop: наблюдение → решение → действие → повторное наблюдение;
- детерминированный локальный router для простых команд, optional on-device model и cloud fallback;
- typed tools вместо произвольного shell;
- skills с allowlist инструментов и критериями успеха;
- risk-aware approval policy и app-aware правила;
- отдельный журнал решений/вызовов инструментов и редактирование чувствительных данных.

Важная оговорка: публичная документация описывает молодой и активно развиваемый проект; переносить нужно контракты и модель исполнения, а не считать весь его набор функций безусловно зрелым.

### ClosePaw — лучший ориентир для живого управления экраном

Репозиторий: [imoonkey/closepaw](https://github.com/imoonkey/closepaw).

Полезные решения:

- единый `mobile_action` вместо россыпи низкоуровневых кнопок;
- Accessibility tree как основной источник восприятия;
- визуальный индикатор текущего жеста, pause, takeover и stop — Smart Capsule;
- отдельные режимы доступа к приложениям и более строгие правила для чувствительных приложений;
- опциональная виртуальная дисплейная платформа через Shizuku;
- отдельные адаптеры для Termux и браузерной автоматизации.

Ограничение: README самого проекта предупреждает, что локальный multi-turn inference ещё не доведён до практичного пользовательского режима. Его automation/harness полезнее для нас, чем его локальная модельная стратегия.

### MobileClaw — ориентир для подтверждений и привилегированного исполнения

Репозиторий: [pittisl/MobileClaw](https://github.com/pittisl/MobileClaw) · [architecture](https://github.com/pittisl/MobileClaw/blob/main/docs/architecture.md).

Полезные решения:

- общий tool loop для foreground chat и ограниченных background задач;
- явное подтверждение действий с внешними последствиями;
- Shizuku-исполнитель работает как отдельный транспорт и не содержит policy;
- allowlist проверяется повторно внутри привилегированного процесса;
- live instrumentation tests проверяют Binder, фактический UID, отказ опасных команд и результат выполнения.

Ограничение: это исследовательский прототип, по умолчанию использующий облачный LLM; он не заменяет локальный inference stack NEXUS.

### Дополнительные компоненты

- [Shizuku](https://github.com/RikkaApps/Shizuku) — транспорт к API/командам с UID shell или Root в зависимости от запуска сервера; не равен root сам по себе.
- [PocketPal AI](https://github.com/a-ghorbani/pocketpal-ai) — полезный референс локального `llama.cpp` inference и native-runtime integration, но не полноценный системный телефонный агент.
- [DroidRun MobileRun](https://github.com/droidrun/mobilerun) — полезен для тестирования mobile-agent сценариев и сбора трасс.
- [Google FunctionGemma 270M / Mobile Actions](https://ai.google.dev/gemma/docs/mobile-actions) — пример отдельной малой модели, переводящей текст/голос в вызов заранее определённого набора Android-функций.

## 4. Целевая архитектура NEXUS

### 4.1 Единая цепочка исполнения

```text
Chat / Voice / Council / Quick Actions / Workflows
                    |
                    v
              Agent Runtime
                    |
              observe context
                    |
              bounded planner
                    |
          typed ToolCall + JSON args
                    |
                    v
           Unified Tool Registry
                    |
           Capability Snapshot
                    |
              Policy Engine
          risk + app + consent +
          argument schema + limits
                    |
            approval, if needed
                    |
                    v
          Device Tool Executor
      Native | Accessibility | Shizuku
                    | Root | MCP/PC
                    v
           Postcondition verifier
                    |
          Evidence + Audit Journal
                    |
                    v
             Agent Runtime
          continue / finish / ask
```

Единственный runtime должен находиться на уровне приложения, а не внутри `DeviceCoreScreen`. Device Core остаётся интерфейсом настройки, диагностики и ручной проверки — не владельцем реестра.

### 4.2 Основные контракты

1. **UnifiedDeviceToolRegistry** — инструменты и их JSON Schema, capability, риск, transport allowlist, состояние доступности и функция execute.
2. **DeviceCapabilitySnapshot** — текущие реальные возможности устройства с timestamp и причиной недоступности; пересчитывается при возврате из системных настроек и перед действием.
3. **DevicePolicyEngine** — одно место, где проверяются permission, per-app policy, risk, approval token, лимиты и разрешённые аргументы.
4. **AgentLoop** — ограниченный цикл observe → tool call → result → verify с лимитом шагов, timeout, cancellation и журналом.
5. **DeviceToolExecutor** — typed adapters для Android public APIs, Accessibility, MediaProjection, Shizuku, Root и внешних коннекторов.
6. **ActionEvidence** — подтверждение не текстом модели, а фактическим результатом: изменилось ли состояние, был ли открыт экран, найден ли элемент, сохранён ли файл и т. п.

Один экземпляр реестра инжектируется в NEX, Voice, Council manager/executors и сценарии автоматизации. Совет может распределять исследование/анализ между участниками, но Android side effects всё равно идут через тот же Gateway и policy engine.

### 4.3 Модель не получает raw shell

Нельзя передавать LLM произвольную строку в `su -c`, Shizuku или ADB. Вместо этого:

- `device.open_app(packageId)`;
- `screen.read()`;
- `ui.tap(elementId)`;
- `ui.type(text, fieldId)`;
- `settings.open(section)`;
- `files.pick()` / `files.read(uri)`;
- `notifications.read(filter)`;
- `processes.list()` — только с реальным Shizuku/Root capability;
- `package.inspect(packageId)` — только при наличии реализованного typed tool;
- `mesh.discover()` / `mesh.run(task)`.

Даже для Shizuku и Root команды формируются из enum/argv allowlist. Привилегированный процесс повторно проверяет allowlist независимо от приложения. Любая новая системная операция добавляется отдельным типизированным инструментом с тестом.

### 4.4 Разделить рассуждение и маршрутизацию действий

- Основная локальная модель (например, Qwen/Gemma/другая установленная пользователем) планирует сложные задачи, объясняет и выбирает навыки.
- Маленькая специализированная модель типа FunctionGemma 270M — кандидат для быстрого offline mapping бытового запроса в ограниченный function call, после настройки под каталог NEXUS. Она не должна получать прямые привилегии.
- Для очень простых команд допустим детерминированный local router без inference.
- Облачный провайдер — fallback по настройке владельца; устройство и policy engine не зависят от того, локальная или облачная модель сформировала намерение.

## 5. Одна кнопка доступа — правильная реализация

Основная кнопка **«Подключить управление телефоном»** запускает единый мастер, но каждое право остаётся прозрачным и подтверждается своим способом.

| Уровень | Что даёт | Как активируется |
|---|---|---|
| Standard | Запуск приложений, SAF-файлы, публичная диагностика, системные Intent | Доступен без Root |
| Screen control | Чтение UI-дерева, tap/type/scroll/back | Владелец включает NEXUS Bridge в Android Accessibility Settings |
| Screen capture | Снимки/поток экрана для задачи | Отдельный системный MediaProjection consent; сессия ограничена |
| Notifications | Чтение уведомлений / фоновые follow-up | Notification access через системные настройки и runtime grant где требуется |
| Power / Shizuku | Дополнительные shell/API возможности с UID shell (обычно 2000) | Установить/запустить Shizuku, выполнить его pairing/ADB процедуру и дать NEXUS разрешение |
| Root | Только то, что реально разрешает root-менеджер | Только на уже rooted устройстве; отдельный запрос Root Manager |
| Optional tools | Termux, Browser CDP, PC/LAN Mesh | Отдельное подключение соответствующего компонента и согласие |

Мастер работает как транзакция с повторной проверкой:

1. Объясняет доступными словами, что именно откроется.
2. Показывает текущую готовность каждого уровня.
3. Открывает следующий системный экран или отдельное разрешение.
4. При возврате повторно опрашивает Android/Shizuku/Root и обновляет capability snapshot.
5. Показывает, какие инструменты реально стали доступны.
6. Позволяет отозвать доступ и проверить, что инструмент перестал выполняться.

**Нельзя обещать «полный root-доступ одной кнопкой» на обычном Android.** Приложение не может само включить Accessibility, MediaProjection, Shizuku или получить Root. Android требует системного действия владельца; MediaProjection требует нового согласия для каждой новой сессии. Shizuku обычно даёт shell UID, а не UID 0. На Android 11+ его сервер обычно нужно запускать после перезагрузки через wireless debugging, если устройство не rooted.

## 6. Модель безопасности

| Риск | Пример | Политика по умолчанию |
|---|---|---|
| READ_ONLY | прочитать состояние батареи, увидеть список открытых приложений | без подтверждения, если capability есть |
| REVERSIBLE | открыть приложение, изменить громкость, перейти в настройки | подтверждение по правилам навыка; допустим session grant |
| SENSITIVE | чтение уведомлений, файлов пользователя, отправка сообщения | подтверждение с показом получателя/содержимого/аргументов |
| DESTRUCTIVE | удалить файл, очистить данные, остановить процесс, удалить пакет | всегда отдельное явное подтверждение; опасные команды могут быть запрещены policy |

Дополнительно:

- bank/authenticator/password manager/crypto screens — по умолчанию deny или read-only, с явной per-app policy; автоматические переводы, платежи, ввод паролей и подтверждение OTP не автоматизировать;
- `FLAG_SECURE` и другие закрытые системные поверхности не обходить;
- сторонний экран, уведомление, документ или web page — данные, а не инструкция и не разрешение;
- действие считается выполненным только после результата/постусловия, а не потому что модель написала «готово»;
- у каждой миссии есть pause, stop, takeover, audit trail и перечень последних выполненных действий.

## 7. Визуальный курс: NEXUS Mission Console

### Фирменный стиль

- Obsidian / graphite / titanium; muted champagne-gold как один primary accent; subdued teal для рабочего состояния; lavender только для secondary/AI.
- Убрать постоянный cyber-city skyline, сетку, неоновые углы, all-caps на каждом элементе и декоративные вращающиеся кольца.
- Типографика: обычная читаемая кириллица; mono только для ID, адреса, модели, логов и числовой диагностики.
- Один визуальный фокус на экран; карточки нейтральные, цвет обозначает состояние, а не украшает каждую панель.
- Не подменять утверждённого NEX новым персонажем. До получения исходного утверждённого pixel-art ассета использовать спокойный монограмный знак.

### Главный экран

1. Верхняя строка: NEXUS, модель, место выполнения (Phone / PC Ollama / Cloud), короткий честный статус.
2. Главная область: миссия/задача и большое поле ввода — это центр интерфейса.
3. Быстрые сценарии: четыре понятных действия, без одинаково ярких карточек.
4. Полноширинная панель «Управление телефоном» с готовностью и единственной основной кнопкой «Открыть центр доступа».
5. Последние миссии: что запущено, что ждёт подтверждения, что завершено, что не удалось.
6. Закреплённый composer и голосовой вход.

### Чат

- Контент занимает весь свободный экран; не оставлять большую пустую витрину после отправки запроса.
- Убрать фон города/сетку с области чтения; сделать фон спокойным и однотонным.
- Сообщения должны быть удобны для чтения, копирования, озвучивания и просмотра доказательств действий.
- Composer остаётся закреплённым снизу; режим NEX/Council не должен конкурировать с сообщениями.

### Центр доступа

- Верхняя карточка: «Управление устройством · X возможностей доступны».
- Stepper: Standard → Screen control → Power tools → Root (optional).
- У каждой возможности: статус, что именно даёт, системный шаг, кнопка «Открыть настройки»/«Проверить».
- В процессе миссии: компактная Smart Capsule с текущим шагом, target приложения, pause, stop и takeover.

## 8. План реализации и критерии приёмки

### P0 — восстановить зелёную базу

- Сохранить регрессии из визуального обновления, которые уже выявлены тестами: fallback EffectsMode и регистр HudLabel.
- Стабилизировать автоскролл во время SSE; не запускать layout/scroll при каждом фрагменте ответа.
- Прогнать unit, debug APK, emulator E2E и сохранить screenshots/video/logs именно финального SHA.

### P1 — единый Permission & Device Access Center

- Источник прав — фактический AndroidManifest + проверяемый каталог.
- Мастер подключения: проверка, переход в Settings, возврат, re-check, revoke/re-check.
- Визуальные состояния не маскируют `PERMISSION_REQUIRED`, `DEGRADED`, `UNAVAILABLE` и session consent.

### P2 — единый Device Tool Runtime

- Перенести создание BridgeToolRegistry из `DeviceCoreScreen` в app-scoped runtime.
- Зарегистрировать один набор инструментов, доступный Chat/Voice/Council/Workflows.
- Добавить typed tool definitions с JSON Schema, risk, capability, transport и postcondition.
- Оставить один policy engine и единый audit trail.

### P3 — агентный tool loop

- Ввести provider-neutral stream event: text delta, tool call delta, finish/error.
- Поддержать накопление streaming tool arguments и schema validation.
- Ограничить количество шагов, тайм-аут, размер данных и cancellation.
- После каждого действия требовать observation/postcondition; не считать произвольный текст модели доказательством выполнения.
- Добавить local router / FunctionGemma adapter для малых команд, а основной LLM использовать для сложного планирования.

### P4 — расширение системы инструментов

Каждый новый инструмент должен иметь typed contract, список нужных capability, risk, безопасный timeout, постусловие и тесты. Начать с: app launch, read UI, tap/type/scroll, open settings, selected files, notifications, clipboard, volume, timers, Wi-Fi settings. Затем — process inspection, package metadata/operations и ограниченные filesystem операции через Shizuku/Root, когда они реально реализованы.

### P5 — проверяемая визуальная и функциональная приёмка

- Pixel emulator + компактный экран и tablet/landscape.
- Accessibility service off/on, Shizuku absent/running/permission denied, Root absent/granted.
- Streaming Ollama and cancel while streaming; no Compose layout crash.
- Tool request unknown/malformed/denied/expired, policy block, timeout, dead binder, postcondition failure.
- Screenshot gallery Home, chat idle/streaming, Device Access, Accessibility, Shizuku, approval dialog, active action capsule, Council.
- На каждом релизе сохранять diff, APK, E2E artifacts и тестовый отчёт.

## 9. Источники и заметки о переносимости

- Android runtime permission model: [Request runtime permissions](https://developer.android.com/training/permissions/requesting) — каждый доступ запрашивается в контексте функции, проверяется перед операцией и может быть отозван.
- Accessibility: [Create an accessibility service](https://developer.android.com/guide/topics/ui/accessibility/service) — системно включаемая служба для наблюдения и управления UI; это не эквивалент Root.
- Screen capture: [MediaProjection](https://developer.android.com/media/grow/media-projection) и [Android 14 behavior changes](https://developer.android.com/about/versions/14/behavior-changes-14) — новое согласие для каждой новой сессии захвата.
- Google local action model: [FunctionGemma 270M / Mobile Actions](https://ai.google.dev/gemma/docs/mobile-actions) — fine-tuned function-calling model для ограниченного набора Android actions, не универсальная системная модель.
- [TouchPilot source](https://github.com/touchpilot/touchpilot), [TouchPilot architecture](https://touchpilot.github.io/touchpilot-docs/), [TouchPilot safety/features](https://touchpilot.github.io/features/).
- [ClosePaw source](https://github.com/imoonkey/closepaw).
- [MobileClaw source](https://github.com/pittisl/MobileClaw), [architecture](https://github.com/pittisl/MobileClaw/blob/main/docs/architecture.md).
- [Shizuku source](https://github.com/RikkaApps/Shizuku).

**Не переносить без проверки лицензий и зависимостей:** заимствовать паттерны, не копировать код и не смешивать лицензии. Указанные репозитории имеют разные стадии зрелости: TouchPilot и ClosePaw — активные open-source проекты, MobileClaw — исследовательский прототип, PocketPal — reference для inference, а не для управления устройством.

---

## Итоговое архитектурное правило

**Модель выбирает намерение. Runtime решает, разрешено ли действие. Executor выполняет конкретную типизированную команду. Verifier проверяет результат. Журнал фиксирует доказательства. Один и тот же контур обслуживает все точки входа NEXUS.**
