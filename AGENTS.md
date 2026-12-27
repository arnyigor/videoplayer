# AGENTS.md — Anwap Movies (Android)

## Проект

- Репозиторий приложения: `G:\Android\AndroidStudioProjects\anwapvideoplayer`
- Remote: `https://github.com/arnyigor/videoplayer`
- Один Android-модуль `app`: Kotlin, Room, Paging 3, ExoPlayer/Media3, Koin.
- Минимальная версия: Android 7.0+ (`minSdk 24`, API 24).

## Связанный парсер каталога

Каталог для приложения готовит отдельный проект-парсер (не модуль этого репозитория):

- Путь: `G:\Android\OpenideProjects\MobileCinemaHelper`
- От этого репозитория: `../../OpenideProjects/MobileCinemaHelper`
- Remote: `https://github.com/arnyigor/MobileCinemaHelper`
- Локальная SQLite-база парсера: `%LOCALAPPDATA%\MobileCinemaHelper\catalog\anwapDB.db`
- Публикация: `scripts\publish-catalog.ps1 -Phase both` (`scan` + `publish`)

## Как проекты связаны

1. `MobileCinemaHelper` парсит Anwap, обновляет локальную SQLite и публикует в GitHub Release
   публичного репозитория `arnyigor/videoplayer` с тегом **`Data`**:
   - `data.zip` — полный каталог фильмов и сериалов;
   - `data_0.zip` — частичный каталог за 182 дня;
   - `update.txt` — версия каталога `yyyy.MM.dd HH:mm` МСК;
   - `link.txt` / `base_link.txt` — базовый адрес сайта.
2. Android-приложение не парсит весь каталог заново: оно скачивает эти ассеты через
   `BuildConfig.UPDATE_LINK`, `DATA_LINK`, `DATA_0_LINK`, `BASE_LINK_FILE` и импортирует
   их в Room (`DataUpdateInteractorImpl`, `UpdateRepositoryImpl`, `UpdateService`).
3. Обновление отдельной открытой карточки (включая сериал) выполняет `UpdateService`
   через Jsoup по уже определённому `baseUrl`; прогресс сериала передаётся этапами
   `Сезон X из N • серия Y из M` и процентом в уведомление и экран деталей.
4. При изменении схемы сайта исправлять нужно **оба** проекта: парсер — чтобы
   публиковать корректный `Data`, приложение — чтобы резолвить зеркало и разбирать карточки.

## Особенности текущего сайта (декабрь 2026)

- Стабильная точка входа: `https://my.anwap.love/`.
- С desktop User-Agent портал отдаёт якорь «Фильмы» на `https://mm.anwap.media/`.
  Мобильный User-Agent уводит на `tv.anwap.media`, который из РФ недоступен.
- Каталог фильмов отдаётся **с корня** `https://mm.anwap.media/`, а не с `/films/`.
  Старый путь `/films/` редиректит через `anwap.video` на `tv.anwap.media` — его
  нельзя использовать для проверки живости зеркала.
- Проверка зеркала в приложении: `UpdateRepositoryImpl.isMirrorAlive()` → корень + наличие
  карточек `div.my_razdel.film` / `.film > a`.
- В мобильном браузере сайт может уходить в цикл `mm.anwap.media` ↔ `tv.anwap.media`:
  для мобильного UA `mm` редиректит на `tv`, а `tv` с зарубежного IP — обратно на `mm`.
  Рабочий обход для пользователя — «Версия для ПК» в браузере (desktop UA) или приложение.
- Не возвращать проверку по `/films/` и не менять desktop UA на мобильный в Jsoup-запросах
  к `mm.anwap.media`.
- В плейлистах сериалов встречаются дубликаты одной серии для разных озвучек и перевод
  хранится только на странице эпизода `/serials/down/{id}`, а не в JSON плейлиста.
  Номер серии берётся из `title` плейлиста (`SerialPlaylistEntries.kt`), а не из индекса массива.

## Проверки

```powershell
# unit-тесты приложения (сейчас 430)
gradlew.bat testDebugUnitTest --no-daemon --console=plain

# debug-сборка
gradlew.bat assembleDebug --no-daemon --console=plain
```

Релиз: поднять `version.properties`, обновить `docs/RELEASE_X.Y.Z.md` и GitHub Release,
запушить тег `vX.Y.Z`; workflow `.github/workflows/build.yml` собирает подписанные APK/AAB.
