/*
 * TV Livre para Windows.
 * Licensed under the GNU General Public License v3.0 or later.
 */
using System.Windows;

namespace TVLivre;

/// <summary>Mostra o código QR e os 6 números para trocar a conta com o telemóvel.</summary>
public partial class PairWindow : Window
{
    private readonly PairMode _mode;
    private readonly Func<string?>? _payload;
    private PairServer? _server;

    /// <summary>Só a receber: a conta confirmada e o tamanho de imagem que veio do telemóvel.</summary>
    public Account? Result { get; private set; }
    public PictureMode? ReceivedPicture { get; private set; }

    public PairWindow(PairMode mode, Func<string?>? payload = null)
    {
        _mode = mode;
        _payload = payload;
        InitializeComponent();

        if (mode == PairMode.Receive)
        {
            TitleText.Text = "Receber a conta do telemóvel";
            StepsText.Text =
                "1. No telemóvel, abre a TV Livre → Definições → «Enviar a conta para uma TV».\n" +
                "2. Lê este código QR com o telemóvel.\n" +
                "3. Escreve os 6 números.\n\n" +
                "A conta, os favoritos ★ e o tamanho da imagem passam para o computador.\n" +
                "Sem a app? Lê o código com a câmara e cola o link M3U na página que abre.";
        }
        else
        {
            TitleText.Text = "Enviar a conta para o telemóvel";
            StepsText.Text =
                "1. No telemóvel, abre a TV Livre → Definições → «Trocar conta com a TV».\n" +
                "2. Lê este código QR com o telemóvel.\n" +
                "3. Escreve os 6 números.\n\n" +
                "O telemóvel fica com a conta, os favoritos ★ e o tamanho da imagem deste computador.";
        }

        Loaded += (_, _) => StartServer();
        Closed += (_, _) => _server?.Dispose();
    }

    private void StartServer()
    {
        _server?.Dispose();
        _server = PairServer.Start(_mode, _payload, out var error);
        if (_server == null)
        {
            QrImage.Source = null;
            CodeText.Text = "—";
            AddressText.Text = "";
            StatusText.Text = error;
            return;
        }

        QrImage.Source = PairServer.QrImage(_server.Url);
        CodeText.Text = $"{_server.Code[..3]} {_server.Code[3..]}";
        AddressText.Text = "Endereço: " + _server.Address;
        StatusText.Text = "À espera do telemóvel…";

        var server = _server;
        server.Failed += reason => Dispatcher.InvokeAsync(() =>
        {
            if (server == _server) StatusText.Text = reason;
        });
        server.Exported += () => Dispatcher.InvokeAsync(async () =>
        {
            StatusText.Text = "Enviado! O telemóvel já tem a conta, os favoritos e o tamanho da imagem.";
            await Task.Delay(2500);
            if (IsLoaded) DialogResult = true;
        });
        server.Received += received => Dispatcher.InvokeAsync(() => ApplyAsync(received));
    }

    private async Task ApplyAsync(ReceivedAccount received)
    {
        StatusText.Text = "Recebido. A confirmar a conta…";
        try
        {
            var (account, picture) = await Transfer.ApplyAsync(received);
            Result = account;
            ReceivedPicture = picture;
            if (IsLoaded) DialogResult = true;
        }
        catch (Exception ex)
        {
            // Mostra o erro e prepara logo um código novo para tentar outra vez.
            StartServer();
            StatusText.Text = "A conta que chegou não funcionou: " + ex.Message + " Podes tentar de novo com o código novo.";
        }
    }

    private void Close_Click(object sender, RoutedEventArgs e) => Close();
}
