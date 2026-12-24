# Custom Discs 1.6.0

Мод для Minecraft **1.21.1 / Fabric / Java 21**: запись пластинок из ссылок и
аккаунтов VK/Яндекс, воспроизведение через ванильные проигрыватели и новый
портативный **бумбокс с 10-полосным эквалайзером**.

## Что добавлено в 1.6.0

- Отдельный предмет `customdiscs:boombox` («Бумбокс»): ПКМ по воздуху или по
  блоку открывает собственный экран.
- В бумбокс вставляется одна записанная пластинка. После закрытия экрана музыка
  продолжает играть, пока бумбокс лежит в инвентаре; если предмет выбросить,
  музыка останавливается.
- Кнопки «Играть / Пауза / Продолжить» и «Стоп», отдельная громкость 0–100 %.
- 10 вертикальных ползунков эквалайзера: 31, 62, 125, 250, 500 Гц и
  1, 2, 4, 8, 16 кГц; диапазон ±12 дБ, шаг 1 дБ. Полосу можно менять мышью или
  колесом мыши.
- 9 пресетов из VKzaebal: Flat, Bass Boost, Bass Reducer, Treble Boost,
  Vocal Boost, Rock, Pop, Electronic, Classical. Ручная правка создаёт `Custom`.
- Настройки EQ и громкости сохраняются в `config/customdiscs/boombox.json`
  (клиентские, как в VKzaebal). Пластинка хранится в компоненте предмета.
- Крафт: `IRI / NJN / IRI`, где `I` — железный слиток, `R` — редстоун,
  `N` — нотный блок, `J` — музыкальный автомат.
- Бумбокс — объёмная 3D-модель, а не плоский спрайт: корпус, два динамика с
  конусами и пыльниками, кассетный отсек, кнопки, ползунки, ручка и антенна
  строятся кодом. Когда бумбокс лежит на земле, над корпусом поднимается
  вертикальная панель с обложкой вставленного трека. Если обложки нет (или
  пластинка ещё не вставлена), вместо неё показывается полупрозрачная
  стеклянная вставка в объёмной рамке.

### Логика эквалайзера

Основа перенесена из
[VKzaebal](https://github.com/lifeaborted/VKzaebal)
(`MiniaudioEngine.{h,cpp}` и `EqualizerModalComponent.cpp`):

- 10 полос с частотами 31…16000 Гц, Q = 1.414, ±12 дБ;
- каскад из 10 peaking-биквадов, коэффициенты как у `ma_peak2`/`ma_biquad`;
- обработка во float PCM и транспонированная прямая форма II;
- обработка идёт поверх PCM после декодирования VKRA/ADPCM, без перезаписи
  кэша и без изменения исходной пластинки.

В `TenBandEqualizer` формула перенесена на Java. Исходный поток мода — моно
PCM с родной частотой трека. Если частота трека ниже 32 кГц, полоса 16 кГц
отключается автоматически (выше границы Найквиста). На 44,1/48 кГц работают все
10 полос.

**Область действия:** звук и эквалайзер бумбокса слышит его владелец; трансляция
бумбокса другим игрокам по сети не входит в эту версию. Ванильные пластинки и
проигрыватели работают как раньше.

## Сборка через Makefile

Все действия описаны кодом в репозитории:

| Файл | Назначение |
| --- | --- |
| `Makefile` | единая точка входа: `setup`, `build`, `test`, `check`, `clean`, `run-client` |
| `scripts/bootstrap.sh` | ставит Linux JDK 21 и Gradle 8.8 **только** в `~/.local/share/customdiscs-toolchain` |
| `scripts/build.sh` | копирует исходники в `~/work/customdiscs`, собирает там и экспортирует JAR в `dist/` |
| `scripts/make-wsl.ps1` | запускает тот же Makefile в Ubuntu из Windows PowerShell |
| `build.gradle` | версия 1.6.0, JUnit 5, задача `verifyJar` |

### В WSL / Linux

```bash
cd /mnt/v/danka
make setup       # один раз: JDK 21 и Gradle 8.8 в ~/.local/share/customdiscs-toolchain
make build       # JAR -> dist/customdiscs-1.6.0.jar
make test        # только JUnit-тесты
make check       # тесты + сборка + проверка обязательных файлов внутри JAR
make run-client  # запуск клиента из нативной копии ~/work/customdiscs
make clean       # очистить нативную сборку и dist/
```

### Из Windows PowerShell

```powershell
pwsh -File .\scripts\make-wsl.ps1 check
```

Прямой вызов без обёртки:

```powershell
wsl.exe -d Ubuntu --cd V:\danka -e bash -lc "make check"
```

`bootstrap.sh` идемпотентен: повторный запуск ничего не скачивает. Рабочая копия
и кэш Gradle лежат в WSL (`~/work/customdiscs`,
`~/.local/share/customdiscs-toolchain/gradle-home`), чтобы не тормозить на
`/mnt/v`. Исходники и `dist/` остаются в папке проекта на диске V:.

### Ручная сборка без Makefile

```bash
export JAVA_HOME="$HOME/.local/share/customdiscs-toolchain/jdk21"
export PATH="$JAVA_HOME/bin:$HOME/.local/share/customdiscs-toolchain/gradle-8.8/bin:$PATH"
bash scripts/bootstrap.sh
bash scripts/build.sh check
```

Нужен `curl`, `tar`, `python3` (для распаковки zip) и `make`; JDK и Gradle
скрипт скачивает сам. Для Windows-сборки напрямую нужны JDK 21 и запуск
`gradlew.bat build` из корня; Makefile-путь рассчитан на WSL.

## Использование

1. Скрафтите бумбокс или возьмите его во вкладке «Функциональные блоки».
2. ПКМ бумбоксом — откроется тёмная панель с слотом пластинки слева, громкостью
   и ползунками EQ.
3. Положите записанную пластинку в слот и нажмите «Играть».
4. Настройте полосы мышью/колесом или выберите пресет кнопкой «Пресет».
5. Закройте экран — воспроизведение продолжится, пока бумбокс в инвентаре.

## Проверка

`make check` запускает 12 JUnit-тестов:

- прозрачность Flat (побитовое совпадение);
- усиление/срез на центральных частотах 31, 500 и 1000 Гц;
- независимость стереоканалов и отсутствие влияния на далёкую частоту;
- пропуск полосы выше Найквиста;
- совпадение девяти пресетов с таблицей VKzaebal;
- ограничение ±12 дБ, неизменяемость снимков, Custom при ручной правке;
- сохранение/загрузка/валидация `config/customdiscs/boombox.json`.

Задача `verifyJar` дополнительно проверяет, что в remap-JAR вошли классы
бумбокса и его 3D-рендерера, модель, рецепт и обе локализации.

## Структура исходников

```text
src/main/java/com/customdiscs/
├── item/BoomboxItem.java              # предмет, ПКМ -> меню, тултип
├── menu/BoomboxMenu.java              # слот пластинки + запись в компонент предмета
├── ui/BoomboxScreen.java              # GUI, ползунки EQ, транспорт
├── audio/TenBandEqualizer.java        # перенесённые peak-биквады VKzaebal
├── audio/EqualizerPresets.java        # частоты, Q, 9 пресетов
├── audio/EqualizerState.java          # неизменяемый снимок настроек
├── audio/BoomboxAudioStream.java      # PCM -> EQ -> OpenAL
├── audio/BoomboxSoundInstance.java    # звук, следующий за игроком
├── audio/BoomboxSettings.java         # config/customdiscs/boombox.json
├── audio/ClientBoomboxController.java # play/pause/stop, кэш, сохранение настроек
└── ui/BoomboxRenderer.java            # объёмная модель бумбокса и панель с обложкой
```

Модель бумбокса использует `minecraft:builtin/entity` и рисуется
`BoomboxRenderer` без плоской текстуры предмета. Обложка для верхней панели
читается из аудиокэша трека (hi-res JPEG или 64×64 RGB-футер). Ассеты:
`src/main/resources/assets/customdiscs/{models/item/boombox.json,lang/*.json}`; рецепт:
`src/main/resources/data/customdiscs/recipe/boombox.json`.
# bumbox
