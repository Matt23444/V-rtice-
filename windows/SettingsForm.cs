using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Windows.Forms;
using QRCoder;

namespace Vortice
{
    /// <summary>Ventana principal: Grabar, Transmitir y Galería.</summary>
    internal class SettingsForm : Form
    {
        private readonly Config _cfg;
        private readonly RecController _ctl;
        private readonly PcStreamer _stream;
        private readonly YouTubeLive _yt;
        private readonly Action _applyBubble;
        private readonly Timer _timer = new Timer { Interval = 500 };
        private bool _loading = true;

        private readonly List<Button> _nav = new List<Button>();
        private readonly List<Control> _pages = new List<Control>();

        // Grabar
        private ComboBox _res, _fps, _vid, _aud, _count, _stop;
        private CheckBox _sys, _mic, _bubble;
        private Button _rec, _pause;
        private Label _state, _opLabel;
        private TrackBar _opacity;

        // Transmitir
        private ComboBox _sres, _sfps, _sq;
        private CheckBox _saud, _h264;
        private Button _strBtn, _copy, _show, _ytBtn;
        private TextBox _url, _key;
        private PictureBox _qr;
        private string _qrUrl;

        // Galería
        private ListView _files;

        public SettingsForm(Config cfg, RecController ctl, PcStreamer stream, YouTubeLive yt, Action applyBubble, Action shot)
        {
            _cfg = cfg;
            _ctl = ctl;
            _stream = stream;
            _yt = yt;
            _applyBubble = applyBubble;

            Text = "Vórtice";
            Icon = Art.MakeIcon(32, false);
            FormBorderStyle = FormBorderStyle.FixedSingle;
            MaximizeBox = false;
            StartPosition = FormStartPosition.CenterScreen;
            AutoScaleMode = AutoScaleMode.Font;
            Font = new Font("Segoe UI", 9.5f);
            ClientSize = new Size(420, 600);

            var host = new Panel { Dock = DockStyle.Fill };
            var bar = new TableLayoutPanel { Dock = DockStyle.Top, Height = 48, ColumnCount = 3, Padding = new Padding(8, 4, 8, 0) };
            string[] names = { "Grabar", "Transmitir", "Galería" };
            for (int i = 0; i < names.Length; i++)
            {
                int n = i;
                bar.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 33.3f));
                var b = Theme.Button(names[i], (s, e) => Select(n));
                _nav.Add(b);
                bar.Controls.Add(b, i, 0);
            }
            Controls.Add(host);
            Controls.Add(bar);

            foreach (var page in new[] { BuildRecord(shot), BuildStream(), BuildGallery() })
            {
                page.Dock = DockStyle.Fill;
                _pages.Add(page);
                host.Controls.Add(page);
            }
            Theme.Apply(this);
            Select(0);
            _loading = false;

            _ctl.StateChanged += RefreshState;
            _stream.StateChanged += RefreshState;
            _yt.StateChanged += RefreshState;
            _timer.Tick += (s, e) => RefreshState();
            VisibleChanged += (s, e) => { _timer.Enabled = Visible; RefreshState(); };
            RefreshState();
        }

        protected override void OnHandleCreated(EventArgs e)
        {
            base.OnHandleCreated(e);
            Theme.DarkTitle(this);
        }

        private void Select(int n)
        {
            for (int i = 0; i < _pages.Count; i++)
            {
                _pages[i].Visible = i == n;
                Theme.Paint(_nav[i], i == n ? Theme.Accent : Theme.Surface, i == n ? Theme.OnAccent : Theme.Text);
            }
            if (n == 2) LoadFiles();
        }

        private static TableLayoutPanel NewTable()
        {
            var t = new TableLayoutPanel { ColumnCount = 2, Padding = new Padding(12), AutoScroll = true };
            t.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 48));
            t.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 52));
            return t;
        }

        private Control BuildRecord(Action shot)
        {
            var t = NewTable();
            _rec = Theme.Button("", (s, e) => _ctl.Toggle());
            _rec.Height = 48;
            _rec.Font = new Font("Segoe UI", 12f, FontStyle.Bold);
            AddWide(t, _rec);
            _pause = Theme.Button("Pausar", (s, e) => _ctl.TogglePause());
            AddWide(t, _pause);
            _state = new Label { AutoSize = true, ForeColor = Theme.Dim };
            AddWide(t, _state);
            AddPair(t, Theme.Button("Captura", (s, e) => shot()), Theme.Button("Dibujar", (s, e) => DrawOverlay.Toggle()));

            _res = AddCombo(t, "Resolución", new[] { "Nativa", "1440p", "1080p", "720p", "480p" }, new[] { 0, 1440, 1080, 720, 480 }, _cfg.ShortSide);
            _fps = AddCombo(t, "Fotogramas por segundo", new[] { "15", "24", "30", "60" }, new[] { 15, 24, 30, 60 }, _cfg.Fps);
            _vid = AddCombo(t, "Calidad de video", new[] { "1 Mbps", "2 Mbps", "3 Mbps", "5 Mbps", "8 Mbps", "12 Mbps", "16 Mbps", "24 Mbps" }, new[] { 1, 2, 3, 5, 8, 12, 16, 24 }, _cfg.VideoMbps);
            _sys = AddCheck(t, "Audio del sistema", _cfg.SysAudio);
            _mic = AddCheck(t, "Micrófono", _cfg.Mic);
            _aud = AddCombo(t, "Calidad de audio", new[] { "96 kbps", "128 kbps", "160 kbps", "192 kbps" }, new[] { 96, 128, 160, 192 }, _cfg.AudioKbps);
            _count = AddCombo(t, "Cuenta atrás", new[] { "Apagada", "3 s", "5 s" }, new[] { 0, 3, 5 }, _cfg.Countdown);
            _stop = AddCombo(t, "Parada automática", new[] { "Apagada", "1 min", "5 min", "10 min", "30 min", "60 min" }, new[] { 0, 1, 5, 10, 30, 60 }, _cfg.AutoStopMin);
            _bubble = AddCheck(t, "Mostrar burbuja flotante", _cfg.Bubble);
            _opLabel = new Label { AutoSize = true, Text = "Opacidad de la burbuja: " + _cfg.BubbleOpacity + " %" };
            AddWide(t, _opLabel);
            _opacity = new TrackBar { Minimum = 20, Maximum = 100, TickFrequency = 10, Dock = DockStyle.Fill, Value = _cfg.BubbleOpacity };
            _opacity.ValueChanged += (s, e) =>
            {
                _cfg.BubbleOpacity = _opacity.Value;
                _opLabel.Text = "Opacidad de la burbuja: " + _opacity.Value + " %";
                _cfg.Save();
                _applyBubble();
            };
            AddWide(t, _opacity);
            AddWide(t, Note("Atajo: Ctrl + Alt + R para grabar o detener."));
            return t;
        }

        private Control BuildStream()
        {
            var t = NewTable();
            _strBtn = Theme.Button("", (s, e) => _stream.Toggle());
            _strBtn.Height = 44;
            AddWide(t, _strBtn);

            _qr = new PictureBox { Size = new Size(180, 180), Anchor = AnchorStyles.None, SizeMode = PictureBoxSizeMode.Zoom };
            AddWide(t, _qr);
            _url = new TextBox { ReadOnly = true, Dock = DockStyle.Fill, UseSystemPasswordChar = true };
            AddWide(t, _url);
            _copy = Theme.Button("Copiar enlace", (s, e) =>
            {
                if (!string.IsNullOrEmpty(_stream.Url)) { try { Clipboard.SetText(_stream.Url); } catch (Exception) { } }
            });
            _show = Theme.Button("Mostrar enlace", (s, e) =>
            {
                _url.UseSystemPasswordChar = !_url.UseSystemPasswordChar;
                _show.Text = _url.UseSystemPasswordChar ? "Mostrar enlace" : "Ocultar enlace";
            });
            AddPair(t, _copy, _show);

            _h264 = AddCheck(t, "Modo H.264 ligero (recomendado)", _cfg.H264);
            _sres = AddCombo(t, "Resolución", new[] { "360p", "480p", "720p" }, new[] { 360, 480, 720 }, _cfg.StreamRes);
            _sfps = AddCombo(t, "Fotogramas por segundo", new[] { "8", "12", "15", "24", "30" }, new[] { 8, 12, 15, 24, 30 }, _cfg.StreamFps);
            _sq = AddCombo(t, "Calidad", new[] { "Baja", "Media", "Alta", "Máxima" }, new[] { 40, 55, 70, 85 }, _cfg.StreamQuality);
            _saud = AddCheck(t, "Transmitir el audio del sistema", _cfg.StreamAudio);
            AddWide(t, Note("El otro dispositivo debe estar en la misma red. La primera vez, permite «Redes privadas» en el firewall."));

            AddWide(t, new Label { Text = "YOUTUBE EN VIVO", AutoSize = true, ForeColor = Theme.Dim, Padding = new Padding(0, 14, 0, 4) });
            _key = new TextBox { Dock = DockStyle.Fill, UseSystemPasswordChar = true, Text = _cfg.YtKey };
            _key.TextChanged += (s, e) => { _cfg.YtKey = _key.Text.Trim(); _cfg.Save(); };
            AddWide(t, _key);
            AddWide(t, Note("Clave de transmisión (YouTube Studio → Crear → Transmitir en vivo). Usa los ajustes de grabación."));
            _ytBtn = Theme.Button("", (s, e) => _yt.Toggle());
            AddWide(t, _ytBtn);
            return t;
        }

        private Control BuildGallery()
        {
            var panel = new Panel { Padding = new Padding(12) };
            _files = new ListView { Dock = DockStyle.Fill, View = View.Details, FullRowSelect = true, MultiSelect = false, BorderStyle = BorderStyle.None };
            _files.Columns.Add("Archivo", 250);
            _files.Columns.Add("Tamaño", 80);
            _files.DoubleClick += (s, e) => OpenSelected();

            var buttons = new TableLayoutPanel { Dock = DockStyle.Bottom, Height = 88, ColumnCount = 2 };
            buttons.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50));
            buttons.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50));
            buttons.Controls.Add(Theme.Button("Abrir", (s, e) => OpenSelected()), 0, 0);
            buttons.Controls.Add(Theme.Button("Borrar", (s, e) => DeleteSelected()), 1, 0);
            buttons.Controls.Add(Theme.Button("Carpeta de videos", (s, e) => OpenFolder(_cfg.OutDir)), 0, 1);
            buttons.Controls.Add(Theme.Button("Carpeta de capturas", (s, e) => OpenFolder(Shot.Folder)), 1, 1);
            panel.Controls.Add(_files);
            panel.Controls.Add(buttons);
            return panel;
        }

        private void LoadFiles()
        {
            _files.Items.Clear();
            try
            {
                var all = new[] { _cfg.OutDir, Shot.Folder }.Where(Directory.Exists)
                    .SelectMany(d => new DirectoryInfo(d).GetFiles("Vortice_*"))
                    .OrderByDescending(f => f.LastWriteTime);
                foreach (var f in all)
                {
                    var item = new ListViewItem(f.Name) { Tag = f.FullName };
                    item.SubItems.Add((f.Length / 1048576.0).ToString("0.0") + " MB");
                    _files.Items.Add(item);
                }
            }
            catch (Exception) { }
        }

        private string Selected { get { return _files.SelectedItems.Count > 0 ? (string)_files.SelectedItems[0].Tag : null; } }

        private void OpenSelected()
        {
            if (Selected == null) return;
            try { Process.Start(new ProcessStartInfo(Selected) { UseShellExecute = true }); } catch (Exception) { }
        }

        private void DeleteSelected()
        {
            if (Selected == null) return;
            if (MessageBox.Show(this, "¿Borrar este archivo? No se puede deshacer.", "Vórtice", MessageBoxButtons.YesNo) != DialogResult.Yes) return;
            try { File.Delete(Selected); } catch (Exception ex) { MessageBox.Show(this, ex.Message, "Vórtice"); }
            LoadFiles();
        }

        private static void OpenFolder(string dir)
        {
            try { Directory.CreateDirectory(dir); Process.Start("explorer.exe", "\"" + dir + "\""); }
            catch (Exception) { }
        }

        private static Label Note(string text)
        {
            return new Label { Text = text, AutoSize = true, ForeColor = Theme.Dim, MaximumSize = new Size(370, 0), Padding = new Padding(0, 6, 0, 0) };
        }

        private static void AddWide(TableLayoutPanel t, Control c)
        {
            t.Controls.Add(c, 0, t.RowCount);
            t.SetColumnSpan(c, 2);
            t.RowCount++;
        }

        private static void AddPair(TableLayoutPanel t, Control a, Control b)
        {
            t.Controls.Add(a, 0, t.RowCount);
            t.Controls.Add(b, 1, t.RowCount);
            t.RowCount++;
        }

        private ComboBox AddCombo(TableLayoutPanel t, string label, string[] names, int[] values, int current)
        {
            var l = new Label { Text = label, AutoSize = true, Anchor = AnchorStyles.Left, Padding = new Padding(0, 6, 0, 6) };
            var cb = new ComboBox { DropDownStyle = ComboBoxStyle.DropDownList, Dock = DockStyle.Fill, Tag = values };
            cb.Items.AddRange(names);
            int idx = Array.IndexOf(values, current);
            cb.SelectedIndex = idx < 0 ? 0 : idx;
            cb.SelectedIndexChanged += (s, e) => Apply();
            AddPair(t, l, cb);
            return cb;
        }

        private CheckBox AddCheck(TableLayoutPanel t, string label, bool value)
        {
            var c = new CheckBox { Text = label, Checked = value, AutoSize = true, Padding = new Padding(0, 4, 0, 4) };
            c.CheckedChanged += (s, e) => Apply();
            AddWide(t, c);
            return c;
        }

        private static int Val(ComboBox cb) { return ((int[])cb.Tag)[cb.SelectedIndex]; }

        private void Apply()
        {
            if (_loading) return;
            _cfg.ShortSide = Val(_res);
            _cfg.Fps = Val(_fps);
            _cfg.VideoMbps = Val(_vid);
            _cfg.AudioKbps = Val(_aud);
            _cfg.Countdown = Val(_count);
            _cfg.AutoStopMin = Val(_stop);
            _cfg.SysAudio = _sys.Checked;
            _cfg.Mic = _mic.Checked;
            bool bubbleChanged = _cfg.Bubble != _bubble.Checked;
            _cfg.Bubble = _bubble.Checked;
            _cfg.StreamRes = Val(_sres);
            _cfg.StreamFps = Val(_sfps);
            _cfg.StreamQuality = Val(_sq);
            _cfg.StreamAudio = _saud.Checked;
            _cfg.H264 = _h264.Checked;
            _cfg.Save();
            if (bubbleChanged) _applyBubble();
            RefreshState();
        }

        private void RefreshState()
        {
            bool rec = _ctl.Recording;
            bool str = _stream.Running;

            _rec.Text = rec ? "■  Detener" : "●  Grabar";
            Theme.Paint(_rec, Theme.Danger, Color.White);
            _pause.Visible = rec;
            _pause.Text = _ctl.Paused ? "Continuar" : "Pausar";
            foreach (var c in new Control[] { _res, _fps, _vid, _sys, _mic }) c.Enabled = !rec;
            _aud.Enabled = !rec && (_sys.Checked || _mic.Checked);
            var t = _ctl.Elapsed;
            _state.Text = !rec ? "Listo para grabar"
                : string.Format("{0}  {1:00}:{2:00}:{3:00}", _ctl.Paused ? "En pausa" : "Grabando…", (int)t.TotalHours, t.Minutes, t.Seconds);

            _strBtn.Text = str ? "■  Detener transmisión" : "▶  Transmitir por la red";
            Theme.Paint(_strBtn, str ? Theme.Surface : Theme.Accent, str ? Theme.Text : Theme.OnAccent);
            foreach (var c in new Control[] { _h264, _sres, _sfps, _sq, _saud }) c.Enabled = !str;
            _qr.Visible = _url.Visible = _copy.Visible = _show.Visible = str;
            string url = str ? _stream.Url : null;
            if (url != _qrUrl)
            {
                _qrUrl = url;
                var old = _qr.Image;
                _qr.Image = url == null ? null : Qr(url);
                if (old != null) old.Dispose();
                _url.Text = url ?? "";
                _url.UseSystemPasswordChar = true;
                _show.Text = "Mostrar enlace";
            }

            _ytBtn.Text = _yt.Running ? "■  Terminar directo" : "En vivo en YouTube";
            Theme.Paint(_ytBtn, _yt.Running ? Theme.Danger : Theme.Surface, _yt.Running ? Color.White : Theme.Text);
            _key.Enabled = !_yt.Running;
        }

        private static Bitmap Qr(string text)
        {
            using (var gen = new QRCodeGenerator())
            using (var data = gen.CreateQrCode(text, QRCodeGenerator.ECCLevel.M))
            {
                int n = data.ModuleMatrix.Count;
                var bmp = new Bitmap(n * 5, n * 5);
                using (var g = Graphics.FromImage(bmp))
                {
                    g.Clear(Color.White);
                    for (int y = 0; y < n; y++)
                        for (int x = 0; x < n; x++)
                            if (data.ModuleMatrix[y][x]) g.FillRectangle(Brushes.Black, x * 5, y * 5, 5, 5);
                }
                return bmp;
            }
        }

        protected override void OnFormClosing(FormClosingEventArgs e)
        {
            // Cerrar la ventana solo la oculta: el programa sigue en la bandeja.
            if (e.CloseReason == CloseReason.UserClosing)
            {
                e.Cancel = true;
                Hide();
            }
            base.OnFormClosing(e);
        }
    }
}
