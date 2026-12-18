# NEXUS для Android

**[Скачать NEXUS-Android.apk](https://github.com/gar725908-afk/AI-Council/releases/latest/download/NEXUS-Android.apk)** · [Все версии и контрольные суммы](https://github.com/gar725908-afk/AI-Council/releases)

Android 8.0 и новее, ARM64. Для скачивания аккаунт GitHub не нужен. Локальные модели загружаются отдельно в приложении.

Для обновления откройте **Настройки → Обновить NEXUS** и подтвердите установку в Android. В версиях до 0.8.15 скачайте APK по ссылке выше и установите поверх текущей версии с той же подписью.

---

# AI Консилиум (AI Council)

Desktop-приложение на Python / PySide6 / Qt WebEngine для одновременной работы нескольких веб-ИИ с общим чатом и отдельными профилями.

## Возможности
- ChatGPT, Claude, DeepSeek, Kimi, Grok, Qwen, Алиса.
- Общий совет ИИ, рабочие пространства.
- Добавление участников по HTTPS-адресу через настройки.
- Сохранение авторизации локально в отдельных профилях.
- Для нового сайта может потребоваться адаптер веб-интерфейса.

## Windows: быстрый запуск

1. Скачайте архив из **Releases** и распакуйте его в любую папку, например `D:\AI-Council`.
2. Один раз запустите `INSTALL_AND_LAUNCH.bat`. Скрипт создаст локальное окружение `.venv`, установит зависимости и запустит программу.
3. В следующие разы запускайте `START_AI_COUNCIL.bat` или `OPEN_AI_COUNCIL.ps1`.
4. Учетные записи сервисов добавляются пользователем отдельно на его компьютере.

Также можно запускать напрямую:
```
python -m pip install -r requirements.txt
python main.py
```

## Конфиденциальность

Публичная версия содержит только исходный код и технические файлы.
Аккаунты, пароли, cookies, данные профилей, личные переписки, `.env`, документы и журналы не публикуются.

## Android edition — OllamaHybrid

В репозиторий добавлены Android-спецификация и начальный Bridge-каркас: [android/OllamaHybrid](android/OllamaHybrid/README.md). Настольная Python-версия выше сохранена без изменений. Полная синхронизация всех Android-исходников в этот каталог ещё не завершена.

- Единая мастер-спецификация: [PROJECT_MASTER_SPEC_RU.md](android/OllamaHybrid/docs/PROJECT_MASTER_SPEC_RU.md)
- Архитектура расширенного Android Bridge / Root Mode: [ANDROID_BRIDGE_ARCHITECTURE_RU.md](android/OllamaHybrid/docs/ANDROID_BRIDGE_ARCHITECTURE_RU.md)
- План проверок: [ANDROID_BRIDGE_TEST_PLAN_RU.md](android/OllamaHybrid/docs/ANDROID_BRIDGE_TEST_PLAN_RU.md)

Текущая версия Android scaffold: 0.5.0. Ветка содержит архитектурные документы, начальные Kotlin-контракты Bridge и Root UID probe. Полная интеграция Shizuku/Root, локальный llama.cpp runtime и выпуск APK ещё требуют реализации и проверки на устройстве. APK публикуется в GitHub Releases только после успешной сборки и тестирования.
