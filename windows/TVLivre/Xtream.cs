/*
 * TV Livre para Windows.
 * Licensed under the GNU General Public License v3.0 or later.
 */
using System.Globalization;
using System.Net.Http;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace TVLivre;

/// <summary>A conta Xtream: servidor, utilizador e palavra-passe, tirados do link M3U.</summary>
public sealed record Account(string Server, string Username, string Password, string Format = "ts");

public sealed class Channel
{
    public string StreamId { get; set; } = "";
    public string Name { get; set; } = "";
    public int Number { get; set; }
    public string? LogoUrl { get; set; }
    public bool HasArchive { get; set; }
    public int ArchiveDays { get; set; }
    public string? EpgChannelId { get; set; }
}

public sealed record Programme(
    string Title,
    string? Description,
    DateTimeOffset Start,
    DateTimeOffset End,
    string? ServerStart,
    bool HasArchive)
{
    public int DurationMinutes => Math.Max(1, (int)Math.Round((End - Start).TotalMinutes));
}

public static class XtreamLink
{
    /// <summary>
    /// Reconhece o link M3U da conta (".../get.php?username=…&amp;password=…") e separa-o em
    /// servidor, utilizador e palavra-passe. Devolve null para qualquer outra coisa.
    /// </summary>
    public static Account? Parse(string raw)
    {
        var text = (raw ?? "").Trim();
        if (text.Length == 0) return null;
        if (!text.StartsWith("http://", StringComparison.OrdinalIgnoreCase) &&
            !text.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
            text = "http://" + text;
        if (!Uri.TryCreate(text, UriKind.Absolute, out var uri)) return null;

        string? user = null, pass = null;
        foreach (var part in uri.Query.TrimStart('?').Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var eq = part.IndexOf('=');
            if (eq <= 0) continue;
            var key = Uri.UnescapeDataString(part[..eq]);
            var value = Uri.UnescapeDataString(part[(eq + 1)..].Replace('+', ' '));
            if (key.Equals("username", StringComparison.OrdinalIgnoreCase)) user = value;
            else if (key.Equals("password", StringComparison.OrdinalIgnoreCase)) pass = value;
        }
        if (string.IsNullOrWhiteSpace(user) || string.IsNullOrWhiteSpace(pass)) return null;

        string server;
        var cut = text.IndexOf("/get.php", StringComparison.OrdinalIgnoreCase);
        if (cut < 0) cut = text.IndexOf("/player_api.php", StringComparison.OrdinalIgnoreCase);
        server = cut > 0 ? text[..cut] : uri.GetLeftPart(UriPartial.Authority);
        return new Account(server.TrimEnd('/'), user.Trim(), pass.Trim());
    }
}

public class XtreamException(string message) : Exception(message);

/// <summary>O endereço é https mas o servidor só fala http.</summary>
public sealed class TlsException() : XtreamException("O servidor não aceita ligações seguras (https).");

/// <summary>
/// Cliente da "player API" Xtream. Tal como na app Android, lê o JSON com cuidado: cada painel
/// devolve os mesmos campos como número, texto, vazio ou null.
/// </summary>
public static class Xtream
{
    // O mesmo User-Agent da app Android, que o fornecedor já aceita.
    public const string UserAgent = "OpenTV/0.1 (Android)";

    private static readonly HttpClient Http = CreateClient();

    private static HttpClient CreateClient()
    {
        var client = new HttpClient(new HttpClientHandler { AutomaticDecompression = System.Net.DecompressionMethods.All })
        {
            Timeout = TimeSpan.FromSeconds(25),
        };
        client.DefaultRequestHeaders.UserAgent.ParseAdd(UserAgent);
        return client;
    }

    /// <summary>
    /// Confirma a conta e escolhe o formato de vídeo (MPEG-TS se o painel deixar). Se o link vier
    /// com https e o servidor só aceitar http, troca sozinho para http (como a app Android).
    /// </summary>
    public static async Task<Account> AuthenticateAsync(Account account)
    {
        try
        {
            return await AuthenticateOnceAsync(account);
        }
        catch (TlsException)
        {
            return await AuthenticateOnceAsync(account with { Server = "http://" + account.Server["https://".Length..] });
        }
    }

    private static async Task<Account> AuthenticateOnceAsync(Account account)
    {
        using var doc = await GetJsonAsync(account, null);
        if (doc.RootElement.ValueKind != JsonValueKind.Object ||
            !doc.RootElement.TryGetProperty("user_info", out var info) || info.ValueKind != JsonValueKind.Object)
            throw new XtreamException("O servidor não devolveu os dados da conta. Confirma o link.");

        if (Int(info, "auth") == 0)
            throw new XtreamException("O servidor recusou o utilizador ou a palavra-passe.");
        var status = Str(info, "status");
        if (status != null && !status.Equals("Active", StringComparison.OrdinalIgnoreCase))
            throw new XtreamException($"A conta está «{status}».");

        var format = "ts";
        if (info.TryGetProperty("allowed_output_formats", out var formats) && formats.ValueKind == JsonValueKind.Array)
        {
            var list = formats.EnumerateArray().Select(f => f.ToString().ToLowerInvariant()).ToList();
            if (list.Count > 0 && !list.Contains("ts") && list.Contains("m3u8")) format = "m3u8";
        }
        return account with { Format = format };
    }

    public static async Task<List<Channel>> LiveStreamsAsync(Account account)
    {
        using var doc = await GetJsonAsync(account, "get_live_streams");
        var result = new List<Channel>();
        if (doc.RootElement.ValueKind != JsonValueKind.Array) return result;
        var index = 0;
        foreach (var obj in doc.RootElement.EnumerateArray())
        {
            index++;
            if (obj.ValueKind != JsonValueKind.Object) continue;
            var id = Str(obj, "stream_id");
            var name = Str(obj, "name");
            if (id == null || name == null) continue;
            result.Add(new Channel
            {
                StreamId = id,
                Name = name.Trim(),
                Number = Int(obj, "num") ?? index,
                LogoUrl = Str(obj, "stream_icon") is { } logo && logo.StartsWith("http", StringComparison.OrdinalIgnoreCase) ? logo : null,
                HasArchive = Int(obj, "tv_archive") == 1,
                EpgChannelId = Str(obj, "epg_channel_id"),
                ArchiveDays = Int(obj, "tv_archive_duration") ?? 0,
            });
        }
        return result.OrderBy(c => c.Number).ToList();
    }

    /// <summary>O que está a dar agora e a seguir (get_short_epg). Leve: poucas centenas de bytes.</summary>
    public static async Task<List<Programme>> ShortEpgAsync(Account account, string streamId, int limit = 4)
    {
        try
        {
            using var doc = await GetJsonAsync(account, "get_short_epg", $"&stream_id={streamId}&limit={limit}");
            return ParseListings(doc.RootElement);
        }
        catch { return []; }
    }

    /// <summary>A grelha completa de um canal, incluindo o que já deu e está em arquivo.</summary>
    public static async Task<List<Programme>> ListingsAsync(Account account, string streamId)
    {
        try
        {
            using var doc = await GetJsonAsync(account, "get_simple_data_table", $"&stream_id={streamId}");
            return ParseListings(doc.RootElement);
        }
        catch { return []; }
    }

    public static string LiveUrl(Account a, string streamId) =>
        $"{a.Server}/live/{a.Username}/{a.Password}/{streamId}.{a.Format}";

    /// <summary>
    /// Link «para trás». Usa a hora de início tal como o servidor a escreve (no fuso dele), para
    /// nunca falhar por uma hora quando o servidor está noutro fuso; senão, a hora local.
    /// </summary>
    public static string CatchupUrl(Account a, string streamId, Programme p)
    {
        string stamp;
        var match = p.ServerStart == null ? null : Regex.Match(p.ServerStart, @"(\d{4}-\d{2}-\d{2})[ T](\d{2}):(\d{2})");
        if (match is { Success: true })
            stamp = $"{match.Groups[1].Value}:{match.Groups[2].Value}-{match.Groups[3].Value}";
        else
            stamp = p.Start.ToLocalTime().ToString("yyyy-MM-dd:HH-mm", CultureInfo.InvariantCulture);
        return $"{a.Server}/timeshift/{a.Username}/{a.Password}/{p.DurationMinutes}/{stamp}/{streamId}.ts";
    }

    // ---- Plumbing ------------------------------------------------------------------------

    private static async Task<JsonDocument> GetJsonAsync(Account a, string? action, string extra = "")
    {
        var url = $"{a.Server}/player_api.php?username={Uri.EscapeDataString(a.Username)}&password={Uri.EscapeDataString(a.Password)}";
        if (action != null) url += "&action=" + action;
        url += extra;

        HttpResponseMessage response;
        try
        {
            response = await Http.GetAsync(url).ConfigureAwait(false);
        }
        catch (TaskCanceledException)
        {
            throw new XtreamException("O servidor demorou demasiado a responder.");
        }
        catch (HttpRequestException e) when (a.Server.StartsWith("https://", StringComparison.OrdinalIgnoreCase) &&
                                             (e.HttpRequestError == HttpRequestError.SecureConnectionError ||
                                              e.InnerException is System.Security.Authentication.AuthenticationException))
        {
            throw new TlsException();
        }
        catch (HttpRequestException e)
        {
            throw new XtreamException("Não foi possível ligar ao servidor: " + e.Message);
        }

        using (response)
        {
            var code = (int)response.StatusCode;
            if (!response.IsSuccessStatusCode)
                throw new XtreamException(code switch
                {
                    401 or 403 => $"O servidor recusou o pedido (HTTP {code}). Confirma o link da conta.",
                    404 => "Não há API Xtream nesse endereço (HTTP 404).",
                    429 => "O servidor está a limitar pedidos (HTTP 429). Tenta daqui a pouco.",
                    >= 500 => $"O servidor do fornecedor está com problemas (HTTP {code}).",
                    _ => $"O servidor respondeu com HTTP {code}.",
                });
            var text = await response.Content.ReadAsStringAsync().ConfigureAwait(false);
            if (string.IsNullOrWhiteSpace(text)) throw new XtreamException("O servidor devolveu uma resposta vazia.");
            try
            {
                return JsonDocument.Parse(text);
            }
            catch (JsonException)
            {
                throw new XtreamException("O servidor respondeu com algo que não é uma lista de canais. Confirma o link.");
            }
        }
    }

    private static List<Programme> ParseListings(JsonElement root)
    {
        var listings = root;
        if (root.ValueKind == JsonValueKind.Object && root.TryGetProperty("epg_listings", out var l)) listings = l;
        var result = new List<Programme>();
        if (listings.ValueKind != JsonValueKind.Array) return result;

        foreach (var obj in listings.EnumerateArray())
        {
            if (obj.ValueKind != JsonValueKind.Object) continue;
            var start = Long(obj, "start_timestamp");
            var end = Long(obj, "stop_timestamp") ?? Long(obj, "end_timestamp");
            if (start == null || end == null || end <= start) continue;
            var title = Decode(Str(obj, "title"));
            if (title == null) continue;
            result.Add(new Programme(
                title,
                Decode(Str(obj, "description")),
                DateTimeOffset.FromUnixTimeSeconds(start.Value),
                DateTimeOffset.FromUnixTimeSeconds(end.Value),
                Str(obj, "start"),
                Int(obj, "has_archive") == 1));
        }

        // Alguns painéis repetem o mesmo programa vindo de duas grelhas.
        return result
            .GroupBy(p => (p.Title.Trim().ToLowerInvariant(), p.Start.ToUnixTimeSeconds() / 300))
            .Select(g => g.First())
            .OrderBy(p => p.Start)
            .ToList();
    }

    /// <summary>Os títulos vêm em Base64 na maioria dos painéis; nalguns vêm em texto simples.</summary>
    private static string? Decode(string? raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return null;
        string text = raw;
        try
        {
            var bytes = Convert.FromBase64String(raw);
            var decoded = new UTF8Encoding(false, true).GetString(bytes);
            if (!string.IsNullOrWhiteSpace(decoded)) text = decoded;
        }
        catch { /* não era Base64 */ }
        text = text.Trim();
        return text.Length == 0 ? null : text;
    }

    private static string? Str(JsonElement obj, string name)
    {
        if (!obj.TryGetProperty(name, out var v)) return null;
        var s = v.ValueKind switch
        {
            JsonValueKind.String => v.GetString(),
            JsonValueKind.Number => v.GetRawText(),
            JsonValueKind.True => "1",
            JsonValueKind.False => "0",
            _ => null,
        };
        return string.IsNullOrEmpty(s) || s == "null" ? null : s;
    }

    private static long? Long(JsonElement obj, string name)
    {
        var s = Str(obj, name);
        if (s == null) return null;
        var dot = s.IndexOf('.');
        if (dot >= 0) s = s[..dot];
        return long.TryParse(s, NumberStyles.Integer, CultureInfo.InvariantCulture, out var n) ? n : null;
    }

    private static int? Int(JsonElement obj, string name)
    {
        var n = Long(obj, name);
        return n is >= int.MinValue and <= int.MaxValue ? (int)n.Value : null;
    }
}
