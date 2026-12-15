using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;

namespace Vortice
{
    /// <summary>Dibuja el logotipo de Nébula (galaxia de tres brazos con punto de grabación) con GDI+.</summary>
    internal static class Art
    {
        private static readonly Color BgIn = ColorTranslator.FromHtml("#2E1D6B");
        private static readonly Color BgOut = ColorTranslator.FromHtml("#0C0A20");
        private static readonly Color Dot = ColorTranslator.FromHtml("#FF4D6A");

        public static void Draw(Graphics g, int s, bool recording)
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            float u = s / 108f;

            using (var disc = new GraphicsPath())
            {
                disc.AddEllipse(0, 0, s - 1, s - 1);
                using (var bg = new PathGradientBrush(disc))
                {
                    bg.CenterColor = BgIn;
                    bg.SurroundColors = new[] { BgOut };
                    g.FillPath(bg, disc);
                }
            }

            if (s >= 40)
                foreach (var st in IconGeometry.Stars)
                    using (var b = new SolidBrush(Color.FromArgb(150, 255, 255, 255)))
                        g.FillEllipse(b, (st[0] - st[2]) * u, (st[1] - st[2]) * u, 2 * st[2] * u, 2 * st[2] * u);

            Circle(g, u, IconGeometry.CoreRadius, ColorTranslator.FromHtml(IconGeometry.CoreColor));
            for (int i = 0; i < IconGeometry.Arms.Length; i++)
            {
                float[] a = IconGeometry.Arms[i];
                var pts = new PointF[a.Length / 2];
                for (int k = 0; k < pts.Length; k++) pts[k] = new PointF(a[2 * k] * u, a[2 * k + 1] * u);
                using (var b = new SolidBrush(ColorTranslator.FromHtml(IconGeometry.ArmColors[i])))
                    g.FillPolygon(b, pts);
            }
            foreach (var gl in IconGeometry.Glow)
                Circle(g, u, gl[0], Color.FromArgb((int)(gl[1] * 255), 255, 228, 241));

            Circle(g, u, 5.2f, Dot);
            if (!recording) Circle(g, u, 1.5f, Color.FromArgb(217, 255, 255, 255), -1.7f);

            if (recording)
            {
                using (var ring = new Pen(Color.FromArgb(255, 59, 78), Math.Max(1.5f, 4 * u)))
                    g.DrawEllipse(ring, 2 * u, 2 * u, s - 1 - 4 * u, s - 1 - 4 * u);
                g.FillRectangle(Brushes.White, 50 * u, 50 * u, 8 * u, 8 * u);
            }
        }

        private static void Circle(Graphics g, float u, float r, Color c, float shift = 0f)
        {
            using (var b = new SolidBrush(c))
                g.FillEllipse(b, (54 + shift - r) * u, (54 + shift - r) * u, 2 * r * u, 2 * r * u);
        }

        public static Icon MakeIcon(int size, bool recording)
        {
            using (var bmp = new Bitmap(size, size, PixelFormat.Format32bppArgb))
            {
                using (var g = Graphics.FromImage(bmp))
                {
                    g.Clear(Color.Transparent);
                    Draw(g, size, recording);
                }
                IntPtr h = bmp.GetHicon();
                try { return (Icon)Icon.FromHandle(h).Clone(); }
                finally { Native.DestroyIcon(h); }
            }
        }
    }
}
