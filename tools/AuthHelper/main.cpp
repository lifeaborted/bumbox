#include <windows.h>
#include <objbase.h>
#include <shellapi.h>
#include <shlobj.h>
#include <shlwapi.h>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <cstdio>
#include <cwctype>
#include <functional>
#include <map>
#include <set>
#include <string>
#include <utility>
#include <vector>

#include "WebView2.h"

namespace {

constexpr wchar_t kVkAuthUrl[] =
    L"https://oauth.vk.com/authorize?client_id=6287487&display=page&redirect_uri=https://oauth.vk.com/blank.html&scope=audio,offline&response_type=token&v=5.131";
constexpr wchar_t kYandexAuthUrl[] =
    L"https://oauth.yandex.ru/authorize?response_type=token&client_id=23cabbbdc6cd418abb4b39c32c41195d";
constexpr wchar_t kYouTubeUrl[] = L"https://music.youtube.com/";

constexpr const wchar_t* kVkCookieOrigins[] = {
    L"https://vk.com",
    L"https://login.vk.com",
    L"https://oauth.vk.com",
    L"https://id.vk.com",
    L"https://vk.ru",
    L"https://login.vk.ru",
    L"https://oauth.vk.ru",
    L"https://id.vk.ru"
};

constexpr int kIdCaptureBtn = 1001;
constexpr int kIdResetBtn = 1002;
constexpr int kTopBarHeight = 38;
constexpr UINT kMsgCloseWindow = WM_APP + 1;

template <typename T>
struct ComPtr {
    T* ptr = nullptr;
    ComPtr() = default;
    explicit ComPtr(T* p) : ptr(p) {}
    ComPtr(const ComPtr& o) : ptr(o.ptr) { if (ptr) ptr->AddRef(); }
    ComPtr(ComPtr&& o) noexcept : ptr(o.ptr) { o.ptr = nullptr; }
    ComPtr& operator=(const ComPtr& o) {
        if (this != &o) {
            if (ptr) ptr->Release();
            ptr = o.ptr;
            if (ptr) ptr->AddRef();
        }
        return *this;
    }
    ComPtr& operator=(ComPtr&& o) noexcept {
        if (this != &o) {
            if (ptr) ptr->Release();
            ptr = o.ptr;
            o.ptr = nullptr;
        }
        return *this;
    }
    ~ComPtr() { reset(); }
    void reset(T* p = nullptr) {
        if (ptr) ptr->Release();
        ptr = p;
    }
    T** put() {
        reset();
        return &ptr;
    }
    T* get() const { return ptr; }
    T* operator->() const { return ptr; }
    explicit operator bool() const { return ptr != nullptr; }
};

// Explicit specialization avoids MSVC template-override mismatch on COM interfaces.
template <typename Iface, typename Arg1, typename Arg2>
class Callback2 final : public Iface {
public:
    using Fn = std::function<HRESULT(Arg1, Arg2)>;
    Callback2(REFIID iid, Fn fn) : iid_(iid), fn_(std::move(fn)) {}
    ULONG STDMETHODCALLTYPE AddRef() override { return ++refCount_; }
    ULONG STDMETHODCALLTYPE Release() override {
        ULONG rc = --refCount_;
        if (rc == 0) delete this;
        return rc;
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (IsEqualIID(riid, IID_IUnknown) || IsEqualIID(riid, iid_)) {
            *ppv = static_cast<Iface*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    HRESULT STDMETHODCALLTYPE Invoke(Arg1 a1, Arg2 a2) override {
        return fn_(a1, a2);
    }
private:
    std::atomic<ULONG> refCount_{1};
    IID iid_;
    Fn fn_;
};

template <typename Iface, typename Arg1, typename Arg2>
ComPtr<Iface> makeCallback(REFIID iid, std::function<HRESULT(Arg1, Arg2)> fn) {
    return ComPtr<Iface>(new Callback2<Iface, Arg1, Arg2>(iid, std::move(fn)));
}

std::wstring takeCoTaskString(LPWSTR p) {
    if (!p) return {};
    std::wstring s(p);
    CoTaskMemFree(p);
    return s;
}

std::wstring toLowerW(std::wstring s) {
    std::transform(s.begin(), s.end(), s.begin(), [](wchar_t ch) {
        return static_cast<wchar_t>(std::towlower(ch));
    });
    return s;
}

bool containsIgnoreCase(const std::wstring& haystack, const wchar_t* needle) {
    std::wstring lh = toLowerW(haystack);
    std::wstring ln = toLowerW(needle);
    return lh.find(ln) != std::wstring::npos;
}

std::string wideToUtf8(const std::wstring& w) {
    if (w.empty()) return {};
    int needed = WideCharToMultiByte(CP_UTF8, 0, w.data(), static_cast<int>(w.size()), nullptr, 0, nullptr, nullptr);
    if (needed <= 0) return {};
    std::string out(static_cast<size_t>(needed), '\0');
    WideCharToMultiByte(CP_UTF8, 0, w.data(), static_cast<int>(w.size()), out.data(), needed, nullptr, nullptr);
    return out;
}

std::string jsonEscapeUtf8(const std::string& s) {
    std::string out;
    out.reserve(s.size() + 8);
    for (unsigned char c : s) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out.push_back(static_cast<char>(c));
                }
                break;
        }
    }
    return out;
}

std::wstring unescapeJsonString(const std::wstring& json) {
    if (json.size() < 2 || json.front() != L'"' || json.back() != L'"') {
        return {};
    }
    std::wstring out;
    out.reserve(json.size());
    for (size_t i = 1; i + 1 < json.size(); ++i) {
        wchar_t c = json[i];
        if (c == L'\\' && i + 1 < json.size() - 1) {
            wchar_t n = json[++i];
            switch (n) {
                case L'"': out.push_back(L'"'); break;
                case L'\\': out.push_back(L'\\'); break;
                case L'/': out.push_back(L'/'); break;
                case L'b': out.push_back(L'\b'); break;
                case L'f': out.push_back(L'\f'); break;
                case L'n': out.push_back(L'\n'); break;
                case L'r': out.push_back(L'\r'); break;
                case L't': out.push_back(L'\t'); break;
                case L'u':
                    if (i + 4 < json.size()) {
                        wchar_t hex[5] = {json[i + 1], json[i + 2], json[i + 3], json[i + 4], 0};
                        wchar_t* endp = nullptr;
                        unsigned long code = std::wcstoul(hex, &endp, 16);
                        if (endp == hex + 4) {
                            out.push_back(static_cast<wchar_t>(code));
                            i += 4;
                        }
                    }
                    break;
                default:
                    out.push_back(n);
                    break;
            }
        } else {
            out.push_back(c);
        }
    }
    return out;
}

bool writeUtf8NoBomFile(const std::wstring& filePath, const std::string& utf8, std::wstring& errOut) {
    size_t sep = filePath.find_last_of(L"\\/");
    if (sep != std::wstring::npos && sep > 0) {
        std::wstring dir = filePath.substr(0, sep);
        SHCreateDirectoryExW(nullptr, dir.c_str(), nullptr);
    }
    HANDLE h = CreateFileW(filePath.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (h == INVALID_HANDLE_VALUE) {
        wchar_t buf[128];
        std::swprintf(buf, 128, L"CreateFileW failed: %lu", GetLastError());
        errOut = buf;
        return false;
    }
    DWORD written = 0;
    BOOL ok = TRUE;
    if (!utf8.empty()) {
        ok = WriteFile(h, utf8.data(), static_cast<DWORD>(utf8.size()), &written, nullptr);
    }
    DWORD lastErr = ok ? 0 : GetLastError();
    CloseHandle(h);
    if (!ok || written != static_cast<DWORD>(utf8.size())) {
        wchar_t buf[128];
        std::swprintf(buf, 128, L"WriteFile failed: %lu", lastErr);
        errOut = buf;
        return false;
    }
    return true;
}

std::wstring getLocalAppDataPath() {
    PWSTR raw = nullptr;
    if (SUCCEEDED(SHGetKnownFolderPath(FOLDERID_LocalAppData, 0, nullptr, &raw)) && raw) {
        return takeCoTaskString(raw);
    }
    wchar_t buf[MAX_PATH] = {};
    GetEnvironmentVariableW(L"LOCALAPPDATA", buf, MAX_PATH);
    return buf;
}

struct CookieEntry {
    std::wstring domain;
    std::wstring path;
    std::wstring name;
    std::wstring value;
    bool secure = false;
};

struct AppState {
    std::wstring mode = L"vk";
    std::wstring outFile;
    HWND hwnd = nullptr;
    HWND statusLabel = nullptr;
    HWND captureBtn = nullptr;
    HWND resetBtn = nullptr;
    HFONT uiFont = nullptr;

    ComPtr<ICoreWebView2Environment> env;
    ComPtr<ICoreWebView2Controller> controller;
    ComPtr<ICoreWebView2> webview;
    ComPtr<ICoreWebView2CookieManager> cookieManager;

    bool capturingVk = false;
    bool finished = false;
    bool succeeded = false;
    bool smokeTest = false;

    const wchar_t* startUrl() const {
        if (mode == L"yandex") return kYandexAuthUrl;
        if (mode == L"youtube") return kYouTubeUrl;
        return kVkAuthUrl;
    }

    void setStatus(const std::wstring& text) {
        if (statusLabel) SetWindowTextW(statusLabel, text.c_str());
    }

    void layoutControls() {
        if (!hwnd) return;
        RECT rc{};
        GetClientRect(hwnd, &rc);
        int w = rc.right - rc.left;
        int h = rc.bottom - rc.top;
        if (w < 0) w = 0;
        if (h < 0) h = 0;

        int rightEdge = w - 8;
        int btnY = 6;
        int btnH = 26;

        if (resetBtn) {
            int rw = 140;
            rightEdge -= rw;
            MoveWindow(resetBtn, rightEdge, btnY, rw, btnH, TRUE);
            rightEdge -= 6;
        }
        if (captureBtn && mode == L"youtube") {
            int cw = 160;
            rightEdge -= cw;
            MoveWindow(captureBtn, rightEdge, btnY, cw, btnH, TRUE);
            rightEdge -= 6;
        }
        if (statusLabel) {
            int sw = std::max(80, rightEdge - 10);
            MoveWindow(statusLabel, 10, 10, sw, 20, TRUE);
        }
        if (controller) {
            RECT wvRect{0, kTopBarHeight, w, std::max(kTopBarHeight, h)};
            controller->put_Bounds(wvRect);
        }
    }

    void completeWithResult(const std::string& utf8Result) {
        if (finished) return;
        finished = true;
        succeeded = true;

        if (!outFile.empty()) {
            std::wstring err;
            if (!writeUtf8NoBomFile(outFile, utf8Result, err)) {
                succeeded = false;
                std::wstring msg = L"Не удалось записать результат: " + err;
                MessageBoxW(hwnd, msg.c_str(), L"CustomDiscs AuthHelper", MB_OK | MB_ICONERROR);
            }
        } else {
            DWORD written = 0;
            HANDLE hOut = GetStdHandle(STD_OUTPUT_HANDLE);
            if (hOut && hOut != INVALID_HANDLE_VALUE) {
                WriteFile(hOut, utf8Result.data(), static_cast<DWORD>(utf8Result.size()), &written, nullptr);
                WriteFile(hOut, "\n", 1, &written, nullptr);
            }
        }
        PostMessageW(hwnd, kMsgCloseWindow, 0, 0);
    }

    void readCookiesFromList(ICoreWebView2CookieList* list, std::vector<CookieEntry>& out) {
        if (!list) return;
        UINT32 count = 0;
        if (FAILED(list->get_Count(&count))) return;
        for (UINT32 i = 0; i < count; ++i) {
            ComPtr<ICoreWebView2Cookie> cookie;
            if (FAILED(list->GetValueAtIndex(i, cookie.put())) || !cookie) continue;
            LPWSTR pName = nullptr, pVal = nullptr, pDomain = nullptr, pPath = nullptr;
            BOOL isSecure = FALSE;
            cookie->get_Name(&pName);
            cookie->get_Value(&pVal);
            cookie->get_Domain(&pDomain);
            cookie->get_Path(&pPath);
            cookie->get_IsSecure(&isSecure);
            CookieEntry entry;
            entry.name = takeCoTaskString(pName);
            entry.value = takeCoTaskString(pVal);
            entry.domain = takeCoTaskString(pDomain);
            entry.path = takeCoTaskString(pPath);
            entry.secure = (isSecure != FALSE);
            if (!entry.name.empty()) {
                out.push_back(std::move(entry));
            }
        }
    }

    void collectVkCookiesStep(size_t originIdx, std::wstring redirectUrl,
                              std::vector<CookieEntry> collected,
                              std::set<std::wstring> seen) {
        constexpr size_t kOriginCount = sizeof(kVkCookieOrigins) / sizeof(kVkCookieOrigins[0]);
        if (finished) return;
        if (!cookieManager || originIdx >= kOriginCount) {
            std::string json = "{\"redirect_url\":\"";
            json += jsonEscapeUtf8(wideToUtf8(redirectUrl));
            json += "\",\"cookies\":[";
            for (size_t i = 0; i < collected.size(); ++i) {
                if (i > 0) json += ',';
                const auto& c = collected[i];
                std::string dom = wideToUtf8(c.domain.empty() ? L".vk.com" : c.domain);
                std::string path = wideToUtf8(c.path.empty() ? L"/" : c.path);
                json += "{\"domain\":\"";
                json += jsonEscapeUtf8(dom);
                json += "\",\"path\":\"";
                json += jsonEscapeUtf8(path);
                json += "\",\"name\":\"";
                json += jsonEscapeUtf8(wideToUtf8(c.name));
                json += "\",\"value\":\"";
                json += jsonEscapeUtf8(wideToUtf8(c.value));
                json += "\",\"secure\":";
                json += (c.secure ? "true" : "false");
                json += '}';
            }
            json += "]}";
            completeWithResult(json);
            return;
        }

        const wchar_t* origin = kVkCookieOrigins[originIdx];
        auto handler = makeCallback<ICoreWebView2GetCookiesCompletedHandler, HRESULT, ICoreWebView2CookieList*>(
            IID_ICoreWebView2GetCookiesCompletedHandler,
            [this, originIdx, redirectUrl = std::move(redirectUrl),
             collected = std::move(collected), seen = std::move(seen)](HRESULT hr, ICoreWebView2CookieList* list) mutable -> HRESULT {
                if (SUCCEEDED(hr) && list) {
                    std::vector<CookieEntry> batch;
                    readCookiesFromList(list, batch);
                    for (auto& c : batch) {
                        if (c.name.empty() || c.value.empty()) continue;
                        std::wstring key = c.domain + L"|" + c.path + L"|" + c.name;
                        if (seen.insert(key).second) {
                            collected.push_back(std::move(c));
                        }
                    }
                }
                collectVkCookiesStep(originIdx + 1, std::move(redirectUrl), std::move(collected), std::move(seen));
                return S_OK;
            }
        );
        if (FAILED(cookieManager->GetCookies(origin, handler.get()))) {
            collectVkCookiesStep(originIdx + 1, std::move(redirectUrl), std::move(collected), std::move(seen));
        }
    }

    void checkRedirectUrl(const std::wstring& url) {
        if (finished || capturingVk || url.empty() || mode == L"youtube") return;
        if (mode == L"vk") {
            // Строго ждём финальный OAuth-редирект на blank.html#access_token=...,
            // игнорируя промежуточные query-параметры ?/&access_token= на id.vk.com и login.vk.com!
            size_t hashIdx = url.find(L'#');
            if (containsIgnoreCase(url, L"/blank.html") &&
                hashIdx != std::wstring::npos &&
                containsIgnoreCase(url.substr(hashIdx), L"access_token=")) {
                capturingVk = true;
                collectVkCookiesStep(0, url, {}, {});
            }
            return;
        }
        size_t yaHash = url.find(L'#');
        if (yaHash != std::wstring::npos && containsIgnoreCase(url.substr(yaHash), L"access_token=")) {
            completeWithResult(wideToUtf8(url));
        }
    }

    static bool hasYouTubeAuthCookie(const std::vector<CookieEntry>& cookies) {
        for (const auto& c : cookies) {
            if (c.name == L"SAPISID" || c.name == L"__Secure-1PAPISID" || c.name == L"__Secure-3PAPISID") {
                return true;
            }
        }
        return false;
    }

    void checkYouTubeSignedInHint() {
        if (finished || !cookieManager) return;
        auto h1 = makeCallback<ICoreWebView2GetCookiesCompletedHandler, HRESULT, ICoreWebView2CookieList*>(
            IID_ICoreWebView2GetCookiesCompletedHandler,
            [this](HRESULT hr, ICoreWebView2CookieList* list) -> HRESULT {
                std::vector<CookieEntry> cookies;
                if (SUCCEEDED(hr) && list) readCookiesFromList(list, cookies);
                if (hasYouTubeAuthCookie(cookies)) {
                    setStatus(L"Вход обнаружен! Нажмите «Передать cookies», чтобы сохранить их в моде.");
                    return S_OK;
                }
                auto h2 = makeCallback<ICoreWebView2GetCookiesCompletedHandler, HRESULT, ICoreWebView2CookieList*>(
                    IID_ICoreWebView2GetCookiesCompletedHandler,
                    [this](HRESULT hr2, ICoreWebView2CookieList* list2) -> HRESULT {
                        std::vector<CookieEntry> cookies2;
                        if (SUCCEEDED(hr2) && list2) readCookiesFromList(list2, cookies2);
                        if (hasYouTubeAuthCookie(cookies2)) {
                            setStatus(L"Вход обнаружен! Нажмите «Передать cookies», чтобы сохранить их в моде.");
                        }
                        return S_OK;
                    }
                );
                cookieManager->GetCookies(L"https://www.youtube.com", h2.get());
                return S_OK;
            }
        );
        cookieManager->GetCookies(L"https://music.youtube.com", h1.get());
    }

    void captureYouTubeCookiesStep(size_t step, std::map<std::wstring, std::wstring> merged) {
        static constexpr const wchar_t* kOrigins[] = {
            L"https://www.youtube.com",
            L"https://music.youtube.com"
        };
        if (finished || !cookieManager) return;
        if (step >= 2) {
            bool hasSapisid = (merged.find(L"SAPISID") != merged.end()
                || merged.find(L"__Secure-1PAPISID") != merged.end()
                || merged.find(L"__Secure-3PAPISID") != merged.end());
            bool hasSession = (merged.find(L"SID") != merged.end()
                || merged.find(L"__Secure-1PSID") != merged.end()
                || merged.find(L"__Secure-3PSID") != merged.end());
            if (!hasSapisid || !hasSession) {
                setStatus(L"Сначала войдите в аккаунт на music.youtube.com (сессия YouTube не найдена)");
                return;
            }
            std::wstring header;
            bool first = true;
            for (const auto& kv : merged) {
                if (!first) header += L"; ";
                first = false;
                header += kv.first + L"=" + kv.second;
            }
            completeWithResult(wideToUtf8(header));
            return;
        }
        auto handler = makeCallback<ICoreWebView2GetCookiesCompletedHandler, HRESULT, ICoreWebView2CookieList*>(
            IID_ICoreWebView2GetCookiesCompletedHandler,
            [this, step, merged = std::move(merged)](HRESULT hr, ICoreWebView2CookieList* list) mutable -> HRESULT {
                if (SUCCEEDED(hr) && list) {
                    std::vector<CookieEntry> batch;
                    readCookiesFromList(list, batch);
                    for (auto& c : batch) {
                        if (!c.name.empty()) {
                            merged[c.name] = c.value;
                        }
                    }
                }
                captureYouTubeCookiesStep(step + 1, std::move(merged));
                return S_OK;
            }
        );
        if (FAILED(cookieManager->GetCookies(kOrigins[step], handler.get()))) {
            captureYouTubeCookiesStep(step + 1, std::move(merged));
        }
    }

    void resetCookiesAndReload() {
        if (!cookieManager || !webview) return;
        cookieManager->DeleteAllCookies();
        setStatus(L"Сессия очищена — войдите заново (можно по QR-коду)");
        webview->Navigate(startUrl());
    }

    void initWebView() {
        std::wstring userData = getLocalAppDataPath() + L"\\CustomDiscs\\WebView2";
        SHCreateDirectoryExW(nullptr, userData.c_str(), nullptr);

        auto envHandler = makeCallback<ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler, HRESULT, ICoreWebView2Environment*>(
            IID_ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler,
            [this](HRESULT hr, ICoreWebView2Environment* createdEnv) -> HRESULT {
                if (FAILED(hr) || !createdEnv) {
                    wchar_t msg[256];
                    std::swprintf(msg, 256,
                        L"Ошибка WebView2 (установите Microsoft Edge WebView2 Runtime): 0x%08lX",
                        static_cast<unsigned long>(hr));
                    setStatus(msg);
                    if (smokeTest) PostMessageW(hwnd, kMsgCloseWindow, 0, 0);
                    return S_OK;
                }
                env.reset(createdEnv);
                env->AddRef();

                auto ctrlHandler = makeCallback<ICoreWebView2CreateCoreWebView2ControllerCompletedHandler, HRESULT, ICoreWebView2Controller*>(
                    IID_ICoreWebView2CreateCoreWebView2ControllerCompletedHandler,
                    [this](HRESULT hr2, ICoreWebView2Controller* createdCtrl) -> HRESULT {
                        if (FAILED(hr2) || !createdCtrl) {
                            wchar_t msg[256];
                            std::swprintf(msg, 256, L"Ошибка создания WebView2-контроллера: 0x%08lX",
                                static_cast<unsigned long>(hr2));
                            setStatus(msg);
                            if (smokeTest) PostMessageW(hwnd, kMsgCloseWindow, 0, 0);
                            return S_OK;
                        }
                        controller.reset(createdCtrl);
                        controller->AddRef();
                        controller->get_CoreWebView2(webview.put());
                        if (!webview) {
                            setStatus(L"Не удалось получить интерфейс CoreWebView2");
                            if (smokeTest) PostMessageW(hwnd, kMsgCloseWindow, 0, 0);
                            return S_OK;
                        }

                        ComPtr<ICoreWebView2_2> wv2;
                        if (SUCCEEDED(webview->QueryInterface(IID_ICoreWebView2_2, reinterpret_cast<void**>(wv2.put()))) && wv2) {
                            wv2->get_CookieManager(cookieManager.put());
                        }

                        if (smokeTest) {
                            if (!cookieManager) {
                                PostMessageW(hwnd, kMsgCloseWindow, 0, 0);
                                return S_OK;
                            }
                            auto smokeCb = makeCallback<ICoreWebView2GetCookiesCompletedHandler, HRESULT, ICoreWebView2CookieList*>(
                                IID_ICoreWebView2GetCookiesCompletedHandler,
                                [this](HRESULT hrSmoke, ICoreWebView2CookieList*) -> HRESULT {
                                    if (SUCCEEDED(hrSmoke)) {
                                        completeWithResult("SMOKE_OK");
                                    } else {
                                        PostMessageW(hwnd, kMsgCloseWindow, 0, 0);
                                    }
                                    return S_OK;
                                }
                            );
                            if (FAILED(cookieManager->GetCookies(L"https://vk.com", smokeCb.get()))) {
                                PostMessageW(hwnd, kMsgCloseWindow, 0, 0);
                            }
                            return S_OK;
                        }

                        layoutControls();
                        controller->put_IsVisible(TRUE);

                        EventRegistrationToken token{};
                        auto newWinHandler = makeCallback<ICoreWebView2NewWindowRequestedEventHandler, ICoreWebView2*, ICoreWebView2NewWindowRequestedEventArgs*>(
                            IID_ICoreWebView2NewWindowRequestedEventHandler,
                            [this](ICoreWebView2*, ICoreWebView2NewWindowRequestedEventArgs* args) -> HRESULT {
                                if (mode != L"youtube" && args) {
                                    LPWSTR pUri = nullptr;
                                    if (SUCCEEDED(args->get_Uri(&pUri))) {
                                        std::wstring uri = takeCoTaskString(pUri);
                                        if (!uri.empty()) {
                                            args->put_Handled(TRUE);
                                            webview->Navigate(uri.c_str());
                                        }
                                    }
                                }
                                return S_OK;
                            }
                        );
                        webview->add_NewWindowRequested(newWinHandler.get(), &token);

                        auto navStartHandler = makeCallback<ICoreWebView2NavigationStartingEventHandler, ICoreWebView2*, ICoreWebView2NavigationStartingEventArgs*>(
                            IID_ICoreWebView2NavigationStartingEventHandler,
                            [this](ICoreWebView2*, ICoreWebView2NavigationStartingEventArgs* args) -> HRESULT {
                                if (args) {
                                    LPWSTR pUri = nullptr;
                                    if (SUCCEEDED(args->get_Uri(&pUri))) {
                                        checkRedirectUrl(takeCoTaskString(pUri));
                                    }
                                }
                                return S_OK;
                            }
                        );
                        webview->add_NavigationStarting(navStartHandler.get(), &token);

                        auto srcChangedHandler = makeCallback<ICoreWebView2SourceChangedEventHandler, ICoreWebView2*, ICoreWebView2SourceChangedEventArgs*>(
                            IID_ICoreWebView2SourceChangedEventHandler,
                            [this](ICoreWebView2* sender, ICoreWebView2SourceChangedEventArgs*) -> HRESULT {
                                if (sender) {
                                    LPWSTR pSrc = nullptr;
                                    if (SUCCEEDED(sender->get_Source(&pSrc))) {
                                        checkRedirectUrl(takeCoTaskString(pSrc));
                                    }
                                }
                                return S_OK;
                            }
                        );
                        webview->add_SourceChanged(srcChangedHandler.get(), &token);

                        auto navDoneHandler = makeCallback<ICoreWebView2NavigationCompletedEventHandler, ICoreWebView2*, ICoreWebView2NavigationCompletedEventArgs*>(
                            IID_ICoreWebView2NavigationCompletedEventHandler,
                            [this](ICoreWebView2* sender, ICoreWebView2NavigationCompletedEventArgs*) -> HRESULT {
                                if (!sender) return S_OK;
                                LPWSTR pSrc = nullptr;
                                std::wstring src;
                                if (SUCCEEDED(sender->get_Source(&pSrc))) {
                                    src = takeCoTaskString(pSrc);
                                }
                                checkRedirectUrl(src);
                                if (mode == L"vk" && !finished && !capturingVk && containsIgnoreCase(src, L"/blank.html")) {
                                    auto jsHandler = makeCallback<ICoreWebView2ExecuteScriptCompletedHandler, HRESULT, LPCWSTR>(
                                        IID_ICoreWebView2ExecuteScriptCompletedHandler,
                                        [this](HRESULT hrJs, LPCWSTR resultJson) -> HRESULT {
                                            if (SUCCEEDED(hrJs) && resultJson) {
                                                std::wstring href = unescapeJsonString(resultJson);
                                                checkRedirectUrl(href);
                                            }
                                            return S_OK;
                                        }
                                    );
                                    sender->ExecuteScript(L"window.location.href", jsHandler.get());
                                }
                                if (mode == L"youtube" && !finished) {
                                    checkYouTubeSignedInHint();
                                }
                                return S_OK;
                            }
                        );
                        webview->add_NavigationCompleted(navDoneHandler.get(), &token);

                        webview->Navigate(startUrl());
                        return S_OK;
                    }
                );
                env->CreateCoreWebView2Controller(hwnd, ctrlHandler.get());
                return S_OK;
            }
        );

        HRESULT hr = CreateCoreWebView2EnvironmentWithOptions(nullptr, userData.c_str(), nullptr, envHandler.get());
        if (FAILED(hr)) {
            wchar_t msg[256];
            std::swprintf(msg, 256,
                L"Ошибка запуска WebView2 (установите Microsoft Edge WebView2 Runtime): 0x%08lX",
                static_cast<unsigned long>(hr));
            setStatus(msg);
            if (smokeTest) PostMessageW(hwnd, kMsgCloseWindow, 0, 0);
        }
    }
};

AppState* g_state = nullptr;

LRESULT CALLBACK WndProc(HWND hwnd, UINT msg, WPARAM wParam, LPARAM lParam) {
    switch (msg) {
        case WM_CREATE: {
            if (!g_state) return -1;
            g_state->hwnd = hwnd;

            NONCLIENTMETRICSW ncm{};
            ncm.cbSize = sizeof(ncm);
            if (SystemParametersInfoW(SPI_GETNONCLIENTMETRICS, sizeof(ncm), &ncm, 0)) {
                g_state->uiFont = CreateFontIndirectW(&ncm.lfMessageFont);
            }

            const wchar_t* hint =
                (g_state->mode == L"youtube") ? L"Войдите в аккаунт YouTube и нажмите «Передать cookies»"
                : (g_state->mode == L"vk") ? L"Отсканируйте QR-код и введите 6-значный код из приложения VK — окно закроется само"
                : L"Войдите в аккаунт — окно закроется автоматически после получения токена";

            g_state->statusLabel = CreateWindowExW(
                0, L"STATIC", hint,
                WS_CHILD | WS_VISIBLE | SS_ENDELLIPSIS,
                10, 10, 500, 20, hwnd, nullptr, nullptr, nullptr
            );
            g_state->resetBtn = CreateWindowExW(
                0, L"BUTTON", L"Сменить аккаунт",
                WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_PUSHBUTTON,
                0, 6, 140, 26, hwnd, reinterpret_cast<HMENU>(static_cast<INT_PTR>(kIdResetBtn)), nullptr, nullptr
            );
            if (g_state->mode == L"youtube") {
                g_state->captureBtn = CreateWindowExW(
                    0, L"BUTTON", L"Передать cookies",
                    WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_PUSHBUTTON,
                    0, 6, 160, 26, hwnd, reinterpret_cast<HMENU>(static_cast<INT_PTR>(kIdCaptureBtn)), nullptr, nullptr
                );
            }
            if (g_state->uiFont) {
                SendMessageW(g_state->statusLabel, WM_SETFONT, reinterpret_cast<WPARAM>(g_state->uiFont), TRUE);
                SendMessageW(g_state->resetBtn, WM_SETFONT, reinterpret_cast<WPARAM>(g_state->uiFont), TRUE);
                if (g_state->captureBtn) {
                    SendMessageW(g_state->captureBtn, WM_SETFONT, reinterpret_cast<WPARAM>(g_state->uiFont), TRUE);
                }
            }
            g_state->layoutControls();
            return 0;
        }
        case WM_SIZE:
            if (g_state) g_state->layoutControls();
            return 0;
        case WM_CTLCOLORSTATIC: {
            HDC hdc = reinterpret_cast<HDC>(wParam);
            SetBkColor(hdc, GetSysColor(COLOR_3DFACE));
            SetTextColor(hdc, GetSysColor(COLOR_WINDOWTEXT));
            return reinterpret_cast<LRESULT>(GetSysColorBrush(COLOR_3DFACE));
        }
        case WM_COMMAND:
            if (!g_state) break;
            if (LOWORD(wParam) == kIdCaptureBtn && HIWORD(wParam) == BN_CLICKED) {
                g_state->captureYouTubeCookiesStep(0, {});
                return 0;
            }
            if (LOWORD(wParam) == kIdResetBtn && HIWORD(wParam) == BN_CLICKED) {
                g_state->resetCookiesAndReload();
                return 0;
            }
            break;
        case kMsgCloseWindow:
            DestroyWindow(hwnd);
            return 0;
        case WM_CLOSE:
            if (g_state) g_state->finished = true;
            DestroyWindow(hwnd);
            return 0;
        case WM_DESTROY:
            if (g_state) {
                if (g_state->controller) g_state->controller->Close();
                g_state->cookieManager.reset();
                g_state->webview.reset();
                g_state->controller.reset();
                g_state->env.reset();
                if (g_state->uiFont) {
                    DeleteObject(g_state->uiFont);
                    g_state->uiFont = nullptr;
                }
            }
            PostQuitMessage(0);
            return 0;
        default:
            break;
    }
    return DefWindowProcW(hwnd, msg, wParam, lParam);
}

void enablePerMonitorDpi() {
    using SetDpiFn = BOOL(WINAPI*)(DPI_AWARENESS_CONTEXT);
    HMODULE user32 = GetModuleHandleW(L"user32.dll");
    if (!user32) return;
    auto fn = reinterpret_cast<SetDpiFn>(GetProcAddress(user32, "SetProcessDpiAwarenessContext"));
    if (fn) {
        fn(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    }
}

} // namespace

int WINAPI wWinMain(HINSTANCE hInstance, HINSTANCE, PWSTR, int nCmdShow) {
    enablePerMonitorDpi();

    HRESULT coHr = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    AppState state;
    g_state = &state;

    int argc = 0;
    LPWSTR* argv = CommandLineToArgvW(GetCommandLineW(), &argc);
    if (argv) {
        for (int i = 1; i < argc; ++i) {
            std::wstring arg = argv[i];
            if (arg == L"--mode" && i + 1 < argc) {
                state.mode = toLowerW(argv[++i]);
            } else if (arg == L"--out" && i + 1 < argc) {
                state.outFile = argv[++i];
            } else if (arg == L"--smoke-test") {
                state.smokeTest = true;
            }
        }
        LocalFree(argv);
    }

    WNDCLASSEXW wc{};
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = WndProc;
    wc.hInstance = hInstance;
    wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    wc.hbrBackground = GetSysColorBrush(COLOR_3DFACE);
    wc.lpszClassName = L"CustomDiscsAuthHelperWindow";
    RegisterClassExW(&wc);

    const wchar_t* title =
        (state.mode == L"yandex") ? L"CustomDiscs — Вход в Яндекс Музыку"
        : (state.mode == L"youtube") ? L"CustomDiscs — Вход в YouTube (cookies)"
        : L"CustomDiscs — Вход в VK (QR + 6-значный код с автопродлением)";

    const int winW = 940;
    const int winH = 700;
    RECT workArea{};
    SystemParametersInfoW(SPI_GETWORKAREA, 0, &workArea, 0);
    int posX = workArea.left + ((workArea.right - workArea.left) - winW) / 2;
    int posY = workArea.top + ((workArea.bottom - workArea.top) - winH) / 2;

    HWND hwnd = CreateWindowExW(
        0, wc.lpszClassName, title,
        WS_OVERLAPPEDWINDOW,
        posX, posY, winW, winH,
        nullptr, nullptr, hInstance, nullptr
    );
    if (!hwnd) {
        if (SUCCEEDED(coHr)) CoUninitialize();
        return 1;
    }

    ShowWindow(hwnd, state.smokeTest ? SW_HIDE : nCmdShow);
    UpdateWindow(hwnd);
    state.initWebView();

    MSG msg{};
    while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }

    g_state = nullptr;
    if (SUCCEEDED(coHr)) CoUninitialize();
    return state.succeeded ? 0 : 1;
}
