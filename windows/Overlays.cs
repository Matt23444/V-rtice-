using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Windows.Forms;

namespace Vortice
{
    /// <summary>Captura de pantalla a Imágenes\Vortice.</summary>
    internal static class Shot
    {
        public static string Folder
        {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "Vortice"); }
        }

        public static string Take()
        {
            var b = Screen.PrimaryScreen.Bounds;
            using (var bmp = new Bitmap(b.Width, b.Height, PixelFormat.Format32bppRgb))
            {
                using (var g = Graphics.FromImage(bmp)) g.CopyFromScreen(b.X, b.Y, 0, 0, b.Size);
                Directory.CreateDirectory(Folder);
                string path = Path.Combine(Folder, "Vortice_" + DateTime.Now.ToString("yyyyMMdd_HHmmss") + ".png");
                bmp.Save(path, ImageFormat.Png);
                return path;
            }
        }
    }

    /// <summary>Cuenta atrás grande en el centro antes de grabar.</summary>
    internal class Countdown : Form
    {
        private int _left;
        private readonly Timer _timer = new Timer { Interval = 1000 };

        public Countdown(int seconds, Action done)
        {
            _left = seconds;
            FormBorderStyle = FormBorderStyle.None;
            ShowInTaskbar = false;
            TopMost = true;
            StartPosition = FormStartPosition.CenterScreen;
            Size = new Size(160, 160);
            BackColor = Color.FromArgb(20, 18, 31);
            Opacity = 0.85;
            DoubleBuffered = true;
            using (var p = new GraphicsPath()) { p.AddEllipse(0, 0, 160, 160); Region = new Region(p); }
            _timer.Tick += (s, e) =>
            {
                if (--_left > 0) { Invalidate(); return; }
                _timer.Stop();
                Close();
                done();
            };
            _timer.Start();
            Click += (s, e) => { _timer.Stop(); Close(); };   // un clic la cancela
        }

        protected override bool ShowWithoutActivation { get { return true; } }

        protected override void OnPaint(PaintEventArgs e)
        {
            using (var f = new Font("Segoe UI", 56f, FontStyle.Bold))
                TextRenderer.DrawText(e.Graphics, _left.ToString(), f, ClientRectangle, Color.White,
                    TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter);
        }
    }

    /// <summary>
    /// Dibujar sobre la pantalla mientras se graba. Una capa casi invisible recibe el ratón y otra,
    /// transparente, muestra los trazos. Esc = cerrar, C = color, Supr = borrar.
    /// </summary>
    internal class DrawOverlay : Form
    {
        private static DrawOverlay _open;
        private readonly Ink _ink = new Ink();
        private Point _last;
        private int _color;
        private static readonly Color[] Colors = { Color.Red, Color.Yellow, Color.Lime, Color.DodgerBlue, Color.White };

        public static void Toggle()
        {
            if (_open != null) { _open.Close(); return; }
            _open = new DrawOverlay();
            _open.Show();
            _open.Activate();
        }

        private DrawOverlay()
        {
            Setup(this);
            BackColor = Color.Black;
            Opacity = 0.01;
            Cursor = Cursors.Cross;
            KeyPreview = true;
            _ink.Show();
            KeyDown += (s, e) =>
            {
                if (e.KeyCode == Keys.Escape) Close();
                else if (e.KeyCode == Keys.C) _color = (_color + 1) % Colors.Length;
                else if (e.KeyCode == Keys.Delete) { _ink.Strokes.Clear(); _ink.Invalidate(); }
            };
            MouseDown += (s, e) => _last = e.Location;
            MouseMove += (s, e) =>
            {
                if (e.Button != MouseButtons.Left) return;
                _ink.Strokes.Add(Tuple.Create(_last, e.Location, Colors[_color]));
                _last = e.Location;
                _ink.Invalidate();
            };
            FormClosed += (s, e) => { _ink.Close(); _open = null; };
        }

        private static void Setup(Form f)
        {
            f.FormBorderStyle = FormBorderStyle.None;
            f.ShowInTaskbar = false;
            f.TopMost = true;
            f.StartPosition = FormStartPosition.Manual;
            f.Bounds = Screen.PrimaryScreen.Bounds;
        }

        private class Ink : Form
        {
            public readonly List<Tuple<Point, Point, Color>> Strokes = new List<Tuple<Point, Point, Color>>();

            public Ink()
            {
                Setup(this);
                BackColor = Color.Magenta;
                TransparencyKey = Color.Magenta;
                DoubleBuffered = true;
            }

            protected override bool ShowWithoutActivation { get { return true; } }

            protected override CreateParams CreateParams
            {
                get
                {
                    var cp = base.CreateParams;
                    cp.ExStyle |= 0x08000000 | 0x20 | 0x80000;   // no activar, deja pasar el ratón, en capas
                    return cp;
                }
            }

            protected override void OnPaint(PaintEventArgs e)
            {
                foreach (var s in Strokes)
                    using (var p = new Pen(s.Item3, 5f) { StartCap = LineCap.Round, EndCap = LineCap.Round })
                        e.Graphics.DrawLine(p, s.Item1, s.Item2);
                TextRenderer.DrawText(e.Graphics, "Dibujando · C: color · Supr: borrar · Esc: salir", Font,
                    new Point(12, 12), Color.White, Color.FromArgb(20, 18, 31));
            }
        }
    }
}
