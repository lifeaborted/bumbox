# Custom Discs · Bukkit/Spigot

Эти инструкции относятся к `bukkit-plugin/`. Здесь отдельный Gradle-проект для Spigot 1.21.1 и Java 21. Клиентские модели, экраны и звук лежат в Fabric-моде. См. [корневой AGENTS.md](../AGENTS.md).

## Где искать

Код плагина в `src/main/java/com/customdiscs/bukkit/`.

| Задача | Точка входа |
|---|---|
| Запуск и регистрация плагина | `CustomDiscsPlugin.java`, `src/main/resources/plugin.yml` |
| Крафты, метки и компактные предметы | `DeviceItems.java` |
| Установка, разрушение, слоты, управление и перенос источника бумбокса | `Devices.java` |
| Серверное воспроизведение и приём файлов | `DiscPlayback.java`, `RecordingStore.java` |
| Ручная радиотрансляция | `RadioRelay.java`. Право OP для `/customdiscsradio play/stop` проверяется на сервере |
| Модели в мире и состояние OLED | `WorldModels.java`. На клиенте см. `BukkitStationDisplayMixin` и `RecordPlayerRenderer` |

- Spigot хранит устройства, диски и состояние плеера в PDC ванильных предметов и блоков. Клиент рисует модели и панели. Создание предметов, валидация слотов и управление воспроизведением остаются на сервере.
- При правках сетевого формата сверяй клиент и сервер. Каналы `bukkit_panel_v1`, `bukkit_display_v2` и `bukkit_record_v1` используют пространство имён `customdiscs`. У проигрывателя четыре секции 2×2×1, но выпадает один компактный предмет. Бумбокс сохраняет тот же аудиопоток при переносе между рукой, блоком и выброшенным предметом.
- Запись пластинок принимает локальные MP3, AAC и M4A. Вкладки сервисов в панели Spigot показывают избранное и открывают страницы треков в браузере.

## Сборка и передача

Из корня с Java 21: `java -classpath gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain -p bukkit-plugin build`. Для офлайн-сборки с локальным кэшем добавь `--offline --no-daemon` и свойство `-PlocalSpigotApi=<путь к JAR Spigot API>`. На тестовой машине API находится в `C:/Users/akova/OneDrive/Desktop/SpigotTest/bundler/libraries/spigot-api-1.21.1-R0.1-SNAPSHOT.jar`.

- После успешной сборки копируй `bukkit-plugin/build/libs/customdiscs-bukkit-1.6.0.jar` с заменой в `C:/Users/akova/OneDrive/Desktop/SpigotTest/plugins/`. Если изменился и клиент, собери и обнови его отдельно по корневому AGENTS.md.
- Пользователь сам запускает `SpigotTest` и проверяет игру. При необходимости серверную проверку можно провести на отдельном экземпляре в `.toolchain/bukkit-plugin-smoke/`, если он доступен.
