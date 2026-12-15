using System;
using System.Collections.Concurrent;
using System.Collections.Generic;

namespace Vortice
{
    /// <summary>
    /// Reparte el flujo fMP4 entre los espectadores. Guarda lo emitido desde el último fotograma clave
    /// para que quien entra vea imagen al instante; si alguien se atrasa, sigue en el próximo clave.
    /// </summary>
    internal class LiveHub
    {
        public class Client
        {
            public readonly BlockingCollection<byte[]> Queue =
                new BlockingCollection<byte[]>(new ConcurrentQueue<byte[]>(), 600);
            public bool WaitingKey = true;
        }

        private readonly object _lock = new object();
        private readonly List<Client> _clients = new List<Client>();
        private readonly List<byte[]> _gop = new List<byte[]>();
        private int _gopBytes;
        private byte[] _init;
        private string _codecs = "";

        public byte[] Init { get { lock (_lock) return _init; } }
        public string Codecs { get { lock (_lock) return _codecs; } }
        public int Count { get { lock (_lock) return _clients.Count; } }

        public void SetInit(byte[] init, string codecs)
        {
            lock (_lock) { _init = init; _codecs = codecs; }
        }

        /// <summary>Olvida el flujo anterior (al reiniciar el codificador). Conserva los códecs.</summary>
        public void Reset()
        {
            lock (_lock) { _init = null; _gop.Clear(); _gopBytes = 0; }
        }

        public void Push(byte[] fragment, bool key)
        {
            lock (_lock)
            {
                if (key) { _gop.Clear(); _gopBytes = 0; }
                if (key || _gop.Count > 0)
                {
                    _gop.Add(fragment);
                    _gopBytes += fragment.Length;
                    if (_gopBytes > 6 * 1024 * 1024) { _gop.Clear(); _gopBytes = 0; }
                }
                foreach (var c in _clients)
                {
                    if (c.WaitingKey)
                    {
                        if (!key) continue;
                        c.WaitingKey = false;
                    }
                    if (!c.Queue.TryAdd(fragment))
                    {
                        byte[] drop;
                        while (c.Queue.TryTake(out drop)) { }
                        c.WaitingKey = true;
                    }
                }
            }
        }

        public Client Add()
        {
            var c = new Client();
            lock (_lock)
            {
                if (_gop.Count > 0 && _gop.Count <= 500)
                {
                    foreach (var f in _gop) c.Queue.TryAdd(f);
                    c.WaitingKey = false;
                }
                _clients.Add(c);
            }
            return c;
        }

        public void Remove(Client c) { lock (_lock) _clients.Remove(c); }
    }
}
