using System.IO;
using System.Windows;
using System.Windows.Threading;

namespace TargetPC
{
    public partial class App : Application
    {
        public static string[] StartupArgs { get; private set; } = Array.Empty<string>();

        protected override void OnStartup(StartupEventArgs e)
        {
            base.OnStartup(e);
            StartupArgs = e.Args;

            DispatcherUnhandledException += OnDispatcherUnhandledException;
            AppDomain.CurrentDomain.UnhandledException += OnUnhandledException;
            TaskScheduler.UnobservedTaskException += (s, ev) =>
            {
                LogCrash(ev.Exception);
                ev.SetObserved();
            };

            Log("App started.");
        }

        private void OnDispatcherUnhandledException(object sender, DispatcherUnhandledExceptionEventArgs e)
        {
            LogCrash(e.Exception);
            MessageBox.Show($"TargetPC error:\n{e.Exception}", "TargetPC Notice",
                MessageBoxButton.OK, MessageBoxImage.Warning);
            e.Handled = true;
        }

        private void OnUnhandledException(object sender, UnhandledExceptionEventArgs e)
        {
            if (e.ExceptionObject is Exception ex)
            {
                LogCrash(ex);
            }
        }

        private static readonly object _logLock = new();

        public static void Log(string msg)
        {
            try
            {
                lock (_logLock)
                {
                    var file = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "app_debug.log");
                    File.AppendAllText(file, $"[{DateTime.Now:yyyy-MM-dd HH:mm:ss.fff}] {msg}\n");
                }
            }
            catch { }
        }

        public static void LogCrash(Exception ex)
        {
            Log($"EXCEPTION: {ex}");
        }
    }
}
