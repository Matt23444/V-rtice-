using System;
using System.Diagnostics;
using System.Threading;

namespace Vortice
{
    /// <summary>Transmisión en vivo a YouTube con ffmpeg (RTMPS, y RTMP si el primero falla).</summary>
    internal class YouTubeLive
    {
        private readonly Config _cfg;
        private readonly SynchronizationContext _ui;
        private Ffmpeg _ff;
        private LoopbackPcm _audio;
        private Stopwatch _since;

        public bool Running { get; private set; }
        public event Action StateChanged;
        public event Action<string> Info;

        public YouTubeLive(Config cfg)
        {
            _cfg = cfg;
            _ui = SynchronizationContext.Current;
        }

        private void Raise() { var h = StateChanged; if (h != null) h(); }
        private void Say(string m) { var h = Info; if (h != null) h(m); }

        public void Toggle() { if (Running) Stop(); else Start(false); }

        private void Start(bool plain)
        {
            if (Running) return;
            string key = _cfg.YtKey;
            if (key.Length == 0) { Say("Primero pega tu clave de transmisión de YouTube."); return; }
            if (!Ffmpeg.Available) { Say("Falta ffmpeg.exe junto a Vortice.exe."); return; }
            foreach (char c in key)
                if (char.IsWhiteSpace(c) || c == '"') { Say("La clave tiene espacios o comillas: cópiala de nuevo."); return; }
            try
            {
                bool custom = key.StartsWith("rtmp://") || key.StartsWith("rtmps://");
                string url = custom ? key
                    : plain ? "rtmp://a.rtmp.youtube.com/live2/" + key : "rtmps://a.rtmps.youtube.com:443/live2/" + key;

                var ff = new Ffmpeg();
                _ff = ff;
                _audio = _cfg.SysAudio ? LoopbackPcm.Start(ff.PushAudio) : null;
                var size = FfmpegArgs.Scaled(_cfg.ShortSide);
                int kbps = _cfg.VideoMbps * 1000;
                string args = FfmpegArgs.Screen_(_cfg.Fps) +
                    (_audio != null ? FfmpegArgs.AudioPipe(_audio.Rate) : "-f lavfi -i anullsrc=r=44100:cl=stereo ") +
                    FfmpegArgs.Scale(size) + Ffmpeg.VideoCodec(Ffmpeg.Encoder, kbps, _cfg.Fps * 2) +
                    " -c:a aac -b:a 128k -ar 44100 " + (_audio != null ? "-af aresample=async=1000 " : "") +
                    "-f flv \"" + url + "\"";

                Running = true;
                _since = Stopwatch.StartNew();
                ff.Start(Ffmpeg.Path, args, _audio != null, null, () => Post(() =>
                {
                    if (!Running || _ff != ff) return;
                    bool early = _since.ElapsedMilliseconds < 10000;
                    string error = (ff.LastError ?? "se cortó la conexión").Replace(key, "•••");
                    Stop();
                    if (early && !plain && !custom) Start(true);
                    else Say("El directo terminó: " + error);
                }));
                Raise();
                Say("En vivo. Revisa la vista previa en YouTube Studio.");
            }
            catch (Exception ex)
            {
                Stop();
                Say("No se pudo iniciar el directo: " + ex.Message.Replace(key, "•••"));
            }
        }

        public void Stop()
        {
            Running = false;
            if (_audio != null) _audio.Dispose();
            _audio = null;
            if (_ff != null) _ff.Stop();
            _ff = null;
            Raise();
        }

        private void Post(Action a) { if (_ui != null) _ui.Post(_ => a(), null); else a(); }
    }
}
