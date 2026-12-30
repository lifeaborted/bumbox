# Исправления авторизации и работы VK API (для переноса в десктопный аудиоплеер C++20 / Qt6)

> Выжимка всех подтверждённых фактов, ошибок и рабочих решений, полученных при отладке мода `customdiscs` (конец декабря 2026). Готово к переносу в `VKAudioPlayer` / `VKzaebal`.

---

## 1. Что сломалось на стороне VK (подтверждённые факты)

1. **Kate Mobile (`client_id = 2685278`) заблокирован VK.**
   - При попытке входа через OAuth выдаёт **`Access denied [15]`**. Использовать Kate больше нельзя — полностью удалить из клиента.
2. **VK Android (`2274003` / `hHbZxrka2uZ6jB1inYsH`) + `grant_type=password` режется антифродом.**
   - На десктопных IP стабильно возвращает:
     `Произведено слишком много попыток входа в этот аккаунт по паролю. Воспользуйтесь другим способом входа или попробуйте через несколько часов.`
   - Это не разовый таймаут — блокировка держится постоянно.
3. **Современный OTP-пайплайн (`ecosystem.*`) работает, но не обходит пароль на аккаунтах с 2FA:**
   - Реальный лог проверки:
     - `auth.validateAccount` → `flow=need_password_and_validation`, `available=[codegen, email, sms, reserve_code]`
     - `ecosystem.sendOtpEmail` → успешно отправляет код
     - `ecosystem.checkOtp` → **код принимается**, НО VK возвращает **`can_skip_password=false`**
   - При `can_skip_password=false` клиент обязан вызывать `grant_type=password`, который сразу упирается в антифрод из п. 2.
4. **Новый QR-флоу VK изменился:**
   - После сканирования QR приложением VK на телефоне вместо кнопки «Одобрить вход» теперь показывается **6-значный код**, который нужно ввести прямо на веб-странице входа VK ID.

---

## 2. Рабочее беспарольное решение: WebView2 (`client_id = 6287487`) + автопродление по cookies

Это единственный способ входа, который **реально прошёл end-to-end без пароля** и позволяет продлевать токен в фоне.

### 2.1. URL авторизации (официальный веб-клиент VK)
```
https://oauth.vk.com/authorize?client_id=6287487&display=page&redirect_uri=https://oauth.vk.com/blank.html&scope=audio,offline&response_type=token&v=5.131
```

### 2.2. Критическая ловушка перехвата редиректа
**Ошибка, которая давала `[5] User authorization failed: invalid access_token (4)`:**  
Промежуточные страницы `id.vk.com` и `login.vk.com` содержат query-параметры `?access_token=...` / `&access_token=...` (это временный токен авторизации VK ID, **не** токен OAuth API!).

**Правило перехвата:**
- Ждать **одновременно**:
  1. путь до `#` содержит `/blank.html` (case-insensitive),
  2. присутствует `#`,
  3. фрагмент **после `#`** содержит `access_token=` (case-insensitive).
- На `NavigationCompleted` для `/blank.html` дополнительно запрашивать `window.location.href` через `ExecuteScript`, потому что некоторые редиректы меняют `#fragment` без повторного `NavigationStarting`.

### 2.3. Сбор долгоживущих cookies (включая `HttpOnly`: `remixsid`, `p`)
После поимки `blank.html#access_token=...` читать cookies через `ICoreWebView2CookieManager::GetCookies` (или эквивалент в Qt WebEngine / WebView2) по **всем 8 origin**:
```
https://vk.com
https://login.vk.com
https://oauth.vk.com
https://id.vk.com
https://vk.ru
https://login.vk.ru
https://oauth.vk.ru
https://id.vk.ru
```
- Дедуплицировать по ключу `domain|path|name`.
- Сохранять поля: `domain`, `path`, `name`, `value`, `secure`.

### 2.4. Две ловушки сериализации (из-за которых ломался токен)
1. **UTF-8 BOM (`\uFEFF`):** сохранение JSON/строки с BOM ломало парсер — на выходе в `access_token` попадал мусор. Всегда писать/читать **строго UTF-8 без BOM** (и на всякий случай срезать ведущий `\uFEFF` при загрузке).
2. **Экранирование `&` в `\u0026`:** стандартный сериализатор JSON (в .NET `System.Text.Json`) экранировал `&` внутри `redirect_url` в `\u0026`, из-за чего regex парсил `access_token` неправильно. Использовать raw UTF-8 без HTML-экранирования (`&` должен оставаться `&`), а при парсинге входящего URL на всякий случай делать `.replace("\\u0026", "&")`.

---

## 3. Нативный C++17 Win32 + WebView2 (без `.NET` и лишних DLL)

При сборке лёгкого хелпера на C++17 с `WebView2LoaderStatic.lib` и `/MT` + `/utf-8` получился бинарник **~243 КБ**, зависящий только от системных `USER32/GDI32/ole32/SHELL32/ADVAPI32/KERNEL32.dll`.

**Две критические COM-ловушки (обе вызывали падение `0xc0000005` в `EmbeddedBrowserWebView.dll`):**
1. **`QueryInterface` в COM-колбэках:** нельзя возвращать `S_OK` + `this` на неизвестные `IID` (например, `IID_IMarshal` или `IID_IAgileObject`). Нужно хранить точный `IID_ICoreWebView2*` и возвращать `E_NOINTERFACE` для всего, кроме `IID_IUnknown` и целевого `IID`.
2. **Закрытие окна внутри COM-колбэка:** вызов `DestroyWindow(hwnd)` / `controller->Close()` синхронно внутри `GetCookies` / `NavigationCompleted` убивает WebView2 прямо во время работы `EmbeddedBrowserWebView.dll`. Закрывать окно **только асинхронно** через `PostMessageW(hwnd, WM_APP + 1, 0, 0)`.

---

## 4. Фоновое автопродление токена по сохранённым cookies (3 уровня)

Перед запросами **зеркалировать cookies** между `.vk.com` и `.vk.ru` (из-за кросс-доменных редиректов VK ID).

1. **Уровень 1 — тихий OAuth-редирект (без `followRedirects`):**
   - Выполнять `GET` по URL из §2.1 с `cookieHandler`, читая заголовок `Location` вручную (до 10 хопов).
   - Как только `Location` совпал с правилом `/blank.html#access_token=...` из §2.2 — забрать новый `access_token`, `expires_in` и обновить сохранённые cookies.
2. **Уровень 2 — seamless `connect_internal` → `auth.getOauthToken`:**
   - Из тела ответа распарсить `window.init = ({...});` → взять `data.hash.return_auth`.
   - `POST https://login.vk.{com,ru}/?act=connect_internal` с `return_auth_hash`, `version=1`, `app_id=6287487` → получить `data.access_token` и `data.auth_user_hash`.
   - `POST https://api.vk.ru/method/auth.getOauthToken` с `hash`, `auth_user_hash`, `app_id=6287487`, `client_id=6287487`, `scope=audio,offline`, `access_token`, `is_seamless_auth=1`, `v=5.207`.
3. **Уровень 3 — фолбэк `act=web_token`:**
   - `POST https://login.vk.{com,ru}/?act=web_token` с `version=1&app_id=6287487` (с заголовками `Origin` / `Referer` соответствующего домена).

**Триггеры продления:**
- **Превентивно:** за 60 секунд до `expiresAt`.
- **Реактивно:** при ошибках VK API `5` (invalid/expired token), `15` (access denied), `27` (group/auth error) — один повтор запроса после обновления.

*(Для нативного входа `2274003` при наличии `secret` остаётся приоритетным старый путь через `auth.refreshTokens`.)*

---

## 5. Аудио API и обложки VK

- **Базовый хост:** `https://api.vk.ru` (не `api.vk.com`).
- **Версия для аудио:** `v=5.87` (отдаёт прямые MP3/URL без шифрования), `User-Agent: VKAndroidApp/8.96-22758 (Android 14; SDK 34; arm64-v8a; Google; Pixel 7; ru; 2400x1080)`.
- **Если `url` пуст или содержит `audio_api_unavailable`:** фолбэк через `POST /method/execute`:
  ```
  code = return API.audio.getById({"audios":"<owner>_<id>[_<access_key>]"})[0].url;
  ```
- **Подпись `sig` (когда есть `secret`):**
  ```
  md5("/method/" + method + "?" + join("&", "k=v") + secret)
  ```
  Параметры отправлять строго в том же порядке, в каком считался `sig` (значения сырые, без URL-encode).
- **Обложки треков:** искать по цепочке `album.thumb` → `thumb` → `photo`, ключи `photo_1200`, `photo_600`, `photo_300`, `photo_135`, `photo_68`. Принудительно менять `http://` → `https://`. Разрешённые CDN-хосты: `vkuserphoto.ru`, `userapi.com`, `mycdn.me`.

---

## 6. Чек-лист переноса в C++20 / Qt6 плеер (`VKAudioPlayer`)

- [ ] Удалить любые упоминания Kate Mobile (`2685278`).
- [ ] Перевести основной QR/WebView-вход на `client_id=6287487` (`oauth.vk.com/authorize?...&redirect_uri=https://oauth.vk.com/blank.html&scope=audio,offline&response_type=token&v=5.131`) и обновить подсказку: *«отсканируйте QR и введите 6-значный код из приложения VK»*.
- [ ] Перехватывать редирект **строго** при `/blank.html` + `#access_token=` (+ дочитывать `window.location.href` после завершения загрузки).
- [ ] После входа сохранять cookies всех 8 origin (включая `HttpOnly` `remixsid` и `p`) в защищённое хранилище (`OAuthManager` / Keychain).
- [ ] При чтении/записи следить за отсутствием UTF-8 BOM и не экранировать `&` в `\u0026`.
- [ ] Если используется свой нативный Win32 WebView2-код: проверить строгий `QueryInterface` (`E_NOINTERFACE` для чужих IID) и асинхронное закрытие окна (`PostMessageW`).
- [ ] Добавить 3-уровневое фоновое автопродление по cookies (тихий OAuth-редирект → `connect_internal` + `auth.getOauthToken` → `act=web_token`) с зеркалированием `.vk.com` ↔ `.vk.ru`.
- [ ] В `VkClient` оставить фолбэк `execute` для `audio_api_unavailable` и нормализацию обложек (`http` → `https`, хосты `vkuserphoto.ru`, `userapi.com`, `mycdn.me`).
- [ ] *(Опционально для формы логин/пароль)*: подключить `ecosystem.getVerificationMethods` / `ecosystem.sendOtp*` / `ecosystem.checkOtp`, учитывая, что при `can_skip_password=false` VK всё равно потребует пароль (поэтому QR/WebView2 должен быть основным способом).
