/*
 * TV Livre para Windows.
 * Licensed under the GNU General Public License v3.0 or later.
 */
using System.ComponentModel;
using System.Runtime.CompilerServices;

namespace TVLivre;

/// <summary>Tamanhos de imagem, como na app Android.</summary>
public enum PictureMode { Auto, Fit, Fill, Ratio16x9, Ratio4x3 }

public static class PictureModes
{
    public static readonly PictureMode[] Cycle =
        [PictureMode.Auto, PictureMode.Fit, PictureMode.Fill, PictureMode.Ratio16x9, PictureMode.Ratio4x3];

    public static PictureMode Next(PictureMode m) => Cycle[(Array.IndexOf(Cycle, m) + 1) % Cycle.Length];

    public static string Label(PictureMode m) => m switch
    {
        PictureMode.Fit => "Ajustar",
        PictureMode.Fill => "Preencher",
        PictureMode.Ratio16x9 => "16:9",
        PictureMode.Ratio4x3 => "4:3",
        _ => "Automático",
    };

    /// <summary>
    /// Automático: preenche quando isso só corta uma tira fina (até 20 % da imagem); senão ajusta,
    /// para nunca cortar o resultado ou o logótipo do canal.
    /// </summary>
    public static bool AutoFills(double viewW, double viewH, uint videoW, uint videoH)
    {
        if (viewW <= 0 || viewH <= 0 || videoW == 0 || videoH == 0) return false;
        var screen = viewW / viewH;
        var video = (double)videoW / videoH;
        var crop = 1 - Math.Min(screen, video) / Math.Max(screen, video);
        return crop <= 0.20;
    }
}

public abstract class Notifier : INotifyPropertyChanged
{
    public event PropertyChangedEventHandler? PropertyChanged;
    protected void Raise([CallerMemberName] string? name = null) => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
}

public sealed class ChannelItem(Channel channel) : Notifier
{
    public Channel Channel { get; } = channel;
    public string Name => Channel.Name;
    public string NumberText => Channel.Number.ToString();
    public string? LogoUrl => Channel.LogoUrl;
    /// <summary>
    /// O canal onde está a gravação do «para trás»: o próprio, ou outra cópia gravada dele
    /// (o fornecedor costuma gravar só a «HD», não a «LOW» nem a «Full HD»).
    /// </summary>
    public Channel? ArchiveSource { get; set; }
    public bool HasArchive => ArchiveSource != null;
    public string SearchKey { get; } = Store.Fold(channel.Name);

    private bool _favorite;
    public bool IsFavorite
    {
        get => _favorite;
        set { if (_favorite != value) { _favorite = value; Raise(); Raise(nameof(StarText)); } }
    }

    public string StarText => IsFavorite ? "★" : "☆";

    private bool _playing;
    public bool IsPlaying
    {
        get => _playing;
        set { if (_playing != value) { _playing = value; Raise(); } }
    }
}

/// <summary>Uma linha do painel «Para trás»: ou o cabeçalho de um dia, ou um programa.</summary>
public sealed class CatchupRow
{
    public bool IsHeader { get; init; }
    public string Text { get; init; } = "";
    public string Time { get; init; } = "";
    public Programme? Programme { get; init; }
}
