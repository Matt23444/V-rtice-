using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Linq;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Windows.Forms;

namespace Vortice
{
    /// <summary>
    /// Transmite la pantalla (y el audio del sistema) por la red local.
    /// Solo captura mientras hay alguien mirando; sin espectadores no gasta CPU.
    /// </summary>
    internal class PcStreamer
    {
        private readonly Config _cfg;
        private readonly SynchronizationContext _ui;
        private StreamServer _server;
        private Thread _capThread;
        private volatile bool _run;
        private LoopbackPcm _audio;
        private LiveHub _hub;
        private volatile Ffmpeg _ff;
        private System.Threading.Timer _supervisor;
        private Stopwatch _wanted;
        private readonly object _ffLock = new object();

        public bool Running { get; private set; }
        public string Url { get; private set; }
        public List<string> AllUrls { get; private set; }
        public event Action StateChanged;
        public event Action<string> Info;

        public PcStreamer(Config cfg)
        {
            _cfg = cfg;
            _ui = SynchronizationContext.Current;
            AllUrls = new List<string>();
        }

        private void Raise() { var h = StateChanged; if (h != null) h(); }
        private void Say(string m) { var h = Info; if (h != null) h(m); }
        private void Post(Action a) { if (_ui != null) _ui.Post(_ => a(), null); else a(); }

        public void Toggle() { if (Running) Stop(); else Start(); }

        public void Start()
        {
            if (Running) return;
            try
            {
                var ips = LocalIps();
                if (ips.Count == 0) throw new InvalidOperationException("Conéctate a una red Wi-Fi o a una red local");

                _audio = _cfg.StreamAudio ? LoopbackPcm.Start(OnAudio) : null;
                bool audio = _audio != null;
                string key = RandomKey();
                string html = ReadViewer();
                _server = new StreamServer(html, key, audio, audio ? _audio.Rate : 44100, 2);
                _hub = _cfg.H264 && Ffmpeg.Available ? new LiveHub() : null;
                var size = FfmpegArgs.Scaled(_cfg.StreamRes);
                _server.Hub = _hub;
                _server.Width = size.Width;
                _server.Height = size.Height;
                _server.Fps = _cfg.StreamFps;
                _server.LiveWanted = Want;
                int port = _server.Start();

                AllUrls = ips.Select(ip => "http://" + ip + ":" + port + "/?k=" + key).ToList();
                Url = AllUrls[0];

                _run = true;
                Running = true;
                _capThread = new Thread(CaptureLoop) { IsBackground = true, Name = "pc-capture", Priority = ThreadPriority.BelowNormal };
                _capThread.Start();
                if (_hub != null)
                {
                    _wanted = Stopwatch.StartNew();
                    _supervisor = new System.Threading.Timer(_ => Supervise(), null, 0, 1000);
                }

                Raise();
                Say("Transmitiendo. Usa «Copiar enlace» para abrirlo en el otro dispositivo.");
            }
            catch (Exception ex)
            {
                CleanUp();
                Running = false;
                Raise();
                Say("No se pudo transmitir: " + ex.Message);
            }
        }

        public void Stop()
        {
            if (!Running) return;
            CleanUp();
            Running = false;
            Url = null;
            AllUrls = new List<string>();
            Raise();
            Say("Transmisión detenida");
        }

        private void CleanUp()
        {
            _run = false;
            try { if (_supervisor != null) _supervisor.Dispose(); } catch (Exception) { }
            _supervisor = null;
            lock (_ffLock) { if (_ff != null) _ff.Stop(); _ff = null; }
            _hub = null;
            try { if (_capThread != null) _capThread.Join(1500); } catch (Exception) { }
            _capThread = null;
            if (_audio != null) _audio.Dispose();
            _audio = null;
            try { if (_server != null) _server.Stop(); } catch (Exception) { }
            _server = null;
        }

        // ---------------------------------------------------------------- imagen

        private void CaptureLoop()
        {
            try
            {
                Rectangle bounds = Screen.PrimaryScreen.Bounds;
                int w0 = bounds.Width, h0 = bounds.Height;
                int shortSide = Math.Min(w0, h0);
                double k = _cfg.StreamRes < shortSide ? (double)_cfg.StreamRes / shortSide : 1.0;
                int w = Math.Max(16, ((int)Math.Round(w0 * k)) & ~1);
                int h = Math.Max(16, ((int)Math.Round(h0 * k)) & ~1);

                ImageCodecInfo jpeg = ImageCodecInfo.GetImageEncoders().First(c => c.FormatID == ImageFormat.Jpeg.Guid);
                var ep = new EncoderParameters(1);
                ep.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, (long)_cfg.StreamQuality);

                using (var full = new Bitmap(w0, h0, PixelFormat.Format32bppRgb))
                using (var small = new Bitmap(w, h, PixelFormat.Format24bppRgb))
                using (var gf = Graphics.FromImage(full))
                using (var gs = Graphics.FromImage(small))
                using (var ms = new MemoryStream(128 * 1024))
                {
                    gs.InterpolationMode = InterpolationMode.Bilinear;
                    gs.CompositingQuality = CompositingQuality.HighSpeed;
                    gs.SmoothingMode = SmoothingMode.HighSpeed;

                    var sw = Stopwatch.StartNew();
                    long next = 0;
                    int fps = Math.Max(1, _cfg.StreamFps);
                    while (_run)
                    {
                        var srv = _server;
                        if (srv == null) break;
                        if (srv.VideoClients == 0)
                        {
                            Thread.Sleep(200);   // sin espectadores no se captura nada
                            next = sw.ElapsedMilliseconds;
                            continue;
                        }

                        gf.CopyFromScreen(bounds.X, bounds.Y, 0, 0, new Size(w0, h0), CopyPixelOperation.SourceCopy);
                        try
                        {
                            Point p = Cursor.Position;
                            Cursors.Arrow.Draw(gf, new Rectangle(p.X - bounds.X, p.Y - bounds.Y, 24, 24));
                        }
                        catch (Exception) { }
                        gs.DrawImage(full, 0, 0, w, h);

                        ms.SetLength(0);
                        small.Save(ms, jpeg, ep);
                        srv.PushFrame(ms.ToArray());

                        next += 1000 / fps;
                        long sleep = next - sw.ElapsedMilliseconds;
                        if (sleep > 0) Thread.Sleep((int)sleep); else next = sw.ElapsedMilliseconds;
                    }
                }
            }
            catch (Exception ex)
            {
                Post(() => { Say("La captura se detuvo: " + ex.Message); if (Running) Stop(); });
            }
        }

        // ---------------------------------------------------------------- H.264

        /// <summary>Arranca ffmpeg cuando hace falta y lo apaga a los 10 s sin espectadores.</summary>
        private void Supervise()
        {
            var hub = _hub;
            if (hub == null) return;
            lock (_ffLock)
            {
                if (!_run) return;
                if (hub.Count > 0) _wanted = Stopwatch.StartNew();
                bool need = _wanted.ElapsedMilliseconds < 10000;
                if (need && (_ff == null || !_ff.Running)) StartEncoder(hub);
                else if (!need && _ff != null) { _ff.Stop(); _ff = null; hub.Reset(); }
            }
        }

        private void Want()
        {
            lock (_ffLock) { _wanted = Stopwatch.StartNew(); }
            Supervise();
        }

        private void StartEncoder(LiveHub hub)
        {
            try
            {
                if (_ff != null) _ff.Stop();
                hub.Reset();
                int fps = _cfg.StreamFps;
                var size = FfmpegArgs.Scaled(_cfg.StreamRes);
                double bpp = _cfg.StreamQuality >= 85 ? 0.24 : _cfg.StreamQuality >= 70 ? 0.16 : _cfg.StreamQuality >= 55 ? 0.11 : 0.07;
                int kbps = Math.Max(300, Math.Min(8000, (int)(size.Width * size.Height * fps * bpp / 1000)));
                string args = FfmpegArgs.Screen_(fps) + (_audio != null ? FfmpegArgs.AudioPipe(_audio.Rate) : "") +
                    FfmpegArgs.Scale(size) + Ffmpeg.VideoCodec(Ffmpeg.Encoder, kbps, fps * 2) +
                    (_audio != null ? " -c:a aac -b:a 96k -ar 44100 -af aresample=async=1000" : "") +
                    " -muxdelay 0 -flush_packets 1 -movflags +empty_moov+default_base_moof+frag_every_frame -f mp4 pipe:1";
                var ff = new Ffmpeg();
                ff.Start(Ffmpeg.Path, args, _audio != null, o => Mp4Splitter.Run(o, hub), null);
                _ff = ff;
            }
            catch (Exception ex)
            {
                Post(() => Say("No se pudo codificar: " + ex.Message));
            }
        }

        private void OnAudio(byte[] pcm)
        {
            var srv = _server;
            if (srv != null) srv.PushAudio(pcm);
            var ff = _ff;
            if (ff != null) ff.PushAudio(pcm);
        }

        // ---------------------------------------------------------------- red

        private static string ReadViewer()
        {
            using (var s = Assembly.GetExecutingAssembly().GetManifestResourceStream("Vortice.viewer.html"))
            using (var r = new StreamReader(s, Encoding.UTF8))
                return r.ReadToEnd();
        }

        private static string RandomKey()
        {
            const string chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
            var bytes = new byte[6];
            using (var rng = new RNGCryptoServiceProvider()) rng.GetBytes(bytes);
            var sb = new StringBuilder();
            foreach (byte b in bytes) sb.Append(chars[b % chars.Length]);
            return sb.ToString();
        }

        private static bool IsPrivate(string ip)
        {
            if (ip.StartsWith("192.168.") || ip.StartsWith("10.")) return true;
            if (ip.StartsWith("172."))
            {
                int second;
                string[] p = ip.Split('.');
                return p.Length > 1 && int.TryParse(p[1], out second) && second >= 16 && second <= 31;
            }
            return false;
        }

        /// <summary>Direcciones IPv4 de la PC, las de red local primero.</summary>
        public static List<string> LocalIps()
        {
            var res = new List<string>();
            try
            {
                foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
                {
                    if (ni.OperationalStatus != OperationalStatus.Up) continue;
                    if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback ||
                        ni.NetworkInterfaceType == NetworkInterfaceType.Tunnel) continue;
                    foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                    {
                        if (ua.Address.AddressFamily == AddressFamily.InterNetwork)
                            res.Add(ua.Address.ToString());
                    }
                }
            }
            catch (Exception) { }
            return res.OrderBy(ip => IsPrivate(ip) ? 0 : 1).ToList();
        }
    }
}
