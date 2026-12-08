package ai.hybrid.commandcenter.androidbridge

/**
 * Permission Center inventory. This list mirrors AndroidManifest.xml exactly.
 * Special system-mediated access (Accessibility, MediaProjection, Shizuku,
 * Root) is described by Device Core because it is not represented by a simple
 * uses-permission runtime grant.
 */
object PermissionCatalog {

    enum class Grant { INSTALL_TIME, USER_SETTING, RUNTIME }

    data class Entry(
        val permission: String,
        val title: String,
        val purpose: String,
        val grant: Grant
    )

    val declared: List<Entry> = listOf(
        Entry(
            "moe.shizuku.manager.permission.API_V23",
            "Доступ NEXUS через Shizuku",
            "Разрешение Shizuku Manager для передачи системных вызовов через Binder. Само по себе не запускает службу: требуется активный Binder и подтверждение владельца в Shizuku.",
            Grant.USER_SETTING
        ),
        Entry(
            "android.permission.INTERNET",
            "Интернет",
            "Подключение к выбранным провайдерам, Ollama в локальной сети и HTTPS-загрузка моделей.",
            Grant.INSTALL_TIME
        ),
        Entry(
            "android.permission.ACCESS_NETWORK_STATE",
            "Состояние сети",
            "Проверка доступности сети для моделей, коннекторов и NEXUS Mesh.",
            Grant.INSTALL_TIME
        ),
        Entry(
            "android.permission.REQUEST_INSTALL_PACKAGES",
            "Установка обновлений",
            "Разрешает начать установку APK-обновления только после явного действия владельца.",
            Grant.USER_SETTING
        ),
        Entry(
            "android.permission.CAMERA",
            "Камера и фонарик",
            "Управление вспышкой и работа камеры только после системного разрешения владельца.",
            Grant.RUNTIME
        ),
        Entry(
            "android.permission.RECORD_AUDIO",
            "Микрофон",
            "Распознавание речи только после нажатия голосовой кнопки; постоянное фоновое прослушивание не включается.",
            Grant.RUNTIME
        ),
        Entry(
            "android.permission.FOREGROUND_SERVICE",
            "Служба на переднем плане",
            "Базовая декларация Android для видимых длительных задач NEXUS.",
            Grant.INSTALL_TIME
        ),
        Entry(
            "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
            "Служба захвата экрана",
            "Тип foreground service для MediaProjection. Сам снимок всё равно требует отдельного системного согласия на сессию.",
            Grant.INSTALL_TIME
        ),
        Entry(
            "android.permission.READ_EXTERNAL_STORAGE",
            "Чтение общих файлов (старые Android)",
            "Совместимость с Android 12L и ниже; ограничено maxSdkVersion=32. На новых версиях используется системный выбор файлов.",
            Grant.RUNTIME
        ),
        Entry(
            "android.permission.MANAGE_EXTERNAL_STORAGE",
            "Доступ к общему хранилищу",
            "Расширенное чтение общих файлов, в том числе поиск уже имеющихся файлов моделей. Не открывает приватные каталоги других приложений; для обычного импорта предпочтителен SAF.",
            Grant.USER_SETTING
        ),
        Entry(
            "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
            "Специальная фоновая служба",
            "Декларация Android для видимого foreground worker NEXUS Mesh; сама по себе не даёт скрытого или неограниченного фонового запуска.",
            Grant.INSTALL_TIME
        ),
        Entry(
            "android.permission.POST_NOTIFICATIONS",
            "Уведомления",
            "Показывает статус Mesh и другие уведомления NEXUS. На Android 13 и новее требуется системное разрешение пользователя.",
            Grant.RUNTIME
        ),
        Entry(
            "android.permission.ACCESS_WIFI_STATE",
            "Состояние Wi‑Fi",
            "Чтение состояния Wi‑Fi для диагностики и обнаружения собственных устройств NEXUS Mesh.",
            Grant.INSTALL_TIME
        ),
        Entry(
            "android.permission.CHANGE_WIFI_MULTICAST_STATE",
            "Обнаружение устройств в локальной сети",
            "Разрешает использовать multicast lock для mDNS-обнаружения доверенных устройств в NEXUS Mesh.",
            Grant.INSTALL_TIME
        ),
        Entry(
            "com.android.alarm.permission.SET_ALARM",
            "Передача будильника системным часам",
            "Передаёт запрос будильника или таймера приложению часов через системный Intent; NEXUS не меняет чужие будильники напрямую.",
            Grant.INSTALL_TIME
        )
    )

    /** Sensitive permissions not declared in the manifest. */
    val notRequested: List<Pair<String, String>> = listOf(
        "Контакты" to "NEXUS не запрашивает доступ к адресной книге.",
        "Геолокация" to "NEXUS не запрашивает координаты устройства.",
        "SMS и журнал звонков" to "NEXUS не запрашивает доступ к сообщениям и истории вызовов."
    )
}
