/*
 * TV Livre para Windows.
 * Licensed under the GNU General Public License v3.0 or later.
 */
using System.Windows;
using System.Windows.Input;

namespace TVLivre;

/// <summary>Primeira vez: cola-se o link M3U, a app confirma a conta e guarda-a.</summary>
public partial class SetupWindow : Window
{
    public Account? Result { get; private set; }

    public SetupWindow()
    {
        InitializeComponent();
        Loaded += (_, _) =>
        {
            if (Clipboard.ContainsText() && XtreamLink.Parse(Clipboard.GetText()) != null)
                LinkBox.Text = Clipboard.GetText().Trim();
            LinkBox.Focus();
        };
    }

    private void LinkBox_KeyDown(object sender, KeyEventArgs e)
    {
        ErrorText.Visibility = Visibility.Collapsed;
    }

    private async void Enter_Click(object sender, RoutedEventArgs e)
    {
        var parsed = XtreamLink.Parse(LinkBox.Text);
        if (parsed == null)
        {
            ShowError("Isto não parece o link M3U da conta. Deve ter «get.php», «username=» e «password=».");
            return;
        }

        EnterButton.IsEnabled = false;
        EnterButton.Content = "A confirmar…";
        try
        {
            var account = await Xtream.AuthenticateAsync(parsed);
            Store.SaveAccount(account);
            Result = account;
            DialogResult = true;
        }
        catch (XtreamException ex)
        {
            ShowError(ex.Message);
        }
        catch (Exception ex)
        {
            ShowError("Não foi possível confirmar a conta: " + ex.Message);
        }
        finally
        {
            if (IsLoaded)
            {
                EnterButton.IsEnabled = true;
                EnterButton.Content = "Entrar";
            }
        }
    }

    private void Phone_Click(object sender, RoutedEventArgs e)
    {
        var pair = new PairWindow(PairMode.Receive) { Owner = this };
        if (pair.ShowDialog() == true && pair.Result != null)
        {
            Result = pair.Result;
            DialogResult = true;
        }
    }

    private void ShowError(string message)
    {
        ErrorText.Text = message;
        ErrorText.Visibility = Visibility.Visible;
    }
}
