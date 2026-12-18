# Выпуск NEXUS для Android

Ключ подписи установленного приложения хранится у владельца. Он не передаётся в GitHub Actions. Сохраните резервную копию ключа отдельно от репозитория. При смене подписи Android не установит обновление поверх старого приложения.

1. Увеличьте версию и числовой код в `app/build.gradle.kts`. Отправьте изменения в основную ветку.
2. Запустите NEXUS Android Release через Actions. После тестов скачайте архив NEXUS-unsigned для нужного коммита и извлеките `app-release-unsigned.apk`.
3. Подпишите APK локально прежним ключом. Проверьте пакет, версию и сертификат. Команды для Android SDK Build Tools и GitHub CLI приведены ниже.
4. Создайте черновик с тегом `nexus-vX.Y.Z`, укажите точный коммит сборки и приложите единственный APK с именем `NEXUS-Android.apk`. Сверьте SHA-256 перед публикацией. Отметьте релиз как Latest, чтобы ссылка на главной странице указывала на него. Для десктопных релизов отключайте Latest.

```powershell
apksigner sign --ks $env:NEXUS_SIGNING_STORE_FILE --out NEXUS-Android.apk app-release-unsigned.apk
apksigner verify --print-certs NEXUS-Android.apk
zipalign -c -P 16 4 NEXUS-Android.apk
aapt dump badging NEXUS-Android.apk
Get-FileHash NEXUS-Android.apk -Algorithm SHA256
gh release create $tag NEXUS-Android.apk --target $commit --draft --title "NEXUS Android $version" --notes-file notes.md
gh release view $tag --json assets
gh release edit $tag --draft=false --latest
```

Задайте переменные tag, commit и version по результатам сборки. Центр обновлений выбирает старшую опубликованную версию NEXUS с APK и SHA-256 среди последних 100 релизов. Он пропускает черновики, предварительные сборки и релизы для ПК.
