using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Threading;

namespace Vortice
{
    /// <summary>Argumentos y proceso de ffmpeg (video H.264 para el visor y para YouTube).</summary>
    internal class Ffmpeg
    {
        public static string Path
        {
            get { return System.IO.Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "ffmpeg.exe"); }
        }

        public static bool Available { get { return File.Exists(Path); } }

        private static string _encoder;

        /// <summary>Quick Sync si el equipo lo permite; si no, x264 en su modo más ligero.</summary>
        public static string Encoder
        {
            get
            {
                if (_encoder != null) return _encoder;
                _encoder = "libx264";
                try
                {
                    var p = Process.Start(new ProcessStartInfo(Path,
                        "-hide_banner -loglevel quiet -f lavfi -i color=s=640x360:r=30 -frames:v 5 -c:v h264_qsv -f null -")
                    { UseShellExecute = false, CreateNoWindow = true });
                    if (!p.WaitForExit(8000)) p.Kill();
                    else if (p.ExitCode == 0) _encoder = "h264_qsv";
                }
                catch (Exception) { }
                return _encoder;
            }
        }

        public static string VideoCodec(string encoder, int kbps, int gop)
        {
            string rate = "-b:v " + kbps + "k -maxrate " + kbps + "k -bufsize " + kbps + "k -g " + gop + " -bf 0";
            if (encoder == "h264_qsv") return "-c:v h264_qsv -preset veryfast -profile:v main " + rate;
            return "-c:v libx264 -preset ultrafast -tune zerolatency -pix_fmt yuv420p " + rate;
        }

        private Process _proc;
        private BlockingCollection<byte[]> _audio;

        public bool Running
        {
            get { var p = _proc; try { return p != null && !p.HasExited; } catch (Exception) { return false; } }
        }

        public string LastError { get; private set; }

        /// <summary>Arranca ffmpeg. Si audioIn es true, el audio PCM se entrega con PushAudio.</summary>
        public void Start(string exe, string args, bool audioIn, Action<Stream> output, Action exited)
        {
            var psi = new ProcessStartInfo(exe, args)
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardInput = true,
                RedirectStandardOutput = output != null,
                RedirectStandardError = true,
            };
            var proc = Process.Start(psi);
            _proc = proc;
            proc.ErrorDataReceived += (s, e) => { if (!string.IsNullOrEmpty(e.Data)) LastError = e.Data; };
            proc.BeginErrorReadLine();
            try { proc.PriorityClass = ProcessPriorityClass.BelowNormal; } catch (Exception) { }

            if (audioIn)
            {
                var queue = new BlockingCollection<byte[]>(new ConcurrentQueue<byte[]>(), 100);
                _audio = queue;
                new Thread(() =>
                {
                    try
                    {
                        var stdin = proc.StandardInput.BaseStream;
                        foreach (var chunk in queue.GetConsumingEnumerable()) { stdin.Write(chunk, 0, chunk.Length); stdin.Flush(); }
                    }
                    catch (Exception) { }
                }) { IsBackground = true, Name = "ffmpeg-audio" }.Start();
            }

            new Thread(() =>
            {
                try
                {
                    if (output != null) output(proc.StandardOutput.BaseStream);
                    proc.WaitForExit();
                }
                catch (Exception) { }
                if (exited != null && _proc == proc) exited();
            }) { IsBackground = true, Name = "ffmpeg-out" }.Start();
        }

        public void PushAudio(byte[] chunk)
        {
            var q = _audio;
            if (q == null) return;
            try { q.TryAdd(chunk); } catch (InvalidOperationException) { }
        }

        public void Stop()
        {
            var p = _proc;
            _proc = null;
            var q = _audio;
            _audio = null;
            if (q != null) q.CompleteAdding();
            if (p == null) return;
            try { if (!p.HasExited) p.Kill(); } catch (Exception) { }
        }
    }
}
