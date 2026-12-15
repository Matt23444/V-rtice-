using System;
using System.Globalization;
using System.IO;
using System.Security.Cryptography;
using System.Text;

namespace Vortice
{
    /// <summary>Ajustes guardados en %AppData%\Vortice\config.ini</summary>
    internal class Config
    {
        public int ShortSide = 720;   // 0 = resolución nativa
        public int Fps = 30;
        public int VideoMbps = 3;
        public int AudioKbps = 96;
        public bool SysAudio = true;
        public bool Mic = false;
        public bool Bubble = true;
        public int BubbleOpacity = 100;   // porcentaje, 20..100
        public int StreamRes = 480;     // lado corto de la transmisión
        public int StreamFps = 12;
        public int StreamQuality = 55;  // calidad JPEG
        public bool StreamAudio = true;
        public bool H264 = true;        // transmisión ligera (necesita ffmpeg)
        public int Countdown = 3;       // segundos; 0 = sin cuenta atrás
        public int AutoStopMin = 0;     // 0 = sin parada automática
        public string YtKey = "";       // se guarda cifrada para este usuario de Windows
        public string OutDir = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.MyVideos), "Vortice");

        private static string FilePath
        {
            get
            {
                return Path.Combine(
                    Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
                    "Vortice", "config.ini");
            }
        }

        private static string Protect(string s)
        {
            if (s.Length == 0) return "";
            try { return Convert.ToBase64String(ProtectedData.Protect(Encoding.UTF8.GetBytes(s), null, DataProtectionScope.CurrentUser)); }
            catch (Exception) { return ""; }
        }

        private static string Unprotect(string s)
        {
            if (s.Length == 0) return "";
            try { return Encoding.UTF8.GetString(ProtectedData.Unprotect(Convert.FromBase64String(s), null, DataProtectionScope.CurrentUser)); }
            catch (Exception) { return ""; }
        }

        public static Config Load()
        {
            var c = new Config();
            try
            {
                if (!File.Exists(FilePath)) return c;
                foreach (var line in File.ReadAllLines(FilePath))
                {
                    int i = line.IndexOf('=');
                    if (i <= 0) continue;
                    string k = line.Substring(0, i).Trim();
                    string v = line.Substring(i + 1).Trim();
                    int n;
                    switch (k)
                    {
                        case "ShortSide": if (int.TryParse(v, NumberStyles.Integer, CultureInfo.InvariantCulture, out n)) c.ShortSide = n; break;
                        case "Fps": if (int.TryParse(v, NumberStyles.Integer, CultureInfo.InvariantCulture, out n)) c.Fps = n; break;
                        case "VideoMbps": if (int.TryParse(v, NumberStyles.Integer, CultureInfo.InvariantCulture, out n)) c.VideoMbps = n; break;
                        case "AudioKbps": if (int.TryParse(v, NumberStyles.Integer, CultureInfo.InvariantCulture, out n)) c.AudioKbps = n; break;
                        case "SysAudio": c.SysAudio = v == "1"; break;
                        case "Mic": c.Mic = v == "1"; break;
                        case "Bubble": c.Bubble = v == "1"; break;
                        case "BubbleOpacity": if (int.TryParse(v, out n)) c.BubbleOpacity = Math.Max(20, Math.Min(100, n)); break;
                        case "StreamRes": if (int.TryParse(v, NumberStyles.Integer, CultureInfo.InvariantCulture, out n)) c.StreamRes = n; break;
                        case "StreamFps": if (int.TryParse(v, NumberStyles.Integer, CultureInfo.InvariantCulture, out n)) c.StreamFps = n; break;
                        case "StreamQuality": if (int.TryParse(v, NumberStyles.Integer, CultureInfo.InvariantCulture, out n)) c.StreamQuality = n; break;
                        case "StreamAudio": c.StreamAudio = v == "1"; break;
                        case "H264": c.H264 = v == "1"; break;
                        case "Countdown": if (int.TryParse(v, out n)) c.Countdown = n; break;
                        case "AutoStopMin": if (int.TryParse(v, out n)) c.AutoStopMin = n; break;
                        case "YtKey": c.YtKey = Unprotect(v); break;
                        case "OutDir": if (v.Length > 0) c.OutDir = v; break;
                    }
                }
            }
            catch (Exception) { }
            return c;
        }

        public void Save()
        {
            try
            {
                Directory.CreateDirectory(Path.GetDirectoryName(FilePath));
                File.WriteAllLines(FilePath, new[]
                {
                    "ShortSide=" + ShortSide,
                    "Fps=" + Fps,
                    "VideoMbps=" + VideoMbps,
                    "AudioKbps=" + AudioKbps,
                    "SysAudio=" + (SysAudio ? "1" : "0"),
                    "Mic=" + (Mic ? "1" : "0"),
                    "Bubble=" + (Bubble ? "1" : "0"),
                    "BubbleOpacity=" + BubbleOpacity,
                    "StreamRes=" + StreamRes,
                    "StreamFps=" + StreamFps,
                    "StreamQuality=" + StreamQuality,
                    "StreamAudio=" + (StreamAudio ? "1" : "0"),
                    "OutDir=" + OutDir,
                    "H264=" + (H264 ? "1" : "0"),
                    "Countdown=" + Countdown,
                    "AutoStopMin=" + AutoStopMin,
                    "YtKey=" + Protect(YtKey),
                });
            }
            catch (Exception) { }
        }
    }
}
