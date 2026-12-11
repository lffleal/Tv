/*
 * TV Livre para Windows.
 * Licensed under the GNU General Public License v3.0 or later.
 */
using System.Globalization;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace TVLivre;

public sealed class SavedAccount
{
    public string Server { get; set; } = "";
    public string Username { get; set; } = "";
    /// <summary>Palavra-passe cifrada com a conta do Windows (DPAPI), em Base64.</summary>
    public string PasswordProtected { get; set; } = "";
    public string Format { get; set; } = "ts";
}

public sealed class FavoriteRef
{
    public string StreamId { get; set; } = "";
    public string Name { get; set; } = "";
}

public sealed class AppState
{
    public string? LastStreamId { get; set; }
    public PictureMode Picture { get; set; } = PictureMode.Auto;
    public int Volume { get; set; } = 80;
    public bool Muted { get; set; }
}

/// <summary>Tudo o que a app guarda fica em %LOCALAPPDATA%\TVLivre.</summary>
public static class Store
{
    private static readonly string Dir = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "TVLivre");

    private static readonly JsonSerializerOptions Json = new() { WriteIndented = true };

    public static Account? LoadAccount()
    {
        var saved = Read<SavedAccount>("conta.json");
        if (saved == null || saved.Server.Length == 0) return null;
        try
        {
            var bytes = ProtectedData.Unprotect(Convert.FromBase64String(saved.PasswordProtected), null, DataProtectionScope.CurrentUser);
            return new Account(saved.Server, saved.Username, Encoding.UTF8.GetString(bytes), saved.Format);
        }
        catch { return null; }
    }

    public static void SaveAccount(Account a)
    {
        var bytes = ProtectedData.Protect(Encoding.UTF8.GetBytes(a.Password), null, DataProtectionScope.CurrentUser);
        Write("conta.json", new SavedAccount
        {
            Server = a.Server,
            Username = a.Username,
            PasswordProtected = Convert.ToBase64String(bytes),
            Format = a.Format,
        });
    }

    public static List<FavoriteRef> LoadFavorites() => Read<List<FavoriteRef>>("favoritos.json") ?? [];
    public static void SaveFavorites(List<FavoriteRef> list) => Write("favoritos.json", list);

    public static List<Channel> LoadChannels() => Read<List<Channel>>("canais.json") ?? [];
    public static void SaveChannels(List<Channel> list) => Write("canais.json", list);

    public static AppState LoadState() => Read<AppState>("estado.json") ?? new AppState();
    public static void SaveState(AppState s) => Write("estado.json", s);

    private static T? Read<T>(string file) where T : class
    {
        try
        {
            var path = Path.Combine(Dir, file);
            return File.Exists(path) ? JsonSerializer.Deserialize<T>(File.ReadAllText(path), Json) : null;
        }
        catch { return null; }
    }

    private static void Write<T>(string file, T value)
    {
        try
        {
            Directory.CreateDirectory(Dir);
            var path = Path.Combine(Dir, file);
            var tmp = path + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(value, Json));
            File.Move(tmp, path, overwrite: true);
        }
        catch { /* guardar é um extra; nunca deve fazer a app cair */ }
    }

    /// <summary>
    /// Nome "limpo" para reconhecer o mesmo canal quando o fornecedor o substitui por outro
    /// (novo número, mesmo nome): sem acentos, sem maiúsculas, sem marcas de qualidade.
    /// </summary>
    public static string NormalizeName(string name)
    {
        var decomposed = name.Normalize(NormalizationForm.FormD);
        var sb = new StringBuilder();
        foreach (var ch in decomposed)
        {
            if (CharUnicodeInfo.GetUnicodeCategory(ch) == UnicodeCategory.NonSpacingMark) continue;
            sb.Append(char.IsLetterOrDigit(ch) ? char.ToLowerInvariant(ch) : ' ');
        }
        var drop = new HashSet<string> { "hd", "fhd", "uhd", "sd", "4k", "hevc", "h265", "pt", "backup", "raw" };
        return string.Join(' ', sb.ToString().Split(' ', StringSplitOptions.RemoveEmptyEntries).Where(t => !drop.Contains(t)));
    }

    /// <summary>«PT| Sport TV 1 Full HD» e «PT: SPORT TV 1 LOW» dão ambos «sporttv1» (como no Android).</summary>
    public static string BaseChannelName(string raw)
    {
        var name = raw.ToLowerInvariant();
        var cut = name.IndexOfAny(['|', ':']);
        if (cut is >= 1 and <= 4) name = name[(cut + 1)..];
        var quality = new HashSet<string>
        {
            "hd", "fhd", "uhd", "4k", "hq", "lq", "low", "sd", "hevc", "h265", "h264", "full", "backup", "raw", "50fps", "60fps",
        };
        return string.Concat(System.Text.RegularExpressions.Regex.Split(name, @"[^\p{L}\p{N}]+")
            .Where(t => t.Length > 0 && !quality.Contains(t)));
    }

    /// <summary>Texto para pesquisa: sem acentos e em minúsculas.</summary>
    public static string Fold(string text)
    {
        var decomposed = text.Normalize(NormalizationForm.FormD);
        var sb = new StringBuilder(decomposed.Length);
        foreach (var ch in decomposed)
            if (CharUnicodeInfo.GetUnicodeCategory(ch) != UnicodeCategory.NonSpacingMark) sb.Append(char.ToLowerInvariant(ch));
        return sb.ToString();
    }
}
