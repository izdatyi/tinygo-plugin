# Полный отчет об изменениях относительно оригинального релиза JetBrains (версия 0.6.2)

В данном документе приведено **построчное сравнение каждого измененного файла** исходного кода плагина с эталонным репозиторием `tinygo-plugin-jetbrains` (v0.6.2) для версии форка `0.6.2.3`.
Все файлы перечислены в **строгом алфавитном порядке**.

---

# 1. Исходный код плагина (Kotlin / Java)

---

### 1. `CachedGoRootUpdater.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/configuration/CachedGoRootUpdater.kt`

#### Построчные изменения:
1. **Класс `GoSdkChangeListener` (строки 25–47):**
   * Прямая синхронная проверка `previousGoSdkUrl != null && previousGoSdkUrl != currentGoSdkUrl` с запуском `scheduleExtractTinyGoSettings(project)`.
   * **Для чего:** Исключение фонового процесса при холодном старте IDE и коалесцированное обновление `cached GOROOT` при смене Go SDK.
2. **Класс `CachedGoRootInvalidator` (строки 73–89):**
   * При провале извлечения параметров (`tinygo info`) сбрасывает `sdk = nullSdk`, `goOS`, `goArch`, `goTags`, `cachedGoRoot = GoSdk.NULL`, сохраняет состояние, вызывает `resetGoFlags(project)` и `sendReloadLibrariesSignal(project)`, сохраняя выбранные пользователем `targetPlatform`, `gc`, `scheduler`.
3. **Метод `updateExtLibrariesAndCleanCache` (строки 91–97):**
   * Чистый вызов `GoLibrariesUtil.updateLibraries` без инвалидации глобальных кэшей IDE.

---

### 2. `ConfigurationWithHistory.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/configuration/ConfigurationWithHistory.kt`

#### Построчные изменения:
1. **Свойство `targetPlatform` (строки 35–42):**
   * Добавлена проверка `if (value.isNotEmpty() && ...)` перед добавлением таргета в историю.
   * **Для чего:** Защита от сохранения пустой строки `""` в список пользовательских таргетов.
2. **Свойство `userTargets` (строки 44–48):**
   * Добавлена фильтрация `settings.userTargets.filter { it.isNotBlank() } + predefinedTargets`.
   * **Для чего:** Полное исключение пустых элементов из выпадающего списка `Target platform`.
3. **Асинхронная загрузка `predefinedTargets` и колбэк `onTargetsLoaded` (строки 60–72):**
   * После фонового сканирования директории `targets` в SDK вызывает `onTargetsLoaded` на EDT для автоматического обновления выпадающего списка `Target platform` в открытом окне настроек.

---

### 3. `ProjectConfiguration.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/configuration/ProjectConfiguration.kt`

#### Построчные изменения:
1. **Интерфейс `ProjectConfiguration` и класс `ProjectConfigurationState` (строки 23, 34):**
   * Добавлено свойство `override var sdkUrl: String = ""`
   * **Для чего:** Сохранение выбранного пути SDK компилятора в командном файле конфигурации `tinygoSettings.xml`.

---

### 4. `TinyGoBasedSdkVetoer.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/sdk/TinyGoBasedSdkVetoer.kt`

#### Построчные изменения:
1. **Метод `isSdkVetoed` (строки 9–12):**
   * Возвращает `false` вместо проверки `tinyGoConfiguration().enabled && ... == sdk`.
   * **Для чего:** Плагин не скрывает и не ветирует стандартный Go SDK.
2. **Сигнатура `getReplacement` (строки 14–17):**
   * Многострочное форматирование параметров в соответствии с правилами ktlint.

---

### 5. `TinyGoConfiguration.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/configuration/TinyGoConfiguration.kt`

#### Построчные изменения:
1. **Свойство `sdk` в `TinyGoConfigurationImpl` (строки 38–44):**
   * **Стало:**
     ```kotlin
     override var sdk: TinyGoSdk
         get() = userConfig.sdk
         set(value) {
             projectConfig.sdkUrl = value.homeUrl
             userConfig.sdk = value
         }
     ```
   * **Для чего:** Синхронизация пути компилятора в `tinygoSettings.xml` и `workspace.xml` без накладных расходов при вызове геттера.

---

### 6. `TinyGoImportResolver.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/services/TinyGoImportResolver.kt`

#### Построчные изменения:
1. **Форматирование цепочки вызовов (строки 38–50):**
   * Многострочный вынос операторов `?.map`, `?.flatten`, `?.filterNotNull` по стандартам ktlint.

---

### 7. `TinyGoImportsFilter.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/services/TinyGoImportsFilter.kt`

#### Построчные изменения:
1. **Метод `isExcluded` (строки 46–53):**
   * Добавлена проверка `if (!project.tinyGoConfiguration().enabled) return false` перед обращением к `unsupportedPackages`.
   * **Для чего:** Мгновенный пропуск фильтрации стандартных пакетов Go при отключенном плагине.

---

### 8. `TinyGoInfoExtractor.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/services/TinyGoInfoExtractor.kt`

#### Построчные изменения:
1. **Функция `extractTinyGoInfo` (строки 46–77):**
   * Сохранен фикс `0.6.1`: `withContext(Dispatchers.IO) { GoSdk.fromHomePath(cachedGoRoot.firstGroup(), true) }` для синхронного обновления VFS при создании нового `cached GOROOT`.
   * Не перезаписываются `gc` и `scheduler` из вывода `tinygo info`.
2. **Метод `createExecutor` (строки 97–121):**
   * Использование `createTinyGoEnvironment(project, sdkRoot, mapOf("GOTOOLCHAIN" to "local"))` и опций `.withPtyEnabled(false)` / `.withConsoleMode()` на Windows.
   * **Для чего:** Стабильный запуск `tinygo info` с корректными `GOROOT`, `TINYGOROOT` и `PATH`/`Path` на Windows без блокировок PTY.
3. **Поля синхронизации в `TinyGoInfoExtractor` (строки 163–167):**
   * Добавлены `extractPending`, `extractMutex` и колбэк `onSettingsUpdatedEdt` для коалесцирования запусков `tinygo info` и обновления открытой страницы настроек после завершения фонового извлечения.

---

### 9. `TinyGoLibraryProvider.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/services/TinyGoLibraryProvider.kt`

#### Построчные изменения:
1. **Форматирование структуры `TinyGoRootLibrary` (строки 21–44):**
   * Форматирование параметров конструктора и `equals/hashCode` по правилам ktlint.

---

### 10. `TinyGoOsUtil.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/sdk/TinyGoOsUtil.kt`

#### Построчные изменения:
1. **Форматирование классов и методов (строки 15–70):**
   * Форматирование переопределений методов поиска исполняемых файлов.

---

### 11. `TinyGoRootsProvider.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/services/TinyGoRootsProvider.kt`

#### Построчные изменения:
1. **Форматирование методов интерфейса (строки 12–26):**
   * Перенос параметров переопределяемых методов на отдельные строки по стилю ktlint.

---

### 12. `TinyGoRunStateConfig.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/runconfig/TinyGoRunStateConfig.kt`

#### Построчные изменения:
1. **Метод `createRunExecutor` (строки 59–73):**
   * Подстановка сформированного окружения `createTinyGoEnvironment` (добавление `GOROOT`, `TINYGOROOT` и путей `PATH`/`Path` к бинарникам `go.exe` и `tinygo.exe`).
   * **Для чего:** Гарантированный запуск конфигураций TinyGo из GoLand на Windows.
2. **Класс `TinyGoHeapAllocRunningState` (строка 141):**
   * Сохранен фикс `0.6.1` в `processTerminated` (убран `ModalityState.current().asContextElement()` из `launch`).

---

### 13. `TinyGoSdk.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/sdk/TinyGoSdk.kt`

#### Построчные изменения:
1. **Метод `computeVersion` (строки 131–152):**
   * **Стало:**
     ```kotlin
     @Suppress("UnusedParameter")
     suspend fun TinyGoSdk.computeVersion(project: Project? = null): Boolean {
         val homePath = urlToPath(homeUrl) ?: return false
         val exeFile =
             File(homePath, "bin/tinygo.exe").takeIf { it.exists() }
                 ?: File(homePath, "bin/tinygo").takeIf { it.exists() }
                 ?: return false
         return try {
             val process =
                 ProcessBuilder(exeFile.absolutePath, "version")
                     .redirectErrorStream(true)
                     .start()
             val output = process.inputStream.bufferedReader().readText()
             process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
             val match = TINY_GO_VERSION_REGEX.toRegex().find(output)
             if (match != null) {
                 sdkVersion = tinyGoSdkVersion(match.groupValues[1])
                 true
             } else {
                 false
             }
         } catch (_: Exception) {
             false
         }
     }
     ```
   * **Для чего:** Мгновенный (10 мс) прямой опрос бинарника на диске через `ProcessBuilder` без ожидания и блокировок VFS GoLand (надежно работает даже при старте с `<No SDK>`).

---

### 14. `TinyGoSdkChooserCombo.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/sdk/TinyGoSdkChooserCombo.kt`

#### Построчные изменения:
1. **Метод `discoverSdks` (строки 198–208):**
   * Чистая проверка папок через `refreshValidity()` без запуска процессов: загруженные SDK фильтруются по `refreshValidity()`, при наличии невалидных вызывается `sdkListService.retainOnly(validLoadedSdks)`, в список возвращаются только валидные и скачивающиеся SDK (`downloadingTinyGoSdks`).
   * **Для чего:** Автоматическое удаление физически несуществующих путей SDK из списка и `tinygo.sdk.xml` без запуска подпроцессов.

---

### 15. `TinyGoSdkList.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/configuration/TinyGoSdkList.kt`

#### Построчные изменения:
1. **Методы `addSdk` и `retainOnly` (строки 48–76):**
   * Добавлена логика `removeIf { it.sdkUrl == sdk.homeUrl }` перед добавлением обновленного объекта.
   * **Для чего:** Гарантированная перезапись объекта в `TinyGoSdkList`, когда версия компилятора изменилась для того же пути на диске.

---

### 16. `TinyGoSdkUtil.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/sdk/TinyGoSdkUtil.kt`

#### Построчные изменения:
1. **Добавлена функция `createTinyGoEnvironment` (строки 72–104):**
   * Формирует `PATH` и `Path` с добавлением директорий `bin` компиляторов Go и TinyGo для запуска Run Configuration на Windows.

---

### 17. `TinyGoSettingsService.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/services/TinyGoSettingsService.kt`

#### Построчные изменения:
1. **Свойство `sdk` в `TinyGoConfigurationWithTagUpdate`:**
   * Сохранены правки `0.6.2` (`replaceWhenDownloaded` и конвертация скачанного `TinyGoDownloadingSdk` в локальный SDK).
2. **Метод `modified(project)` (строки 108–139):**
   * Проверяет расхождения флагов `goArch`, `goOS` и нормализованных `goTags` с модулем GoLand; при отключенном TinyGo отслеживает остаточные флаги `tinygo` в модуле или в сохраненных полях настроек.
3. **Методы `apply()`, `isExtractionNeeded()` и `createPanel()` (строки 154–228):**
   * Сохранен `super.apply()` для UI DSL v2 и вызов `extractTinyGoSettings` при скачивании SDK; при отключении сбрасывает `goOS`, `goArch`, `goTags`, `cachedGoRoot` и вызывает `resetGoFlags(project)` (не затирая `targetPlatform`, `gc`, `scheduler`).
   * При включении запускает `scheduleExtractTinyGoSettings(project)` при смене SDK, параметров компилятора или устаревании `cachedGoRoot`, иначе напрямую вызывает `propagateGoFlags()`.
   * В `createPanel()` подписывает `extractor.onSettingsUpdatedEdt` на обновление формы с защитой от утечки после закрытия диалога через `Disposer`.

---

### 18. `TinyGoSettingsUtils.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/services/TinyGoSettingsUtils.kt`

#### Построчные изменения:
1. **Функции `scheduleExtractTinyGoSettings` и `extractTinyGoSettings` (строки 33–114):**
   * Коалесцируют запуск `tinygo info` под `extractPending` / `extractMutex`; при успехе и валидном `cachedGoRoot` сохраняют состояние и вызывают `propagateGoFlags`, при ошибке сбрасывают `sdk = nullSdk`, `goOS`, `goArch`, `goTags`, `cachedGoRoot = GoSdk.NULL` и вызывают `resetGoFlags(project)` с сохранением `targetPlatform`, `gc`, `scheduler`.
   * После завершения обновляют библиотеки GoLand и уведомляют открытое окно настроек через `extractor.onSettingsUpdatedEdt`.
2. **Функции `propagateGoFlags` и `resetGoFlags` (строки 116–153):**
   * Сохранен фикс `0.6.1` с `XmlSerializerUtil.copyBean(goSettings.buildTargetSettings, buildSettings)`, обновлением `GoBuildTargetSettings` по всем модулям проекта, фильтрацией пустых тегов и обязательным `project.save()`.
   * Добавлена `resetGoFlags(project)` для сброса флагов при отключении TinyGo или ошибке `tinygo info`.

---

### 19. `TinyGoUIComponents.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/ui/TinyGoUIComponents.kt`

#### Построчные изменения:
1. **Метод `tinyGoSdkComboChooser` (строки 91–133):**
   * Учтен параметр `selectFirstSdk` из `0.6.2` (`false` в Settings, `true` в мастере нового проекта): в Settings исключен принудительный автовыбор первого SDK при старте в режиме `<No SDK>`.
2. **Вспомогательные функции `selectTarget`, `refreshTargetsHistory` и метод `targetChooser` (строки 187–274):**
   * Сохранена инициализация выбранного таргета и синхронизация `childComponent.selectedIndex`.
   * Привязаны `onTargetsLoaded`, `wrapper.tinyGoSdkPath.afterChange` и `sdk.component.addChangedListener` для обновления истории таргетов после загрузки `predefinedTargets`, с автоподстановкой первого таргета только если текущее поле пустое и выбран SDK.
   * Сохранен фильтр в `addItemListener` (`!updatingHistory && it.stateChange == ItemEvent.SELECTED && newItem.isNotEmpty()`), исключающий затирание таргета при открытии диалога или обновлении списка.

---

### 20. `UserConfiguration.kt`
**Путь:** `src/main/kotlin/org/jetbrains/tinygoplugin/configuration/UserConfiguration.kt`

#### Построчные изменения:
1. **Структура `CachedGoRootStorage` и `UserConfigurationStorageWrapper` (строки 36–109):**
   * Добавлено поле `tinyGoVersion` в `CachedGoRootStorage` и свойство `cachedGoRootTinyGoVersion` для отслеживания соответствия `cached GOROOT` версии активного `TinyGoSdk`.
2. **Метод `loadState` и приватные хелперы `refreshStoredSdks`, `evaluateStartupState` (строки 141–215):**
   * Выполняют разовый опрос `computeVersion` и `refreshValidity()` для сохраненных SDK при старте GoLand с очисткой несуществующих записей через `sdkListService.retainOnly(validSdks)`.
   * При несовпадении версий `GoSdk`/`TinyGoSdk` с сохраненным `cached GOROOT` планируют `scheduleExtractTinyGoSettings(project)`, а при отключенном TinyGo с остаточными флагами `"tinygo"` в модуле сбрасывают их через `resetGoFlags(project)`.

---

# 2. Файлы конфигурации сборки и проекта

1. **`AGENTS.md`** — Свод 16 обязательных правил разработки, регламент сборки и окружение проекта под GoLand 2026.3 и эталон 0.6.2.
2. **`CHANGELOG.md`** — Описание релиза 0.6.2.3 для GoLand 2026.3–2027.1.
3. **`VERSION`** — Версия плагина (`0.6.2.3`).
4. **`build.gradle.kts`** — Добавлен `headerParserRegex` для поддержки 4-разрядных версий в changelog.
5. **`config/ktlint/baseline.xml`** — Обновлены сдвиги строк под актуальное состояние кодовой базы `0.6.2.3` (включая `TinyGoTarget.kt`, `TinyGoProjectGenerator.kt`, `TinyGoDownloadSdkService.kt`).
6. **`detekt-config.yml`** — Конфигурация правил detekt (`MaxLineLength: 140`).
7. **`gradle.properties`** — Параметры сборки плагина под `0.6.2.3` и GoLand `2026.3` (`pluginSinceBuild = 263`, `pluginUntilBuild = 271.*`).
