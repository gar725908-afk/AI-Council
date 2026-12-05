# NEXUS Mesh — план тестирования

Три уровня: автоматические тесты на JVM (каждая сборка), сквозной тест на
Android-эмуляторе в GitHub Actions (каждый push в ветку) и ручная проверка
на физических телефонах (делает владелец).

## 1. Автоматические тесты (JVM, Robolectric)

Запуск: `gradle :app:testDebugUnitTest --tests "ai.hybrid.commandcenter.mesh.*"`.
Узлы в тестах — настоящие: TCP-сокеты на `127.0.0.1`, TLS 1.3 через Conscrypt
(BoringSSL), настоящие сообщения протокола. Заглушен только исполнитель
(`EchoWorker` отвечает строкой вместо модели) и Android Keystore (программный
ключ P-256).

| Тест | Что доказывает |
|---|---|
| `twoPhonesPairOverMutualTlsAndRunARealTask` | Сопряжение → оба доверяют друг другу → канал TLS 1.3 → задача выполнена исполнителем, результат вернулся, история у обоих, ping и профиль возможностей |
| `MeshTaskCapsuleTest.capsuleSignatureBindsTypedInputLeaseExecutorAndFence` | Подпись requester привязывает input, executor, lease, попытку и fencing token; истёкший и изменённый capsule отклоняются |
| `MeshTaskCapsuleTest.signedProgressAndResultAreBoundToCapsuleAndOutputDigest` | Подпись executor проверяет progress note и SHA-256 результата; подмена текста/digest не проходит, timestamps tolerируют только ограниченный 30-секундный clock skew |
| `MeshTaskCapsuleTest.logicalRequestDigestSurvivesExecutorRetryWhileFenceChanges` | При failover между узлами сохраняется digest логической задачи и меняется fence |
| `MeshOmniMemTest.localObjectIsChunkedEncryptedSignedAndSurvivesRestart` | Локальный объект разбит на AES-GCM чанки, подписан, не оставляет plaintext на диске и читается после повторного открытия vault |
| `MeshOmniMemTest.replicaStoresOnlyOpaqueCiphertextAndNeedsExplicitStorageConsent` | Реплика хранит ciphertext без data key; выключенное согласие не принимает объект |
| `MeshOmniMemTest.rejectsWrongSignerTamperedChunkAndOverQuotaReplica` | Неверный сертификат, изменённый hash и превышение квоты отклоняются |
| `MeshOmniMemTest.ownerCanRepairMissingCiphertextButRejectsUnlistedBytes` | Owner восстанавливает только чанк, hash которого уже подписан в его локальном manifest |
| `threeNodesReplicateSignedOmniMemChunksOnlyToAConsentingTrustedPeer` | Три MeshNode: TLS-репликация принимается только включившим storage узлом; затем owner удаляет локальный чанк и получает его у доверенной реплики, проверяя manifest, digest и итоговое AES-GCM чтение |
| `essRetriesOnSecondNodeWithSameLogicalDigestAndNewFence` | Три реальных MeshNode: первый executor падает, ESS повторяет операцию на другом узле; проверяются попытка, digest, fence и результат |
| `theInviterCallsTheJoinerBackOnItsListeningPort` | Сохраняется настоящий порт присоединившегося (из `hello`), после разрыва пригласивший сам дозванивается и даёт задачу — роли не закреплены |
| `ownerMustConfirmOnBothPhones` | Без подтверждения на обоих телефонах устройство не становится доверенным |
| `wrongSecretAndSwappedKeyAreRefused` | Неверный секрет и подменённый ключ отвергаются |
| `revokedPhoneCanNoLongerRunTasks` | После отзыва задачи не выполняются |
| `resourceGovernorRejectsWithAnHonestReason` | Профиль «Минимум» без зарядки — отказ с причиной, статус «Отклонена» |
| `onlyLocalCoresServeOtherPhonesByDefault` | Облачное ядро для чужих задач запрещено по умолчанию; частные адреса Ollama/LM Studio — локальные, DNS-имена — нет |
| `taskHistorySurvivesARestartAndUnfinishedTasksAreMarkedInterrupted` | История переживает перезапуск, «зависшие» задачи помечаются «Прервано» |
| `storedHistoryIsTrimmedAndRoundTrips` | Хранимая история обрезается и устойчива к испорченным данным |
| `aRevealThatBreaksItsCommitmentIsRefused` | «Ручной» клиент на настоящем проводе знает секрет, но после `pair_nonce` раскрывает другое число — отказ «Проверка кода», код не показывается, событие в журнале |
| `aCopiedInviteCannotTakeOverAPairingInProgress` | Второе устройство с той же ссылкой (и секретом) не может перехватить идущее сопряжение; исходное сопряжение завершается |
| `simultaneousConfirmationsNeverLoseEachOther` | 12 раз подряд оба владельца нажимают «Код совпадает» одновременно — ни одно подтверждение не теряется |
| `theCiHostFlowWorksAgainstALocalPhone` | Тот же код второго узла, что в сквозном тесте CI, против локального «телефона» |
| `framesRoundTripAndUnknownTypesOrOpsAreRejected` | Закрытая схема v5: Task frame требует capsule; неизвестные типы/операции, версии v1/v2/v3/v4, не-hex `proof`/`commit`/`nonce`, лишняя длина — отказ |
| `proofBindsKeysAndCommitmentAndTheCodeNeedsBothNonces` | HMAC-доказательство зависит от обоих ключей и обязательства; код одинаков на обеих сторонах |
| `v1CodesCouldBeSteeredByTryingKeysV2CodesCannot` | Демонстрация, зачем v2: для формулы v1 ключ с тем же кодом находится перебором (2,7 млн попыток, ≈3 с на одном ядре в CI-окружении); в v2 код для одного ключа разный при каждой паре чисел, а обязательство не даёт сменить число |
| `invitesSurviveMessengersAndExpire` | Ссылка переживает переносы строк мессенджеров, истекает через 10 минут |
| `privateAddressRules` | Частные/Tailscale/loopback адреса — да, публичные — нет |
| `governorProfiles` | Пороги профилей |

Скриншот экрана Mesh с настоящим запросом сопряжения между двумя узлами —
`MeshGalleryTest` (`-Pnexus.screenshots=true`, файл `m01_mesh_pairing.png`).

## 2. Сквозной тест: эмулятор ↔ второй узел на машине CI

Workflow `nexus-android-emulator.yml`, скрипт `scripts/emulator-smoke.sh`.

1. Приложение на эмуляторе (Android 14, x86_64) проходит основной сценарий
   и подключает ядро ИИ.
2. Отдельный запуск `NexusSmokeTest#e_meshJourney`: «Модули» → «Mesh» →
   включить узел (ключ создаётся в **настоящем** Android Keystore эмулятора) →
   «Пригласить телефон»; ссылка сохраняется в файл приложения. Снимок 30.
3. На машине CI запускается второй узел (`MeshHostPeerE2E`, программный ключ,
   имя «ПК-узел CI»). Он читает ссылку, закрепляет ключ телефона из неё и
   подключается через `adb forward tcp:47811` — настоящий TCP и TLS до
   приложения на эмуляторе.
4. Телефон показывает код (снимок 31), тест нажимает «Код совпадает»; второй
   узел подтверждает со своей стороны. Снимок 32 — сопряжено.
5. Второй узел: 5 ping, `node.status`, `runtime.benchmark`, затем
   `inference.run` «Ответь одним предложением: что такое NEXUS Mesh?». Ответ
   генерирует ядро ИИ эмулятора. Снимок 33 — задача в истории телефона.
6. Артефакты: `mesh-result.txt` (журнал второго узла с ответом и замерами),
   `mesh-instrument.txt`, `mesh-host.txt`, снимки 30–33, logcat.

Ограничение: второй узел — не Android, а JVM-процесс с тем же кодом узла.
mDNS этим тестом не проверяется (эмулятор за NAT).

### Результаты прогонов

**Прогон `44837929289`, коммит `abc1753` (2026-11-20, GitHub Actions) — зелёный.**
Журнал второго узла (`mesh-result.txt`), без сокращений по сути:

```
invite from Google sdk_gphone64_x86_64 NX-000F-0294, pinned key 000f0294773db90a
pairing started, SAS 412 909
paired; channel TLSv1.3 · AES_128_GCM_SHA256
ping 151, 2, 2, 1, 1 ms
status ok=true in 99 ms: {"android": 34, "abi": "x86_64", "cores": 2, "ramTotalMb": 3922,
  "llamaCpu": "CPU: SSE3 SSSE3 AVX F16C REPACK", "core": "на телефоне: Gemma 3 270m It",
  "profile": "BALANCED", …}
benchmark ok=true in 967 ms: {"core":"на телефоне: Gemma 3 270m It","seconds":"0.82","chars":88,"charsPerSecond":"107.0"}
task ok=true in 1856 ms
answer: NexUS Mesh — это личная сеть, которая использует ИИ для обеспечения безопасности и конфиденциальности данных.
```

На эмуляторе: ключ в настоящем Android Keystore, код 412 909 подтверждён
нажатием «Код совпадает», задача «Ответ модели» выполнена моделью телефона
(Gemma 3 270M через llama.cpp) и отмечена «Готово» в истории (`OK (1 test)`,
55 с). Снимки 30–33 — в артефакте прогона.

**Прогон `44884844749`, коммит `6a5b974` (2026-11-21) — протокол v2 (commit–reveal), сквозной тест Mesh зелёный:**

```
invite from Google sdk_gphone64_x86_64 NX-3C93-6884, pinned key 3c936884b55917dd
pairing started, SAS 133 639
paired; channel TLSv1.3 · AES_128_GCM_SHA256
ping 207, 41, 11, 1, 11 ms
status ok=true in 75 ms: {"android": 34, "abi": "x86_64", "llamaCpu": "CPU: SSE3 SSSE3 AVX F16C REPACK",
  "core": "на телефоне: Gemma 3 270m It", "profile": "BALANCED", "acceptsTasks": true, …}
benchmark ok=true in 1275 ms: {"core":"на телефоне: Gemma 3 270m It","seconds":"1.26","chars":95,"charsPerSecond":"75.1"}
task ok=true in 516 ms
```

Код появился на обоих концах только после обмена `pair_nonce`/`pair_reveal`;
`OK (1 test)` на эмуляторе за 57 с. Основной сценарий этого прогона упал по
другой причине — `NetworkOnMainThreadException` в чате через Ollama (см.
[ответ на аудит](NEXUS_AUDIT_RESPONSE_RU.md), «Результаты прогонов»); исправлено
следующим коммитом.

**Что нашли предыдущие прогоны (и что исправлено):**

| Прогон | Что случилось | Исправление |
|---|---|---|
| `44825448102` (`3be3bda`) | Скрипт принял сообщение `run-as` «нет файла» за ссылку — второй узел упал за 42 с; таймер приглашения держал экран «занятым» в UI-тесте | `abc1753`/`38e286f`: принимается только текст `nexus-mesh:1:…`; таймер тикает на `Dispatchers.Default` |
| `44831772256` (`38e286f`) | Телефон показал «Сопряжено», а второй узел не получил подтверждение и через 2 минуты сдался | Нажатие «Код совпадает» шло с главного потока Android: запись в сокет запрещена (`NetworkOnMainThreadException`), ошибку глушил `runCatching`. В `abc1753` у каждой сессии свой поток записи — эта же ошибка ломала бы «Проверить связь» и «Выполнить там» на настоящем телефоне |

## 3. Проверка на физических телефонах (владелец)

Подготовка: свежие сборки NEXUS на всех телефонах, на одном из них
подключено ядро ИИ (модель на телефоне или ПК с Ollama).

| № | Сценарий | Ожидаемый результат |
|---|---|---|
| 1 | Два телефона в одной Wi-Fi: включить узлы, пригласить, отсканировать QR, сверить код, подтвердить на обоих | Оба в «Мои устройства», «На связи · TLSv1.3 …» |
| 2 | С телефона без ядра — «Выполнить там» на телефоне с ядром | Ответ модели второго телефона, задача «Готово» на обоих |
| 3 | В обратную сторону | Тоже работает (роли не закреплены) |
| 4 | Перезапустить Wi-Fi роутер / сменить IP | Телефон находится снова (mDNS), «Подключить» работает |
| 5 | Выключить Wi-Fi на исполнителе во время задачи | Отправитель получает «Сбой», без вечного «Выполняется» |
| 6 | Профиль «Минимум», телефон не на зарядке | Отказ «только на зарядке» |
| 7 | Ядро исполнителя — облако, переключатель облачного ядра выключен | Отказ «Владелец не разрешил…» |
| 8 | «Отозвать» на A | Связь рвётся, задачи от B не принимаются |
| 9 | Отправить ссылку третьему лицу, присоединиться им | На A — запрос с кодом, которого нет на B → «Отклонить» |
| 10 | Закрыть NEXUS свайпом во время задачи, открыть снова | Задача в истории — «Прервано» |
| 11 | Разные сети через Tailscale (оба в одной tailnet) | Сопряжение и задача проходят по адресу 100.x |
| 12 | Три телефона: A даёт задачи B и C по очереди | Обе задачи выполнены, история у каждого |
| 13 | Три телефона: A передаёт объект на B с включённым OMNIMEM и C с выключенным | B подтверждает только ciphertext; C отклоняет без сохранения |
| 14 | Владелец теряет локальный чанк, затем запрашивает его у доверенной полной реплики | Трёхузловой JVM/TLS test восстанавливает ciphertext, проверяет hash и расшифровывает итог; ручной API, не offline repair |
| 15 | A удаляет объект или становится offline после репликации | Recovery работает только пока у A остался локальный wrapped key и доступна выбранная реплика; tombstone и автоматический поиск не реализованы |

Сценарии 1–3 закрывают Gate фазы 1–2 из ТЗ («два реальных телефона
доверяют друг другу и обмениваются реальными задачами»).

## Замеры

`runtime.benchmark` возвращает `seconds`, `chars`, `charsPerSecond` для
ответа ядра исполнителя на фиксированный вопрос, плюс время задачи целиком у
отправителя (ядро + сеть). Для сравнения с локальным запуском — тот же вопрос
в чате на исполнителе.

Замеры **на эмуляторе CI** (Android 14 x86_64, 2 ядра, выбран CPU-вариант
llama.cpp с AVX) — это не телефон, цифры только для сравнения сборок:

| Что | Время ответа |
|---|---|
| Qwen3.5 0.8B, найденный файл, сборка llama.cpp `-O0` (до среза 52) | 371.1 с |
| Qwen3.5 0.8B, та же задача, `-O3` + CPU-варианты | 13.4 с (`38e286f`), 17.9 с (`abc1753`) |
| Qwen3 0.6B, скачан из каталога | 17.0 с |
| Gemma 3 270M, найденный файл | 5.9 с |
| `runtime.benchmark` через Mesh (Gemma 3 270M) | 0.82 с, 107 симв./с |
| RTT ping по каналу Mesh (adb forward, одна машина) | 1–2 мс после первого (151 мс) |

На телефонах замеры не проводились.
