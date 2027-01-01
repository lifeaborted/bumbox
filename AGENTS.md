# Custom Discs · Fabric

- Рабочая версия — Minecraft 1.21.1, Fabric Loom, Mojang mappings, Java 21. Версия 26.3 — отдельный порт. Его локальные исходники лежат в `.idea/customdiscs-26.3-sources.zip`, если архив доступен. Текущие правки делай для 1.21.1, пока пользователь не попросит перенести их в порт.
- Для серверной части Spigot см. [bukkit-plugin/AGENTS.md](bukkit-plugin/AGENTS.md). Сборки Fabric и Spigot независимы.

## Где искать

Код мода в `src/main/java/com/customdiscs/`.

| Задача | Точка входа |
|---|---|
| Регистрация предметов, блоков, меню и клиента | `CustomDiscsMod.java`, `CustomDiscsClient.java` |
| Панели и слоты | `ui/BoomboxScreen.java`, `ui/RecordPlayerScreen.java`, `ui/DiscRecorderScreen.java` и соответствующие `*Menu.java` в `menu/` и `block/` |
| Бумбокс в руке и в мире | `item/BoomboxItem.java`, `block/BoomboxBlock*.java`, `mixin/ItemInHand*Mixin.java`, `mixin/PlayerModelMixin.java` |
| Звук и дисплей | `audio/ClientBoomboxController.java`, `audio/LiveAudioClientManager.java`, `block/RecordPlayerBlockEntity.java`, `ui/RecordPlayerRenderer.java` |
| Сеть и клиент Spigot | `network/DiscNetworking.java`, `ui/BukkitDeviceUi.java`, `ui/BukkitWorldModels.java`, `item/BukkitMedia.java`, `audio/BukkitRecordingClient.java`, `mixin/Bukkit*Mixin.java` |
| Модели, переводы, крафты | `src/main/resources/assets/customdiscs/`, `src/main/resources/data/customdiscs/recipe/`. Исходник бумбокса в `tools/models/boombox.bbmodel` |

На Spigot оригинальные экраны работают поверх ванильного контейнера из 27 слотов. Два специальных слота и действия переводит `BukkitDeviceUi`. При изменении синхронизации, моделей или крафтов проверь обе стороны.

## Сборка и передача

Из корня с Java 21: `java -classpath gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain build`. На Linux и macOS можно использовать `bash ./gradlew build`. Задача запускает тесты из `src/test/` и `verifyJar`.

- В локальной среде доступны JDK в `.toolchain/jdk-21*` и кэш в `.toolchain/gradle-user-home`. Для сборки с этим кэшем укажи `JAVA_HOME` и `GRADLE_USER_HOME`, используй `--offline --no-daemon`.
- После успешной сборки мода копируй `build/libs/customdiscs-1.6.0.jar` с заменой в `dist/` и `C:/Users/akova/AppData/Roaming/.minecraft/versions/boombox1.21.1/mods/`. Для записи вне рабочей папки используй штатное разрешение среды. Ручную проверку в игре ведёт пользователь.
- Для поиска по проекту начинай с `src/` и файлов Gradle. Локальные кэши, логи, архивы, миры и файлы авторизации открывай только при конкретной необходимости. Токены и cookies в отчёты и коммиты не включай.
