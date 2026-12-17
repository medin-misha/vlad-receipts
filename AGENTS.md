# Чеки

Сканер чеков для Android 10+. Kotlin, Jetpack Compose, CameraX и локальный Google ML Kit. Интерфейс на английском, документация на русском. Тексты Android находятся в `app/src/main/res/values/strings.xml`.

## Коммиты

После реализации и проверки каждой новой функции делай отдельный коммит. Включай в него только изменения, относящиеся к этой функции.

## Где искать код

Исходники находятся в `app/src/main/java/dev/vlad/receipts/`.

- `ReceiptsModel.kt` управляет экранами, съёмкой и сохранением. Камера и анализ кадров находятся в `Camera.kt` и `ReceiptAnalyzer.kt`.
- `ReceiptStore.kt` сохраняет один чек в один PDF в `Download/Receipts/` и читает старые PDF из `Download/Чеки/`. `SeriesStore.kt` хранит состав и порядок серий в SQLite. При пересъёмке сохраняй UUID чека и его позицию.
- `ReceiptViewer.kt` отвечает за просмотр и свайпы. Поворот при просмотре не меняет PDF.

## Как проверить изменения

- Из корня проекта запусти `./build-apk.sh testDebugUnitTest lintDebug` с JDK 17 и Android SDK 35. APK появится в `app/build/outputs/apk/debug/app-debug.apk`.
- `./preview.sh` открывает JVM-просмотрщик обрезки и выравнивания. Общие алгоритмы должны собираться без Android SDK. Камеру, OCR и PDF проверяй на устройстве или эмуляторе.

Отправка в CRM пока не реализована. Вопросы по интеграции собраны в `details/crm-integration-prompt.md`. Используй вымышленные чеки для примеров. Не добавляй в Git реальные чеки, секреты и ключи подписи.
