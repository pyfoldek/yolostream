# YoloStream

Неофициальный форк Stremio для Android: ядро Stremio, свой интерфейс в духе Material You, ничего лишнего наружу.
С компанией Stremio не связан.

- `vendor/stremio-core/`: ядро на Rust из [Stremio/stremio-core](https://github.com/Stremio/stremio-core) `9a827fdd`, MIT. Вырезаны аналитика и отправка перемоток.
- `stremio-core-kotlin/`, `stremio-core-protobuf/`: мост к Android из [Stremio/stremio-core-kotlin](https://github.com/Stremio/stremio-core-kotlin) `2a8083f`, MIT. Запросы ядра идут через Kotlin.
- `engine/`: сообщения ядра в Java и дверь к нему.
- `design/`: палитра, пружины, компоненты.
- `app/`: экраны, плеер, сеть, торренты.

## Что умеет

- «Смотреть» сам берёт лучший источник по качеству, размеру и языку, а если тот молчит, пробует следующий.
- «Что посмотреть»: подбор по времени и жанру, считается на телефоне.
- Инкогнито, замок, скрытие экрана, работа без аккаунта.
- Шифрованный DNS, прокси, журнал всех адресов с запретом любого из них.
- Плеер с жестами, субтитрами со сдвигом, таймером сна и картинкой в картинке.
- Цвет, скругление, плотность, размер постеров, порядок и видимость полок.

## Чего не делает

Дополнение видит IP и то, что у него спрашивают. В торренте IP видят остальные участники, поэтому торренты выключены, пока их не разрешить.
С аккаунтом Stremio библиотека и список дополнений хранятся на его серверах.

## Сборка

GitHub Actions, `.github/workflows/build.yml`. Локально: `tools/core.sh`, затем `./gradlew :app:assembleDebug`.
Снимки экранов рисует `ScreensTest` в `app/build/screens`. `tools/walk.py` проходит приложение на эмуляторе.

## Lampac NextGen

The app can also ask a [Lampac NextGen](https://github.com/lampac-nextgen/lampac) server of your own (Settings, Lampac NextGen). There is no server built in. `Lampac.kt` speaks its JSON API (`lite/events`, `lifeevents`, `lite/{source}?rjson=true`); sources that need RCH are skipped.
