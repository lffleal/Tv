/*
 * TV Livre para Windows.
 * Licensed under the GNU General Public License v3.0 or later.
 */
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Windows.Media.Imaging;
using QRCoder;

namespace TVLivre;

public enum PairMode
{
    /// <summary>O telemóvel envia a conta para o computador («Enviar a conta para uma TV»).</summary>
    Receive,
    /// <summary>O computador envia a conta para o telemóvel («Trocar conta com a TV»).</summary>
    Export,
}

public sealed record ReceivedAccount(Account Draft, List<string> Favorites, string? SettingsJson);

/// <summary>
/// O mesmo protocolo da app Android na TV: o computador mostra um código QR
/// (<c>http://ip:porta/?t=token</c>, com <c>&amp;m=export</c> para enviar) e 6 números; o
/// telemóvel lê o código, escreve os números e envia (ou recebe) a conta, os favoritos e as
/// definições. Só aceita a rede de casa, fecha ao fim de 5 códigos errados, de 10 minutos ou
/// logo que a troca acaba.
/// </summary>
public sealed class PairServer : IDisposable
{
    private const int MaxWrong = 5;
    private const int MaxBody = 32 * 1024;

    private readonly PairMode _mode;
    private readonly Func<string?>? _payload;
    private readonly TcpListener _listener;
    private readonly string _token;
    private readonly object _lock = new();
    private int _wrong;
    private volatile bool _running;

    public string Url { get; }
    public string Code { get; }
    public string Address { get; }

    /// <summary>Chamados fora do fio da janela.</summary>
    public event Action<ReceivedAccount>? Received;
    public event Action? Exported;
    public event Action<string>? Failed;

    private PairServer(PairMode mode, Func<string?>? payload, TcpListener listener, string host)
    {
        _mode = mode;
        _payload = payload;
        _listener = listener;
        _token = Convert.ToHexString(RandomNumberGenerator.GetBytes(24)).ToLowerInvariant();
        Code = RandomNumberGenerator.GetInt32(0, 1_000_000).ToString("D6");
        var port = ((IPEndPoint)listener.LocalEndpoint).Port;
        Address = $"{host}:{port}";
        Url = $"http://{host}:{port}/?t={_token}" + (mode == PairMode.Export ? "&m=export" : "");
    }

    /// <summary>Começa a ouvir. Devolve null e uma explicação se não for possível.</summary>
    public static PairServer? Start(PairMode mode, Func<string?>? payload, out string? error)
    {
        error = null;
        var host = LanAddress();
        if (host == null)
        {
            error = "Este computador não está ligado a nenhuma rede de casa (Wi-Fi ou cabo).";
            return null;
        }
        TcpListener listener;
        try
        {
            listener = new TcpListener(IPAddress.Any, 0);
            listener.Start();
        }
        catch (Exception e)
        {
            error = "Não foi possível preparar a ligação: " + e.Message;
            return null;
        }

        var server = new PairServer(mode, payload, listener, host) { _running = true };
        _ = server.AcceptLoopAsync();
        _ = server.ExpireAsync();
        return server;
    }

    public void Dispose()
    {
        _running = false;
        try { _listener.Stop(); } catch { }
    }

    private async Task ExpireAsync()
    {
        await Task.Delay(TimeSpan.FromMinutes(10));
        if (!_running) return;
        Dispose();
        Failed?.Invoke("O tempo acabou. Abre outra vez para mostrar um código novo.");
    }

    private async Task AcceptLoopAsync()
    {
        while (_running)
        {
            TcpClient client;
            try { client = await _listener.AcceptTcpClientAsync(); }
            catch { break; }
            _ = Task.Run(async () =>
            {
                using (client)
                {
                    try { await HandleAsync(client); } catch { /* um pedido estragado não fecha o resto */ }
                }
            });
        }
    }

    private async Task HandleAsync(TcpClient client)
    {
        var stream = client.GetStream();
        var remote = (client.Client.RemoteEndPoint as IPEndPoint)?.Address;
        if (remote == null || !IsPrivate(remote))
        {
            await WriteAsync(stream, "403 Forbidden", "text/plain", "Local network only.");
            return;
        }

        using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        var request = await ReadRequestAsync(stream, cts.Token);
        if (request == null) return;
        var (method, path, query, form) = request.Value;

        var supplied = query.GetValueOrDefault("t") ?? form.GetValueOrDefault("t") ?? "";
        if (!_running || !Same(supplied, _token))
        {
            await WriteAsync(stream, "404 Not Found", "text/plain", "Not found.");
            return;
        }

        if (_mode == PairMode.Export) await HandleExportAsync(stream, method, path, form);
        else await HandleReceiveAsync(stream, method, path, form);
    }

    // ---- O computador recebe a conta ---------------------------------------------------

    private async Task HandleReceiveAsync(Stream stream, string method, string path, Dictionary<string, string> form)
    {
        if (method != "POST" || !path.StartsWith("/submit", StringComparison.Ordinal))
        {
            await WriteAsync(stream, "200 OK", "text/html", Page.Form(_token, null));
            return;
        }

        if (!CodeMatches(form.GetValueOrDefault("code"), out var left))
        {
            await WriteAsync(stream, "200 OK", "text/html", left > 0
                ? Page.Form(_token, $"O código não é o que está no computador. Faltam {left} tentativas.<!-- {left} attempts left -->")
                : Page.Message("Demasiadas tentativas", "Abre outra vez o código QR no computador.<!-- 0 attempts left -->"));
            return;
        }

        var url = form.GetValueOrDefault("url")?.Trim() ?? "";
        var draft = XtreamLink.Parse(url);
        if (draft == null && url.Length > 0)
        {
            var user = form.GetValueOrDefault("username")?.Trim();
            var pass = form.GetValueOrDefault("password");
            if (!string.IsNullOrEmpty(user) && !string.IsNullOrEmpty(pass))
            {
                var server = url.StartsWith("http", StringComparison.OrdinalIgnoreCase) ? url : "http://" + url;
                draft = new Account(server.TrimEnd('/'), user, pass);
            }
        }
        if (draft == null)
        {
            await WriteAsync(stream, "200 OK", "text/html", Page.Form(_token, "Cola o link M3U completo da conta (com get.php, username e password)."));
            return;
        }

        // A app Android confirma o envio por esta frase («Sent to your TV»).
        await WriteAsync(stream, "200 OK", "text/html",
            Page.Message("Enviado para o computador", "Já podes pousar o telemóvel.<!-- Sent to your TV -->"));
        Dispose();

        var favs = (form.GetValueOrDefault("favs") ?? "")
            .Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
            .ToList();
        Received?.Invoke(new ReceivedAccount(draft, favs, form.GetValueOrDefault("settings")));
    }

    // ---- O computador envia a conta ----------------------------------------------------

    private async Task HandleExportAsync(Stream stream, string method, string path, Dictionary<string, string> form)
    {
        if (method != "POST" || !path.StartsWith("/export", StringComparison.Ordinal))
        {
            await WriteAsync(stream, "200 OK", "text/html",
                Page.Message("TV Livre", "Lê este código com a app TV Livre do telemóvel: Definições → Trocar conta com a TV."));
            return;
        }
        if (!CodeMatches(form.GetValueOrDefault("code"), out var left))
        {
            await WriteAsync(stream, "403 Forbidden", "application/json", $"{{\"error\":\"code\",\"left\":{left}}}");
            return;
        }
        var json = _payload?.Invoke();
        if (json == null)
        {
            await WriteAsync(stream, "409 Conflict", "application/json", "{\"error\":\"empty\"}");
            return;
        }
        await WriteAsync(stream, "200 OK", "application/json", json);
        Dispose();
        Exported?.Invoke();
    }

    private bool CodeMatches(string? supplied, out int left)
    {
        var digits = new string((supplied ?? "").Where(char.IsDigit).ToArray());
        lock (_lock)
        {
            if (Same(digits, Code))
            {
                left = MaxWrong - _wrong;
                return true;
            }
            _wrong++;
            left = Math.Max(0, MaxWrong - _wrong);
        }
        if (left == 0)
        {
            Dispose();
            Failed?.Invoke("Demasiados códigos errados. Abre outra vez para tentar de novo.");
        }
        return false;
    }

    // ---- HTTP mínimo -------------------------------------------------------------------

    private static async Task<(string method, string path, Dictionary<string, string> query, Dictionary<string, string> form)?>
        ReadRequestAsync(Stream stream, CancellationToken ct)
    {
        var buffer = new MemoryStream();
        var chunk = new byte[4096];
        int headerEnd = -1;
        while (headerEnd < 0 && buffer.Length < 16 * 1024)
        {
            var n = await stream.ReadAsync(chunk, ct);
            if (n <= 0) break;
            buffer.Write(chunk, 0, n);
            headerEnd = IndexOf(buffer.GetBuffer(), (int)buffer.Length, "\r\n\r\n"u8);
        }
        if (headerEnd < 0) return null;

        var data = buffer.ToArray();
        var lines = Encoding.ASCII.GetString(data, 0, headerEnd).Split("\r\n");
        var first = lines[0].Split(' ');
        if (first.Length < 2) return null;
        var method = first[0].ToUpperInvariant();
        var target = first[1];

        var length = 0;
        foreach (var line in lines.Skip(1))
        {
            var colon = line.IndexOf(':');
            if (colon > 0 && line[..colon].Trim().Equals("content-length", StringComparison.OrdinalIgnoreCase))
                int.TryParse(line[(colon + 1)..].Trim(), out length);
        }
        length = Math.Clamp(length, 0, MaxBody);

        var body = new MemoryStream();
        body.Write(data, headerEnd + 4, data.Length - headerEnd - 4);
        while (body.Length < length)
        {
            var n = await stream.ReadAsync(chunk, ct);
            if (n <= 0) break;
            body.Write(chunk, 0, n);
        }
        var bodyText = Encoding.UTF8.GetString(body.GetBuffer(), 0, (int)Math.Min(body.Length, length));

        var q = target.IndexOf('?');
        var path = q >= 0 ? target[..q] : target;
        var query = ParseForm(q >= 0 ? target[(q + 1)..] : "");
        return (method, path, query, ParseForm(bodyText));
    }

    private static int IndexOf(byte[] haystack, int length, ReadOnlySpan<byte> needle)
    {
        var index = haystack.AsSpan(0, length).IndexOf(needle);
        return index;
    }

    private static Dictionary<string, string> ParseForm(string text)
    {
        var result = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var part in text.Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var eq = part.IndexOf('=');
            var key = eq < 0 ? part : part[..eq];
            var value = eq < 0 ? "" : part[(eq + 1)..];
            try
            {
                result[Uri.UnescapeDataString(key.Replace('+', ' '))] = Uri.UnescapeDataString(value.Replace('+', ' '));
            }
            catch { /* par estragado */ }
        }
        return result;
    }

    private static async Task WriteAsync(Stream stream, string status, string type, string body)
    {
        var bytes = Encoding.UTF8.GetBytes(body);
        var head = Encoding.ASCII.GetBytes(
            $"HTTP/1.1 {status}\r\nContent-Type: {type}; charset=utf-8\r\nContent-Length: {bytes.Length}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n");
        await stream.WriteAsync(head);
        await stream.WriteAsync(bytes);
        await stream.FlushAsync();
    }

    private static bool Same(string a, string b)
    {
        var x = Encoding.UTF8.GetBytes(a);
        var y = Encoding.UTF8.GetBytes(b);
        return x.Length == y.Length && x.Length > 0 && CryptographicOperations.FixedTimeEquals(x, y);
    }

    // ---- Rede de casa ------------------------------------------------------------------

    public static bool IsPrivate(IPAddress address)
    {
        if (address.IsIPv4MappedToIPv6) address = address.MapToIPv4();
        if (address.AddressFamily == AddressFamily.InterNetworkV6)
            return IPAddress.IsLoopback(address) || address.IsIPv6LinkLocal || (address.GetAddressBytes()[0] & 0xFE) == 0xFC;
        var b = address.GetAddressBytes();
        return b[0] == 10 || b[0] == 127 ||
               (b[0] == 172 && b[1] >= 16 && b[1] <= 31) ||
               (b[0] == 192 && b[1] == 168) ||
               (b[0] == 169 && b[1] == 254);
    }

    /// <summary>O endereço deste computador na rede de casa (o da placa com acesso à internet).</summary>
    public static string? LanAddress()
    {
        try
        {
            static bool Virtual(NetworkInterface n)
            {
                var text = (n.Name + " " + n.Description).ToLowerInvariant();
                return new[] { "virtual", "hyper-v", "vmware", "vbox", "wsl", "vethernet", "bluetooth", "tap", "vpn" }
                    .Any(text.Contains);
            }

            var candidates =
                from n in NetworkInterface.GetAllNetworkInterfaces()
                where n.OperationalStatus == OperationalStatus.Up &&
                      n.NetworkInterfaceType != NetworkInterfaceType.Loopback &&
                      n.NetworkInterfaceType != NetworkInterfaceType.Tunnel
                let props = n.GetIPProperties()
                from a in props.UnicastAddresses
                where a.Address.AddressFamily == AddressFamily.InterNetwork &&
                      !IPAddress.IsLoopback(a.Address) && IsPrivate(a.Address)
                select new
                {
                    a.Address,
                    Gateway = props.GatewayAddresses.Any(g =>
                        g.Address.AddressFamily == AddressFamily.InterNetwork && !g.Address.Equals(IPAddress.Any)),
                    Virtual = Virtual(n),
                };

            return candidates
                .OrderByDescending(c => c.Gateway)
                .ThenBy(c => c.Virtual)
                .ThenBy(c => c.Address.ToString().StartsWith("169.254", StringComparison.Ordinal))
                .Select(c => c.Address.ToString())
                .FirstOrDefault();
        }
        catch { return null; }
    }

    public static BitmapImage QrImage(string text)
    {
        using var generator = new QRCodeGenerator();
        using var data = generator.CreateQrCode(text, QRCodeGenerator.ECCLevel.M);
        var png = new PngByteQRCode(data).GetGraphic(8);
        var image = new BitmapImage();
        using (var ms = new MemoryStream(png))
        {
            image.BeginInit();
            image.CacheOption = BitmapCacheOption.OnLoad;
            image.StreamSource = ms;
            image.EndInit();
        }
        image.Freeze();
        return image;
    }

    /// <summary>A página para quem abre o código QR com a câmara, sem a app.</summary>
    private static class Page
    {
        private const string Style =
            "body{font-family:system-ui,sans-serif;background:#0b1220;color:#f2f5fa;margin:0;padding:24px;max-width:520px}" +
            "h1{font-size:22px}label{display:block;margin:18px 0 6px;color:#9aa8c2}" +
            "textarea,input{width:100%;box-sizing:border-box;font-size:16px;padding:10px;border-radius:8px;border:1px solid #2a3a5e;background:#1a2642;color:#fff}" +
            "button{margin-top:20px;width:100%;padding:14px;font-size:17px;border:0;border-radius:8px;background:#2f7bf5;color:#fff}" +
            ".err{background:#5a1f28;padding:10px;border-radius:8px}";

        public static string Form(string token, string? error) =>
            "<!doctype html><html lang=\"pt\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
            $"<title>TV Livre</title><style>{Style}</style></head><body><h1>TV Livre no computador</h1>" +
            "<p>Cola o link M3U da tua conta e escreve os 6 números que aparecem no computador.</p>" +
            (error == null ? "" : $"<p class=\"err\">{error}</p>") +
            $"<form method=\"post\" action=\"/submit\"><input type=\"hidden\" name=\"t\" value=\"{token}\">" +
            "<label>Link M3U</label><textarea name=\"url\" rows=\"4\" required></textarea>" +
            "<label>Código do computador</label><input name=\"code\" inputmode=\"numeric\" maxlength=\"6\" autocomplete=\"off\" required>" +
            "<button>Enviar para o computador</button></form></body></html>";

        public static string Message(string title, string text) =>
            "<!doctype html><html lang=\"pt\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
            $"<title>{title}</title><style>{Style}</style></head><body><h1>{title}</h1><p>{text}</p></body></html>";
    }
}

/// <summary>Conta, favoritos e definições a ir e vir entre o computador e o telemóvel.</summary>
public static class Transfer
{
    private const string PictureKey = "tvlivre_picture_mode";

    /// <summary>Os números que a app Android usa para cada tamanho de imagem.</summary>
    public static int ToAndroid(PictureMode m) => m switch
    {
        PictureMode.Fit => 0,
        PictureMode.Fill => 4,
        PictureMode.Ratio16x9 => 100,
        PictureMode.Ratio4x3 => 101,
        _ => 103,
    };

    public static PictureMode? FromAndroid(int v) => v switch
    {
        0 => PictureMode.Fit,
        4 => PictureMode.Fill,
        100 => PictureMode.Ratio16x9,
        101 => PictureMode.Ratio4x3,
        103 => PictureMode.Auto,
        _ => null, // «Esticar» e «Original» não existem no Windows: fica como está
    };

    /// <summary>O mesmo JSON que a TV envia ao telemóvel.</summary>
    public static string ExportJson(Account account, IEnumerable<string> favorites, PictureMode picture) =>
        JsonSerializer.Serialize(new Dictionary<string, object>
        {
            ["kind"] = "xtream",
            ["name"] = "O meu fornecedor",
            ["url"] = account.Server,
            ["username"] = account.Username,
            ["password"] = account.Password,
            ["epg"] = "",
            ["favs"] = favorites.ToList(),
            ["settings"] = new Dictionary<string, object>
            {
                [PictureKey] = new Dictionary<string, object> { ["t"] = "i", ["v"] = ToAndroid(picture) },
            },
        });

    public static PictureMode? PictureFrom(string? settingsJson)
    {
        if (string.IsNullOrWhiteSpace(settingsJson)) return null;
        try
        {
            using var doc = JsonDocument.Parse(settingsJson);
            if (doc.RootElement.TryGetProperty(PictureKey, out var entry) &&
                entry.TryGetProperty("v", out var v) && v.TryGetInt32(out var n))
                return FromAndroid(n);
        }
        catch { }
        return null;
    }

    /// <summary>
    /// Confirma a conta recebida e guarda-a. Se vierem favoritos, passam a ser exatamente esses;
    /// o tamanho da imagem também vem do telemóvel.
    /// </summary>
    public static async Task<(Account account, PictureMode? picture)> ApplyAsync(ReceivedAccount received)
    {
        var account = await Xtream.AuthenticateAsync(received.Draft);
        Store.SaveAccount(account);
        if (received.Favorites.Count > 0)
            Store.SaveFavorites(received.Favorites.Select(id => new FavoriteRef { StreamId = id, Name = "" }).ToList());
        var picture = PictureFrom(received.SettingsJson);
        if (picture != null)
        {
            var state = Store.LoadState();
            state.Picture = picture.Value;
            Store.SaveState(state);
        }
        return (account, picture);
    }
}
