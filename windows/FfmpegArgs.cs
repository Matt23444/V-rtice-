using System;
using System.Drawing;
using System.Windows.Forms;

namespace Vortice
{
    /// <summary>Entradas de ffmpeg: la pantalla principal y el audio del sistema por la entrada estándar.</summary>
    internal static class FfmpegArgs
    {
        public static Size Scaled(int shortSide)
        {
            var b = Screen.PrimaryScreen.Bounds;
            int min = Math.Min(b.Width, b.Height);
            double k = shortSide > 0 && shortSide < min ? (double)shortSide / min : 1.0;
            return new Size(Math.Max(16, (int)Math.Round(b.Width * k) & ~1), Math.Max(16, (int)Math.Round(b.Height * k) & ~1));
        }

        public static string Screen_(int fps)
        {
            var b = Screen.PrimaryScreen.Bounds;
            return "-hide_banner -loglevel error -fflags nobuffer -thread_queue_size 512 -f gdigrab -framerate " + fps +
                   " -draw_mouse 1 -offset_x " + b.X + " -offset_y " + b.Y + " -video_size " + b.Width + "x" + b.Height +
                   " -i desktop ";
        }

        public static string AudioPipe(int rate)
        {
            return "-thread_queue_size 512 -f s16le -ar " + rate + " -ac 2 -use_wallclock_as_timestamps 1 -i pipe:0 ";
        }

        public static string Scale(Size s)
        {
            return "-vf scale=" + s.Width + ":" + s.Height + ":flags=fast_bilinear -pix_fmt " +
                   (Ffmpeg.Encoder == "h264_qsv" ? "nv12 " : "yuv420p ");
        }
    }
}
