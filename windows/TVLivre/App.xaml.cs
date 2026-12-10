/*
 * TV Livre para Windows.
 * Licensed under the GNU General Public License v3.0 or later.
 */
using System.Windows;

namespace TVLivre;

public partial class App : Application
{
    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);

        // Um erro inesperado mostra uma mensagem, em vez de fechar a app de repente.
        DispatcherUnhandledException += (_, args) =>
        {
            MessageBox.Show("Aconteceu um erro inesperado:\n\n" + args.Exception.Message, "TV Livre",
                MessageBoxButton.OK, MessageBoxImage.Warning);
            args.Handled = true;
        };

        var account = Store.LoadAccount();
        if (account == null)
        {
            var setup = new SetupWindow();
            if (setup.ShowDialog() != true || setup.Result == null)
            {
                Shutdown();
                return;
            }
            account = setup.Result;
        }

        var main = new TVLivre.MainWindow(account);
        MainWindow = main;
        ShutdownMode = ShutdownMode.OnMainWindowClose;
        main.Show();
    }
}
