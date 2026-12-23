<p align="center"><img src="docs/icon.svg" width="120" alt="YoloStream"></p>

<h1 align="center">YoloStream</h1>

<p align="center">Stremio, который сам находит лучший источник.<br>Ядро Stremio, свой интерфейс, ничего лишнего наружу</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android: 8+">
  <a href="https://github.com/Stremio/stremio-core-kotlin"><img src="https://img.shields.io/badge/%D0%BE%D1%81%D0%BD%D0%BE%D0%B2%D0%B0-Stremio-6750A4?style=for-the-badge" alt="основа: Stremio"></a>
</p>

<p align="center"><a href="https://yolo.pyfold.org"><b>Скачать APK</b></a></p>

<p align="center">
  <img src="docs/screens/home.webp" width="24%" alt="Главная">
  <img src="docs/screens/find.webp" width="24%" alt="Поиск">
  <img src="docs/screens/title.webp" width="24%" alt="Фильм">
  <img src="docs/screens/sources.webp" width="24%" alt="Источники">
</p>

## Возможности

- **«Смотреть»** сам берёт лучший источник по качеству, размеру и языку, а если тот молчит, пробует следующий
- **«Что посмотреть»:** подбор по времени и жанру, считается на телефоне
- **Приватность:** инкогнито, замок, скрытие экрана, работа без аккаунта
- **Сеть:** шифрованный DNS, прокси, журнал всех адресов с запретом любого из них
- **Плеер:** жесты, субтитры со сдвигом, таймер сна, картинка в картинке
- **Оформление:** цвет, скругление, плотность, размер постеров, порядок и видимость полок
- **Lampac NextGen:** можно подключить [свой сервер](https://github.com/lampac-nextgen/lampac) в настройках, встроенного адреса нет

## Чего не делает

Дополнение видит IP и то, что у него спрашивают. В торренте IP видят остальные участники, поэтому торренты выключены, пока их не разрешить. С аккаунтом Stremio библиотека и список дополнений хранятся на его серверах.

## Как устроен

| Папка | Что внутри |
|---|---|
| `vendor/stremio-core/` | ядро на Rust из [stremio-core](https://github.com/Stremio/stremio-core) `9a827fdd`; аналитика и отправка перемоток вырезаны |
| `stremio-core-kotlin/`, `stremio-core-protobuf/` | мост к Android из [stremio-core-kotlin](https://github.com/Stremio/stremio-core-kotlin) `2a8083f` |
| `engine/` | сообщения ядра в Java и доступ к нему |
| `design/` | палитра, пружины, компоненты |
| `app/` | экраны, плеер, сеть, торренты |

## Сборка

```bash
tools/core.sh
./gradlew :app:assembleDebug
```

## Лицензия

Код Stremio распространяется по лицензии MIT, тексты лежат в его папках. Это неофициальный форк, с компанией Stremio он не связан.
