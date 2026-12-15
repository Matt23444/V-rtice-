using System;
using System.Drawing;
using System.Windows.Forms;
using Microsoft.Win32;

namespace Vortice
{
    /// <summary>Colores de Vórtice: oscuro, o claro si Windows está en tema claro.</summary>
    internal static class Theme
    {
        public static readonly bool Dark = ReadDark();
        public static readonly Color Bg = Pick(0x0B0D10, 0xF6F7F9);
        public static readonly Color Surface = Pick(0x1F242B, 0xEBEDF1);
        public static readonly Color Text = Pick(0xE8EAED, 0x14171C);
        public static readonly Color Dim = Pick(0x9AA0A6, 0x5F6368);
        public static readonly Color Accent = Pick(0x7AA2FF, 0x2F5BFF);
        public static readonly Color OnAccent = Pick(0x0B0D10, 0xFFFFFF);
        public static readonly Color Danger = Pick(0xFF5C5C, 0xD93025);

        private static Color Pick(int dark, int light)
        {
            return Color.FromArgb(unchecked((int)0xFF000000) | (Dark ? dark : light));
        }

        private static bool ReadDark()
        {
            try
            {
                using (var k = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize"))
                {
                    object v = k == null ? null : k.GetValue("AppsUseLightTheme");
                    return !(v is int && (int)v == 1);
                }
            }
            catch (Exception) { return true; }
        }

        public static Button Button(string text, EventHandler click)
        {
            var b = new Button
            {
                Text = text, Dock = DockStyle.Fill, Height = 36, FlatStyle = FlatStyle.Flat,
                Margin = new Padding(3, 4, 3, 4),
            };
            b.FlatAppearance.BorderSize = 0;
            Paint(b, Surface, Text);
            b.Click += click;
            return b;
        }

        public static void Paint(Button b, Color bg, Color fg)
        {
            b.BackColor = bg;
            b.ForeColor = fg;
        }

        /// <summary>Aplica los colores a los controles (los botones ya vienen pintados).</summary>
        public static void Apply(Control c)
        {
            if (!(c is Button))
            {
                bool input = c is TextBox || c is ComboBox || c is ListView;
                c.BackColor = input ? Surface : Bg;
                if (c.ForeColor != Dim) c.ForeColor = Text;
                var combo = c as ComboBox;
                if (combo != null) combo.FlatStyle = FlatStyle.Flat;
            }
            foreach (Control child in c.Controls) Apply(child);
        }

        public static void DarkTitle(Form f)
        {
            if (!Dark) return;
            try { int on = 1; Native.DwmSetWindowAttribute(f.Handle, 20, ref on, 4); } catch (Exception) { }
        }
    }
}
