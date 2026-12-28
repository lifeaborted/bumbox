using System;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace CustomDiscs.AuthHelper;

static class Program
{
    private const string VkAuthUrl =
        "https://oauth.vk.com/authorize?client_id=6287487&display=page&redirect_uri=https://oauth.vk.com/blank.html&scope=audio,offline&response_type=token&v=5.131";
    private const string YandexAuthUrl =
        "https://oauth.yandex.ru/authorize?response_type=token&client_id=23cabbbdc6cd418abb4b39c32c41195d";
    private const string YouTubeUrl = "https://www.youtube.com/";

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

    private sealed class AuthForm : Form
    {
        private readonly string _mode;
        private readonly string _outFile;
        private readonly WebView2 _webView;
        private readonly Label _statusLabel;
        private readonly Button _captureBtn;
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
                _ => "CustomDiscs — Вход в VK (6287487)"
            };
            Width = 900;
            Height = 680;
            StartPosition = FormStartPosition.CenterScreen;

            var topBar = new Panel { Dock = DockStyle.Top, Height = 38, Padding = new Padding(8, 6, 8, 6) };
            _statusLabel = new Label
            {
                Dock = DockStyle.Fill,
                TextAlign = System.Drawing.ContentAlignment.MiddleLeft,
                Text = mode == "youtube"
                    ? "Войдите в аккаунт YouTube и нажмите «Передать cookies»"
                    : "Войдите в аккаунт — окно закроется автоматически после получения токена"
            };
            _captureBtn = new Button
            {
                Dock = DockStyle.Right,
                Width = 170,
                Text = "Передать cookies",
                Visible = mode == "youtube"
            };
            _captureBtn.Click += async (_, _) => await CaptureYouTubeCookiesAsync();
            topBar.Controls.Add(_statusLabel);
            topBar.Controls.Add(_captureBtn);

            _webView = new WebView2 { Dock = DockStyle.Fill };
            Controls.Add(_webView);
            Controls.Add(topBar);

            Load += async (_, _) => await InitWebViewAsync();
        }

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

                _webView.CoreWebView2.NavigationStarting += (_, e) => CheckRedirectUrl(e.Uri);
                _webView.CoreWebView2.SourceChanged += (_, _) => CheckRedirectUrl(_webView.CoreWebView2.Source);
                _webView.CoreWebView2.NavigationCompleted += async (_, _) =>
                {
                    CheckRedirectUrl(_webView.CoreWebView2.Source);
                    if (_mode == "youtube" && !_finished)
                    {
                        await CheckIfYouTubeSignedInHintAsync();
                    }
                };

                string startUrl = _mode switch
                {
                    "yandex" => YandexAuthUrl,
                    "youtube" => YouTubeUrl,
                    _ => VkAuthUrl
                };
                _webView.CoreWebView2.Navigate(startUrl);
            }
            catch (Exception ex)
            {
                _statusLabel.Text = "Ошибка WebView2: " + ex.Message;
            }
        }

        private void CheckRedirectUrl(string? url)
        {
            if (_finished || string.IsNullOrEmpty(url) || _mode == "youtube") return;
            if (url.Contains("access_token=", StringComparison.OrdinalIgnoreCase))
            {
                CompleteWithResult(url);
            }
        }

        private async Task CheckIfYouTubeSignedInHintAsync()
        {
            try
            {
                var cookies = await _webView.CoreWebView2.CookieManager.GetCookiesAsync("https://www.youtube.com");
                bool signedIn = cookies.Any(c => c.Name == "SAPISID" || c.Name == "__Secure-3PAPISID");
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
                var ytCookies = await _webView.CoreWebView2.CookieManager.GetCookiesAsync("https://www.youtube.com");
                var googleCookies = await _webView.CoreWebView2.CookieManager.GetCookiesAsync("https://google.com");

                var merged = new System.Collections.Generic.Dictionary<string, string>(StringComparer.Ordinal);
                foreach (var c in googleCookies)
                {
                    if (!string.IsNullOrEmpty(c.Name)) merged[c.Name] = c.Value ?? "";
                }
                foreach (var c in ytCookies)
                {
                    if (!string.IsNullOrEmpty(c.Name)) merged[c.Name] = c.Value ?? "";
                }

                if (!merged.ContainsKey("SAPISID") && !merged.ContainsKey("__Secure-3PAPISID"))
                {
                    _statusLabel.Text = "Сначала войдите в аккаунт Google/YouTube (SAPISID не найден)";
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
                    File.WriteAllText(_outFile, result, Encoding.UTF8);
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
