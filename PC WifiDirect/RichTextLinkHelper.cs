using System.Diagnostics;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Documents;
using System.Windows.Input;
using System.Windows.Media;

namespace TargetPC;

/// <summary>
/// Attached properties for read-only RichTextBox chat bubbles to render clickable URL hyperlinks
/// while preserving native WPF text selection, copy, and right-click context menus.
/// </summary>
public static partial class RichTextLinkHelper
{
    public static readonly DependencyProperty LinkTextProperty =
        DependencyProperty.RegisterAttached(
            "LinkText",
            typeof(string),
            typeof(RichTextLinkHelper),
            new PropertyMetadata(null, OnLinkPropertyChanged));

    public static readonly DependencyProperty LinkForegroundProperty =
        DependencyProperty.RegisterAttached(
            "LinkForeground",
            typeof(Brush),
            typeof(RichTextLinkHelper),
            new PropertyMetadata(new SolidColorBrush(Color.FromRgb(56, 189, 248)), OnLinkPropertyChanged));

    public static string? GetLinkText(DependencyObject obj) => (string?)obj.GetValue(LinkTextProperty);
    public static void SetLinkText(DependencyObject obj, string? value) => obj.SetValue(LinkTextProperty, value);

    public static Brush GetLinkForeground(DependencyObject obj) => (Brush)obj.GetValue(LinkForegroundProperty);
    public static void SetLinkForeground(DependencyObject obj, Brush value) => obj.SetValue(LinkForegroundProperty, value);

    [GeneratedRegex(@"((?:https?://|www\.)[^\s<>""']+)", RegexOptions.IgnoreCase)]
    private static partial Regex UrlRegex();

    private static void OnLinkPropertyChanged(DependencyObject d, DependencyPropertyChangedEventArgs e)
    {
        if (d is not RichTextBox rtb) return;

        var text = GetLinkText(rtb) ?? "";
        var linkBrush = GetLinkForeground(rtb);

        var doc = new FlowDocument
        {
            PagePadding = new Thickness(0),
            TextAlignment = TextAlignment.Left
        };
        var para = new Paragraph { Margin = new Thickness(0) };

        if (string.IsNullOrEmpty(text))
        {
            doc.Blocks.Add(para);
            rtb.Document = doc;
            return;
        }

        int lastIdx = 0;
        foreach (Match m in UrlRegex().Matches(text))
        {
            if (m.Index > lastIdx)
            {
                para.Inlines.Add(new Run(text.Substring(lastIdx, m.Index - lastIdx)));
            }

            var rawUrl = m.Value.TrimEnd('.', ',', ')', ']', ';', '!');
            var trailing = m.Value.Substring(rawUrl.Length);
            var navUrl = rawUrl.StartsWith("www.", StringComparison.OrdinalIgnoreCase)
                ? "https://" + rawUrl
                : rawUrl;

            var hyperlink = new Hyperlink(new Run(rawUrl))
            {
                Foreground = linkBrush,
                Cursor = Cursors.Hand,
                TextDecorations = TextDecorations.Underline
            };
            hyperlink.Click += (_, _) =>
            {
                try
                {
                    Process.Start(new ProcessStartInfo
                    {
                        FileName = navUrl,
                        UseShellExecute = true
                    });
                }
                catch { }
            };
            para.Inlines.Add(hyperlink);

            if (!string.IsNullOrEmpty(trailing))
            {
                para.Inlines.Add(new Run(trailing));
            }
            lastIdx = m.Index + m.Length;
        }

        if (lastIdx < text.Length)
        {
            para.Inlines.Add(new Run(text.Substring(lastIdx)));
        }

        doc.Blocks.Add(para);
        double maxLineW = 0;
        var typeface = new Typeface(rtb.FontFamily, rtb.FontStyle, rtb.FontWeight, rtb.FontStretch);
        double dpi = 1.0;
        try { dpi = VisualTreeHelper.GetDpi(rtb).PixelsPerDip; } catch { }
        foreach (var line in text.Split('\n'))
        {
            var ft = new FormattedText(
                line.Length == 0 ? " " : line,
                System.Globalization.CultureInfo.CurrentCulture,
                FlowDirection.LeftToRight,
                typeface,
                rtb.FontSize,
                Brushes.White,
                dpi);
            if (ft.WidthIncludingTrailingWhitespace > maxLineW)
                maxLineW = ft.WidthIncludingTrailingWhitespace;
        }
        double targetW = Math.Clamp(Math.Ceiling(maxLineW) + 10, 18, 420);
        rtb.Width = targetW;
        doc.PageWidth = targetW + 4;
        rtb.Document = doc;
    }
}
