using System;
using System.Diagnostics;
using System.Threading;
using NAudio.CoreAudioApi;
using NAudio.Wave;

namespace Vortice
{
    /// <summary>Audio del sistema en PCM estéreo de 16 bits, rellenando con silencio cuando no suena nada.</summary>
    internal class LoopbackPcm : IDisposable
    {
        private WasapiLoopbackCapture _loop;
        private System.Threading.Timer _silence;
        private long _lastTicks;
        private int _channels, _bits;
        private Action<byte[]> _sink;

        public int Rate { get; private set; }

        /// <summary>Devuelve null si el equipo no permite capturar el audio.</summary>
        public static LoopbackPcm Start(Action<byte[]> sink)
        {
            var a = new LoopbackPcm { _sink = sink };
            try
            {
                a._loop = new WasapiLoopbackCapture();
                a.Rate = a._loop.WaveFormat.SampleRate;
                a._channels = a._loop.WaveFormat.Channels;
                a._bits = a._loop.WaveFormat.BitsPerSample;
                if (a._bits != 32 && a._bits != 16) { a.Dispose(); return null; }
                a._loop.DataAvailable += a.OnAudio;
                a._lastTicks = Stopwatch.GetTimestamp();
                a._loop.StartRecording();
                a._silence = new System.Threading.Timer(_ =>
                {
                    double idle = (Stopwatch.GetTimestamp() - Interlocked.Read(ref a._lastTicks)) * 1000.0 / Stopwatch.Frequency;
                    if (idle > 250) a._sink(new byte[a.Rate / 10 * 4]);
                }, null, 100, 100);
                return a;
            }
            catch (Exception)
            {
                a.Dispose();
                return null;
            }
        }

        private void OnAudio(object sender, WaveInEventArgs e)
        {
            if (e.BytesRecorded <= 0) return;
            Interlocked.Exchange(ref _lastTicks, Stopwatch.GetTimestamp());
            int bps = _bits / 8;
            int frame = bps * _channels;
            int frames = e.BytesRecorded / frame;
            var buf = new byte[frames * 4];
            for (int f = 0; f < frames; f++)
            {
                int o = f * frame;
                short l = Read(e.Buffer, o);
                short r = _channels > 1 ? Read(e.Buffer, o + bps) : l;
                int d = f * 4;
                buf[d] = (byte)l;
                buf[d + 1] = (byte)(l >> 8);
                buf[d + 2] = (byte)r;
                buf[d + 3] = (byte)(r >> 8);
            }
            _sink(buf);
        }

        private short Read(byte[] b, int offset)
        {
            if (_bits != 32) return BitConverter.ToInt16(b, offset);
            float v = BitConverter.ToSingle(b, offset);
            if (v > 1f) v = 1f; else if (v < -1f) v = -1f;
            return (short)(v * 32767f);
        }

        public void Dispose()
        {
            try { if (_silence != null) _silence.Dispose(); } catch (Exception) { }
            _silence = null;
            try { if (_loop != null) { _loop.StopRecording(); _loop.Dispose(); } } catch (Exception) { }
            _loop = null;
        }
    }
}
