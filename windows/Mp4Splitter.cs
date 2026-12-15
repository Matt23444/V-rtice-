using System;
using System.IO;
using System.Text;

namespace Vortice
{
    /// <summary>
    /// Corta el MP4 fragmentado que escribe ffmpeg en: segmento de inicio (ftyp+moov) y fragmentos
    /// (moof+mdat), marcando los que empiezan con un fotograma clave de video.
    /// </summary>
    internal static class Mp4Splitter
    {
        public static void Run(Stream input, LiveHub hub)
        {
            byte[] ftyp = null, moof = null;
            int videoTrack = 1, nalSize = 4;
            var header = new byte[8];
            while (ReadFully(input, header, 0, 8))
            {
                int size = U32(header, 0);
                if (size < 8 || size > 32 * 1024 * 1024) break;
                var box = new byte[size];
                Array.Copy(header, box, 8);
                if (!ReadFully(input, box, 8, size - 8)) break;
                string type = Encoding.ASCII.GetString(header, 4, 4);
                if (type == "ftyp") ftyp = box;
                else if (type == "moov" && ftyp != null)
                {
                    string codecs = "";
                    int a = Find(box, "avcC");
                    if (a >= 0)
                    {
                        codecs = "avc1." + box[a + 5].ToString("x2") + box[a + 6].ToString("x2") + box[a + 7].ToString("x2");
                        nalSize = (box[a + 8] & 3) + 1;
                    }
                    if (Find(box, "mp4a") >= 0) codecs += ",mp4a.40.2";
                    var init = new byte[ftyp.Length + box.Length];
                    ftyp.CopyTo(init, 0);
                    box.CopyTo(init, ftyp.Length);
                    hub.SetInit(init, codecs);
                }
                else if (type == "moof") moof = box;
                else if (type == "mdat" && moof != null)
                {
                    int t = Find(moof, "tfhd");
                    bool video = t >= 0 && U32(moof, t + 8) == videoTrack;
                    bool key = video && HasIdr(box, nalSize);
                    var frag = new byte[moof.Length + box.Length];
                    moof.CopyTo(frag, 0);
                    box.CopyTo(frag, moof.Length);
                    hub.Push(frag, key);
                    moof = null;
                }
            }
        }

        private static bool HasIdr(byte[] mdat, int nalSize)
        {
            int p = 8;
            while (p + nalSize < mdat.Length)
            {
                int len = 0;
                for (int i = 0; i < nalSize; i++) len = (len << 8) | mdat[p + i];
                p += nalSize;
                if (len <= 0 || p >= mdat.Length) break;
                if ((mdat[p] & 31) == 5) return true;
                p += len;
            }
            return false;
        }

        /// <summary>Posición del nombre de una caja dentro de b, o -1.</summary>
        private static int Find(byte[] b, string name)
        {
            for (int i = 4; i + 12 <= b.Length; i++)
                if (b[i] == name[0] && b[i + 1] == name[1] && b[i + 2] == name[2] && b[i + 3] == name[3]) return i;
            return -1;
        }

        private static int U32(byte[] b, int o) { return (b[o] << 24) | (b[o + 1] << 16) | (b[o + 2] << 8) | b[o + 3]; }

        private static bool ReadFully(Stream s, byte[] b, int off, int n)
        {
            while (n > 0)
            {
                int r = s.Read(b, off, n);
                if (r <= 0) return false;
                off += r;
                n -= r;
            }
            return true;
        }
    }
}
