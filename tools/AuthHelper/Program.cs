using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace CustomDiscs.AuthHelper;

static class Program
{
    // Официальное веб-приложение VK (6287487): открывает штатный экран VK ID с QR-кодом
    // и вводом 6-значного кода из приложения VK (без блокировок Kate Mobile).
    // Вместе с access_token сохраняем долгоживущие сессионные cookies (remixsid, p),
    // за счёт которых мод автоматически продлевает токен в фоне без ручного перелогина.
    private const string VkAuthUrl =
        "https://oauth.vk.com/authorize?client_id=6287487&display=page&redirect_uri=https://oauth.vk.com/blank.html&scope=audio,offline&response_type=token&v=5.131";
    private const string YandexAuthUrl =
        "https://oauth.yandex.ru/authorize?response_type=token&client_id=23cabbbdc6cd418abb4b39c32c41195d";
    private const string YouTubeUrl = "https://music.youtube.com/";

    private static readonly UTF8Encoding Utf8NoBom = new(encoderShouldEmitUTF8Identifier: false);
    private static readonly JsonSerializerOptions JsonOpts = new()
    {
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping
    };

    private static readonly string[] VkCookieOrigins =
    [
        "https://vk.com",
        "https://login.vk.com",
        "https://oauth.vk.com",
        "https://id.vk.com",
        "https://vk.ru",
        "https://login.vk.ru",
        "https://oauth.vk.ru",
        "https://id.vk.ru"
    ];

    [STAThread]
    static int Main(string[] args)
    {
        Console.OutputEncoding = Encoding.UTF8;
        string mode = "vk";
        string outFile = "";
        for (int i = 0; i < args.Length; i++)
        {
            if (args[i] == "--mode" && i + 1 < args.Length) mode = args[++i].ToLowerInvariant();
            else if (args[i] == "--out" && i + 1 < args.Length) outFile = args[++i];
        }

        ApplicationConfiguration.Initialize();
        using var form = new AuthForm(mode, outFile);
        Application.Run(form);
        return form.Succeeded ? 0 : 1;
    }

    private sealed record VkCookieDto(string domain, string path, string name, string value, bool secure);
    private sealed record VkAuthPayload(string redirect_url, List<VkCookieDto> cookies);

    private sealed class AuthForm : Form
    {
        private readonly string _mode;
        private readonly string _outFile;
        private readonly WebView2 _webView;
        private readonly Label _statusLabel;
        private readonly Button _captureBtn;
        private readonly Button _resetSessionBtn;
        private bool _capturingVk;
        private bool _finished;
        public bool Succeeded { get; private set; }

        public AuthForm(string mode, string outFile)
        {
            _mode = mode;
            _outFile = outFile;

            Text = mode switch
            {
                "yandex" => "CustomDiscs — Вход в Яндекс Музыку",
                "youtube" => "CustomDiscs — Вход в YouTube (cookies)",
                _ => "CustomDiscs — Вход в VK (QR + 6-значный код с автопродлением)"
            };
            Width = 940;
            Height = 700;
            StartPosition = FormStartPosition.CenterScreen;

            var topBar = new Panel { Dock = DockStyle.Top, Height = 38, Padding = new Padding(8, 6, 8, 6) };
            _statusLabel = new Label
            {
                Dock = DockStyle.Fill,
                TextAlign = System.Drawing.ContentAlignment.MiddleLeft,
                Text = mode switch
                {
                    "youtube" => "Войдите в аккаунт YouTube и нажмите «Передать cookies»",
                    "vk" => "Отсканируйте QR-код и введите 6-значный код из приложения VK — окно закроется само",
                    _ => "Войдите в аккаунт — окно закроется автоматически после получения токена"
                }
            };
            _captureBtn = new Button
            {
                Dock = DockStyle.Right,
                Width = 160,
                Text = "Передать cookies",
                Visible = mode == "youtube"
            };
            _captureBtn.Click += async (_, _) => await CaptureYouTubeCookiesAsync();

            _resetSessionBtn = new Button
            {
                Dock = DockStyle.Right,
                Width = 140,
                Text = "Сменить аккаунт"
            };
            _resetSessionBtn.Click += (_, _) => ResetCookiesAndReload();

            topBar.Controls.Add(_statusLabel);
            topBar.Controls.Add(_captureBtn);
            topBar.Controls.Add(_resetSessionBtn);

            _webView = new WebView2 { Dock = DockStyle.Fill };
            Controls.Add(_webView);
            Controls.Add(topBar);

            Load += async (_, _) => await InitWebViewAsync();
        }

        private string GetStartUrl() => _mode switch
        {
            "yandex" => YandexAuthUrl,
            "youtube" => YouTubeUrl,
            _ => VkAuthUrl
        };

        private async Task InitWebViewAsync()
        {
            try
            {
                string userData = Path.Combine(
                    Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                    "CustomDiscs", "WebView2"
                );
                Directory.CreateDirectory(userData);
                var env = await CoreWebView2Environment.CreateAsync(null, userData);
                await _webView.EnsureCoreWebView2Async(env);

                _webView.CoreWebView2.NewWindowRequested += (_, e) =>
                {
                    if (_mode != "youtube" && !string.IsNullOrEmpty(e.Uri))
                    {
                        e.Handled = true;
                        _webView.CoreWebView2.Navigate(e.Uri);
                    }
                };
                _webView.CoreWebView2.NavigationStarting += (_, e) => CheckRedirectUrl(e.Uri);
                _webView.CoreWebView2.SourceChanged += (_, _) => CheckRedirectUrl(_webView.CoreWebView2.Source);
                _webView.CoreWebView2.NavigationCompleted += async (_, _) =>
                {
                    string currentSource = _webView.CoreWebView2.Source ?? "";
                    CheckRedirectUrl(currentSource);
                    if (_mode == "vk" && !_finished && !_capturingVk &&
                        currentSource.Contains("/blank.html", StringComparison.OrdinalIgnoreCase))
                    {
                        try
                        {
                            string hrefJson = await _webView.CoreWebView2.ExecuteScriptAsync("window.location.href");
                            string? href = JsonSerializer.Deserialize<string>(hrefJson);
                            CheckRedirectUrl(href);
                        }
                        catch { }
                    }
                    if (_mode == "youtube" && !_finished)
                    {
                        await CheckIfYouTubeSignedInHintAsync();
                    }
                };

                _webView.CoreWebView2.Navigate(GetStartUrl());
            }
            catch (Exception ex)
            {
                _statusLabel.Text = "Ошибка WebView2: " + ex.Message;
            }
        }

        private void ResetCookiesAndReload()
        {
            try
            {
                if (_webView.CoreWebView2 == null) return;
                _webView.CoreWebView2.CookieManager.DeleteAllCookies();
                _statusLabel.Text = "Сессия очищена — войдите заново (можно по QR-коду)";
                _webView.CoreWebView2.Navigate(GetStartUrl());
            }
            catch (Exception ex)
            {
                _statusLabel.Text = "Ошибка сброса сессии: " + ex.Message;
            }
        }

        private void CheckRedirectUrl(string? url)
        {
            if (_finished || _capturingVk || string.IsNullOrEmpty(url) || _mode == "youtube") return;
            if (_mode == "vk")
            {
                // Строго ждём финальный OAuth-редирект на blank.html#access_token=...,
                // игнорируя промежуточные query-параметры ?/&access_token= на id.vk.com и login.vk.com!
                int hashIdx = url.IndexOf('#');
                if (url.Contains("/blank.html", StringComparison.OrdinalIgnoreCase) &&
                    hashIdx >= 0 &&
                    url.AsSpan(hashIdx).Contains("access_token=", StringComparison.OrdinalIgnoreCase))
                {
                    _capturingVk = true;
                    _ = CaptureVkTokenAndCookiesAsync(url);
                }
                return;
            }

            int yaHash = url.IndexOf('#');
            if (yaHash >= 0 && url.AsSpan(yaHash).Contains("access_token=", StringComparison.OrdinalIgnoreCase))
            {
                CompleteWithResult(url);
            }
        }

        private async Task CaptureVkTokenAndCookiesAsync(string redirectUrl)
        {
            try
            {
                var list = new List<VkCookieDto>();
                var seen = new HashSet<string>(StringComparer.Ordinal);
                if (_webView.CoreWebView2 != null)
                {
                    foreach (string origin in VkCookieOrigins)
                    {
                        try
                        {
                            var cookies = await _webView.CoreWebView2.CookieManager.GetCookiesAsync(origin);
                            foreach (var c in cookies)
                            {
                                if (string.IsNullOrEmpty(c.Name) || string.IsNullOrEmpty(c.Value)) continue;
                                string key = $"{c.Domain}|{c.Path}|{c.Name}";
                                if (seen.Add(key))
                                {
                                    list.Add(new VkCookieDto(
                                        c.Domain ?? ".vk.com",
                                        string.IsNullOrEmpty(c.Path) ? "/" : c.Path,
                                        c.Name,
                                        c.Value,
                                        c.IsSecure
                                    ));
                                }
                            }
                        }
                        catch { }
                    }
                }
                var payload = new VkAuthPayload(redirectUrl, list);
                string json = JsonSerializer.Serialize(payload, JsonOpts);
                CompleteWithResult(json);
            }
            catch
            {
                // На случай ошибки чтения cookies всё равно отдаём полученный redirectUrl
                CompleteWithResult(redirectUrl);
            }
        }

        private async Task CheckIfYouTubeSignedInHintAsync()
        {
            try
            {
                var ytmCookies = await _webView.CoreWebView2.CookieManager.GetCookiesAsync("https://music.youtube.com");
                var ytCookies = await _webView.CoreWebView2.CookieManager.GetCookiesAsync("https://www.youtube.com");
                bool signedIn = ytmCookies.Concat(ytCookies)
                    .Any(c => c.Name == "SAPISID" || c.Name == "__Secure-1PAPISID" || c.Name == "__Secure-3PAPISID");
                if (signedIn)
                {
                    _statusLabel.Text = "Вход обнаружен! Нажмите «Передать cookies», чтобы сохранить их в моде.";
                }
            }
            catch { }
        }

        private async Task CaptureYouTubeCookiesAsync()
        {
            if (_finished) return;
            try
            {
                var googleCookies = await _webView.CoreWebView2.CookieManager.GetCookiesAsync("https://google.com");
                var ytCookies = await _webView.CoreWebView2.CookieManager.GetCookiesAsync("https://www.youtube.com");
                var ytmCookies = await _webView.CoreWebView2.CookieManager.GetCookiesAsync("https://music.youtube.com");

                var merged = new Dictionary<string, string>(StringComparer.Ordinal);
                foreach (var c in googleCookies)
                {
                    if (!string.IsNullOrEmpty(c.Name)) merged[c.Name] = c.Value ?? "";
                }
                foreach (var c in ytCookies)
                {
                    if (!string.IsNullOrEmpty(c.Name)) merged[c.Name] = c.Value ?? "";
                }
                foreach (var c in ytmCookies)
                {
                    if (!string.IsNullOrEmpty(c.Name)) merged[c.Name] = c.Value ?? "";
                }

                if (!merged.ContainsKey("SAPISID") &&
                    !merged.ContainsKey("__Secure-1PAPISID") &&
                    !merged.ContainsKey("__Secure-3PAPISID"))
                {
                    _statusLabel.Text = "Сначала войдите в аккаунт Google/YouTube Music (SAPISID не найден)";
                    return;
                }

                string header = string.Join("; ", merged.Select(kv => $"{kv.Key}={kv.Value}"));
                CompleteWithResult(header);
            }
            catch (Exception ex)
            {
                _statusLabel.Text = "Ошибка чтения cookies: " + ex.Message;
            }
        }

        private void CompleteWithResult(string result)
        {
            if (_finished) return;
            _finished = true;
            Succeeded = true;
            try
            {
                if (!string.IsNullOrEmpty(_outFile))
                {
                    var dir = Path.GetDirectoryName(_outFile);
                    if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
                    File.WriteAllText(_outFile, result, Utf8NoBom);
                }
                else
                {
                    Console.WriteLine(result);
                }
            }
            catch (Exception ex)
            {
                MessageBox.Show("Не удалось записать результат: " + ex.Message, "CustomDiscs AuthHelper");
                Succeeded = false;
            }
            Close();
        }
    }
}
