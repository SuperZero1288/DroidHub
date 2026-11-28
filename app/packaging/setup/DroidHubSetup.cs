// DroidHub's setup launcher. The setup itself is DroidHub, started with --setup, so it looks and moves exactly like the
// app. This launcher only gets it running: the app is a folder, and a download should be one file.
//
// Layout of the finished Setup.exe: [this program][ZIP of the app folder][8-byte ZIP offset][8-byte magic "DLSETUP1"].
//
// Built with the C# compiler that ships with Windows (.NET Framework 4), so packaging needs nothing extra.

using System;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Windows.Forms;

[assembly: AssemblyTitle("DroidHub Setup")]
[assembly: AssemblyProduct("DroidHub")]

static class DroidHubSetup
{
    const string Magic = "DLSETUP1";

    [STAThread]
    static int Main(string[] args)
    {
        Application.EnableVisualStyles();
        string self = Assembly.GetExecutingAssembly().Location;
        string work = Path.Combine(Path.GetTempPath(), "DroidHub-Setup-" + Guid.NewGuid().ToString("N").Substring(0, 12));
        bool quiet = Array.IndexOf(args, "--quiet") >= 0;
        try
        {
            Exception failure = null;
            if (quiet)
            {
                Extract(self, work, null);
            }
            else
            {
                using (var splash = new Splash())
                {
                    var worker = new Thread(() =>
                    {
                        try { Extract(self, work, splash.Report); }
                        catch (Exception e) { failure = e; }
                        splash.Finish();
                    });
                    worker.IsBackground = true;
                    splash.Shown += (s, e) => worker.Start();
                    Application.Run(splash);
                }
                if (failure != null) throw failure;
            }

            string app = Path.Combine(work, "DroidHub", "DroidHub.exe");
            var start = new ProcessStartInfo(app, "--setup " + string.Join(" ", Quote(args)))
            {
                UseShellExecute = false,
                WorkingDirectory = Path.GetDirectoryName(app),
            };
            using (var process = Process.Start(start))
            {
                process.WaitForExit();
                return process.ExitCode;
            }
        }
        catch (Exception e)
        {
            if (!quiet)
            {
                MessageBox.Show("DroidHub のセットアップを開始できませんでした。\nThe DroidHub setup couldn't start.\n\n" + e.Message,
                    "DroidHub Setup", MessageBoxButtons.OK, MessageBoxIcon.Error);
            }
            return 1;
        }
        finally
        {
            RemoveQuietly(work);
        }
    }

    static string[] Quote(string[] args)
    {
        var quoted = new string[args.Length];
        for (int i = 0; i < args.Length; i++)
        {
            // Only the setup's own flags are passed on. They never contain spaces or quotes.
            quoted[i] = args[i].Replace("\"", "");
        }
        return quoted;
    }

    static void Extract(string self, string work, Action<double> report)
    {
        using (var file = new FileStream(self, FileMode.Open, FileAccess.Read, FileShare.Read))
        {
            var trailer = new byte[16];
            file.Seek(-16, SeekOrigin.End);
            ReadFully(file, trailer);
            if (Encoding.ASCII.GetString(trailer, 8, 8) != Magic) throw new InvalidDataException("This setup file is incomplete. Download it again.");
            long offset = BitConverter.ToInt64(trailer, 0);
            long length = file.Length - 16 - offset;
            if (offset <= 0 || length <= 0) throw new InvalidDataException("This setup file is damaged. Download it again.");

            using (var zip = new ZipArchive(new Window(file, offset, length), ZipArchiveMode.Read))
            {
                string root = Path.GetFullPath(work) + Path.DirectorySeparatorChar;
                long total = 0, done = 0;
                foreach (var entry in zip.Entries) total += entry.Length;
                foreach (var entry in zip.Entries)
                {
                    string target = Path.GetFullPath(Path.Combine(work, entry.FullName));
                    if (!target.StartsWith(root, StringComparison.OrdinalIgnoreCase)) throw new InvalidDataException("Unsafe path in the setup: " + entry.FullName);
                    if (entry.FullName.EndsWith("/"))
                    {
                        Directory.CreateDirectory(target);
                        continue;
                    }
                    Directory.CreateDirectory(Path.GetDirectoryName(target));
                    entry.ExtractToFile(target, true);
                    done += entry.Length;
                    if (report != null && total > 0) report((double)done / total);
                }
            }
        }
    }

    static void ReadFully(Stream stream, byte[] buffer)
    {
        int read = 0;
        while (read < buffer.Length)
        {
            int n = stream.Read(buffer, read, buffer.Length - read);
            if (n <= 0) throw new EndOfStreamException();
            read += n;
        }
    }

    static void RemoveQuietly(string folder)
    {
        // The app has just ended, and Windows may hold its files a moment longer.
        for (int attempt = 0; attempt < 20 && Directory.Exists(folder); attempt++)
        {
            try { Directory.Delete(folder, true); }
            catch (IOException) { Thread.Sleep(250); }
            catch (UnauthorizedAccessException) { Thread.Sleep(250); }
        }
    }

    /** A read-only view of part of the file: the ZIP after this program. */
    sealed class Window : Stream
    {
        readonly Stream inner;
        readonly long start, length;
        long position;

        public Window(Stream inner, long start, long length) { this.inner = inner; this.start = start; this.length = length; }
        public override bool CanRead { get { return true; } }
        public override bool CanSeek { get { return true; } }
        public override bool CanWrite { get { return false; } }
        public override long Length { get { return length; } }
        public override long Position { get { return position; } set { position = value; } }
        public override void Flush() { }
        public override void SetLength(long value) { throw new NotSupportedException(); }
        public override void Write(byte[] buffer, int offset, int count) { throw new NotSupportedException(); }

        public override long Seek(long offset, SeekOrigin origin)
        {
            switch (origin)
            {
                case SeekOrigin.Begin: position = offset; break;
                case SeekOrigin.Current: position += offset; break;
                default: position = length + offset; break;
            }
            return position;
        }

        public override int Read(byte[] buffer, int offset, int count)
        {
            long left = length - position;
            if (left <= 0) return 0;
            if (count > left) count = (int)left;
            inner.Seek(start + position, SeekOrigin.Begin);
            int n = inner.Read(buffer, offset, count);
            position += n;
            return n;
        }
    }

    /**
     * Shown while the app unpacks: the app's colours, its rounded shape and a progress bar, so the first thing seen
     * already belongs to DroidHub. It follows the system's light or dark setting, as the app does by default.
     */
    sealed class Splash : Form
    {
        double progress;
        readonly bool dark;
        readonly Color surface, onSurface, muted, track, primary;

        public Splash()
        {
            dark = IsDarkMode();
            surface = dark ? Color.FromArgb(0x1B, 0x21, 0x1E) : Color.FromArgb(0xF6, 0xFB, 0xF6);
            onSurface = dark ? Color.FromArgb(0xDE, 0xE4, 0xDF) : Color.FromArgb(0x17, 0x1D, 0x1A);
            muted = dark ? Color.FromArgb(0xBF, 0xC9, 0xC2) : Color.FromArgb(0x3F, 0x49, 0x44);
            track = dark ? Color.FromArgb(0x30, 0x36, 0x33) : Color.FromArgb(0xDE, 0xE4, 0xDF);
            primary = dark ? Color.FromArgb(0x55, 0xDB, 0xAB) : Color.FromArgb(0x00, 0x6C, 0x51);

            AutoScaleMode = AutoScaleMode.Dpi;
            FormBorderStyle = FormBorderStyle.None;
            StartPosition = FormStartPosition.CenterScreen;
            ShowInTaskbar = true;
            Text = "DroidHub Setup";
            BackColor = surface;
            ClientSize = new Size(Scale(420), Scale(150));
            DoubleBuffered = true;
            try { Icon = Icon.ExtractAssociatedIcon(Assembly.GetExecutingAssembly().Location); } catch { }
            Region = new Region(Rounded(new Rectangle(0, 0, ClientSize.Width, ClientSize.Height), Scale(28)));
        }

        int Scale(int value) { using (var g = CreateGraphics()) return (int)(value * g.DpiX / 96f); }

        public void Report(double value)
        {
            progress = value;
            try { BeginInvoke((Action)Invalidate); } catch (InvalidOperationException) { }
        }

        public void Finish()
        {
            try { BeginInvoke((Action)Close); } catch (InvalidOperationException) { }
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.TextRenderingHint = System.Drawing.Text.TextRenderingHint.ClearTypeGridFit;
            int pad = Scale(32);
            using (var title = new Font("Segoe UI Semibold", 15f))
            using (var body = new Font("Segoe UI", 9.5f))
            using (var text = new SolidBrush(onSurface))
            using (var sub = new SolidBrush(muted))
            {
                g.DrawString("DroidHub", title, text, pad, Scale(26));
                g.DrawString("セットアップを準備しています… / Preparing the setup…", body, sub, pad, Scale(62));
            }
            var bar = new Rectangle(pad, Scale(104), ClientSize.Width - pad * 2, Scale(8));
            using (var trackBrush = new SolidBrush(track))
            using (var path = Rounded(bar, bar.Height))
                g.FillPath(trackBrush, path);
            int filled = (int)(bar.Width * Math.Max(0.02, Math.Min(1.0, progress)));
            if (filled > 0)
            {
                using (var fillBrush = new SolidBrush(primary))
                using (var path = Rounded(new Rectangle(bar.X, bar.Y, Math.Max(filled, bar.Height), bar.Height), bar.Height))
                    g.FillPath(fillBrush, path);
            }
        }

        static GraphicsPath Rounded(Rectangle r, int radius)
        {
            int d = Math.Min(radius, Math.Min(r.Width, r.Height));
            var path = new GraphicsPath();
            path.AddArc(r.X, r.Y, d, d, 180, 90);
            path.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            path.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            path.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            path.CloseFigure();
            return path;
        }

        static bool IsDarkMode()
        {
            try
            {
                using (var key = Microsoft.Win32.Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize"))
                {
                    var value = key == null ? null : key.GetValue("AppsUseLightTheme");
                    return value is int && (int)value == 0;
                }
            }
            catch { return false; }
        }
    }
}
