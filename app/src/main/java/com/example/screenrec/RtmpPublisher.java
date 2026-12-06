package com.example.screenrec;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Emisor RTMP mínimo (sin librerías externas) para transmitir H.264 + AAC a YouTube y similares.
 * Soporta rtmp:// y rtmps://. Todo el envío de red va en un hilo propio con cola acotada:
 * si la red va lenta se descartan fotogramas de video (nunca bloquea al codificador).
 */
public class RtmpPublisher {

    public interface Listener {
        void onError(String reason);
    }

    private static final int CS_PROTO = 2;
    private static final int CS_CMD = 3;
    private static final int CS_AUDIO = 4;
    private static final int CS_VIDEO = 5;
    private static final int CHUNK_OUT = 4096;

    private static class Msg {
        final int csid, type, stream, ts;
        final byte[] data;
        final boolean droppable;
        Msg(int csid, int type, int stream, int ts, byte[] data, boolean droppable) {
            this.csid = csid; this.type = type; this.stream = stream; this.ts = ts;
            this.data = data; this.droppable = droppable;
        }
    }

    private final Listener listener;
    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private volatile boolean open = false;
    private int streamId = 1;
    private int inChunk = 128;
    private long bytesIn = 0;
    private long lastAck = 0;
    private int windowAck = 2500000;
    private final Object writeLock = new Object();
    private final ArrayBlockingQueue<Msg> queue = new ArrayBlockingQueue<>(900);
    private Thread writer;
    private Thread reader;
    private volatile boolean dropUntilKey = false;
    private volatile boolean failed = false;
    private long firstTsUs = Long.MIN_VALUE;

    public RtmpPublisher(Listener l) { this.listener = l; }

    public boolean isOpen() { return open; }

    // ------------------------------------------------------------------ conexión

    /** url: rtmp(s)://host[:puerto]/app/clave . Lanza IOException si falla. */
    public void connect(String url, int timeoutMs) throws IOException {
        boolean tls;
        String rest;
        if (url.startsWith("rtmps://")) { tls = true; rest = url.substring(8); }
        else if (url.startsWith("rtmp://")) { tls = false; rest = url.substring(7); }
        else throw new IOException("La dirección debe empezar por rtmp:// o rtmps://");
        int slash = rest.indexOf('/');
        if (slash < 0) throw new IOException("Falta la ruta en la dirección");
        String hostPort = rest.substring(0, slash);
        String path = rest.substring(slash + 1);
        int s2 = path.indexOf('/');
        if (s2 < 0) throw new IOException("Falta la clave de transmisión");
        String app = path.substring(0, s2);
        String key = path.substring(s2 + 1);
        if (key.isEmpty()) throw new IOException("Falta la clave de transmisión");
        String host = hostPort;
        int port = tls ? 443 : 1935;
        int colon = hostPort.lastIndexOf(':');
        if (colon > 0) {
            host = hostPort.substring(0, colon);
            try { port = Integer.parseInt(hostPort.substring(colon + 1)); }
            catch (NumberFormatException e) { throw new IOException("Puerto inválido"); }
        }
        String tcUrl = (tls ? "rtmps://" : "rtmp://") + hostPort + "/" + app;

        Socket s = new Socket();
        s.setTcpNoDelay(true);
        s.connect(new InetSocketAddress(host, port), timeoutMs);
        if (tls) {
            SSLSocket ss = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(s, host, port, true);
            ss.startHandshake();
            s = ss;
        }
        s.setSoTimeout(timeoutMs);
        socket = s;
        in = new BufferedInputStream(s.getInputStream(), 16384);
        out = new BufferedOutputStream(s.getOutputStream(), 16384);

        try {
            handshake();
            // Tamaño de bloque de salida
            byte[] cs = new byte[4];
            put32(cs, 0, CHUNK_OUT);
            writeMessage(CS_PROTO, 1, 0, 0, cs);
            out.flush();

            // connect
            AmfWriter a = new AmfWriter();
            a.str("connect"); a.num(1);
            a.objStart();
            a.prop("app", app);
            a.prop("type", "nonprivate");
            a.prop("flashVer", "FMLE/3.0 (compatible; Vortice)");
            a.prop("tcUrl", tcUrl);
            a.objEnd();
            writeMessage(CS_CMD, 20, 0, 0, a.bytes());
            out.flush();
            waitResult("connect", 1.0);

            // releaseStream / FCPublish / createStream
            a = new AmfWriter(); a.str("releaseStream"); a.num(2); a.nul(); a.str(key);
            writeMessage(CS_CMD, 20, 0, 0, a.bytes());
            a = new AmfWriter(); a.str("FCPublish"); a.num(3); a.nul(); a.str(key);
            writeMessage(CS_CMD, 20, 0, 0, a.bytes());
            a = new AmfWriter(); a.str("createStream"); a.num(4); a.nul();
            writeMessage(CS_CMD, 20, 0, 0, a.bytes());
            out.flush();
            Object sid = waitResult("createStream", 4.0);
            if (sid instanceof Double) streamId = ((Double) sid).intValue();

            // publish
            a = new AmfWriter(); a.str("publish"); a.num(5); a.nul(); a.str(key); a.str("live");
            writeMessage(CS_CMD + 1, 20, streamId, 0, a.bytes());
            out.flush();
            waitStatus("NetStream.Publish.Start");
        } catch (IOException e) {
            closeQuiet();
            throw e;
        }

        socket.setSoTimeout(0);
        open = true;
        writer = new Thread(this::writeLoop, "rtmp-write");
        writer.setDaemon(true);
        writer.start();
        reader = new Thread(this::readLoop, "rtmp-read");
        reader.setDaemon(true);
        reader.start();
    }

    private void handshake() throws IOException {
        byte[] c1 = new byte[1536];
        new Random().nextBytes(c1);
        put32(c1, 0, 0);
        put32(c1, 4, 0);
        out.write(3);
        out.write(c1);
        out.flush();
        DataInputStream d = new DataInputStream(in);
        int s0 = d.read();
        if (s0 != 3) throw new IOException("El servidor RTMP respondió algo inesperado");
        byte[] s1 = new byte[1536];
        d.readFully(s1);
        byte[] s2 = new byte[1536];
        d.readFully(s2);
        bytesIn += 1 + 1536 * 2;
        // C2 = copia de S1
        out.write(s1);
        out.flush();
    }

    // ------------------------------------------------------------------ envío de mensajes

    /** Escribe un mensaje troceado en bloques. Siempre usa cabecera completa (fmt 0). */
    private void writeMessage(int csid, int type, int stream, int ts, byte[] data) throws IOException {
        synchronized (writeLock) {
            boolean ext = ts >= 0xFFFFFF || ts < 0;
            int pos = 0;
            boolean first = true;
            do {
                int n = Math.min(CHUNK_OUT, data.length - pos);
                if (first) {
                    out.write(csid & 0x3F);   // fmt 0
                    int t = ext ? 0xFFFFFF : ts;
                    out.write((t >> 16) & 0xFF); out.write((t >> 8) & 0xFF); out.write(t & 0xFF);
                    out.write((data.length >> 16) & 0xFF); out.write((data.length >> 8) & 0xFF); out.write(data.length & 0xFF);
                    out.write(type);
                    // stream id: little endian
                    out.write(stream & 0xFF); out.write((stream >> 8) & 0xFF);
                    out.write((stream >> 16) & 0xFF); out.write((stream >> 24) & 0xFF);
                } else {
                    out.write(0xC0 | (csid & 0x3F)); // fmt 3
                }
                if (ext) {
                    out.write((ts >> 24) & 0xFF); out.write((ts >> 16) & 0xFF);
                    out.write((ts >> 8) & 0xFF); out.write(ts & 0xFF);
                }
                out.write(data, pos, n);
                pos += n;
                first = false;
            } while (pos < data.length);
        }
    }

    private void writeLoop() {
        try {
            while (open) {
                Msg m = queue.poll(200, TimeUnit.MILLISECONDS);
                if (m == null) { synchronized (writeLock) { out.flush(); } continue; }
                writeMessage(m.csid, m.type, m.stream, m.ts, m.data);
                if (queue.isEmpty()) synchronized (writeLock) { out.flush(); }
            }
        } catch (Exception e) {
            fail("Se perdió la conexión: " + e.getMessage());
        }
    }

    private void fail(String why) {
        if (failed) return;
        failed = true;
        boolean wasOpen = open;
        open = false;
        closeQuiet();
        if (wasOpen && listener != null) listener.onError(why);
    }

    // ------------------------------------------------------------------ lectura del servidor

    private static class ChunkState {
        int ts, len, type, stream, tsDelta;
        boolean ext;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int got;
    }

    private final Map<Integer, ChunkState> states = new HashMap<>();

    private int readB() throws IOException {
        int b = in.read();
        if (b < 0) throw new IOException("El servidor cerró la conexión");
        bytesIn++;
        return b;
    }

    private void readFully(byte[] b, int off, int len) throws IOException {
        while (len > 0) {
            int n = in.read(b, off, len);
            if (n < 0) throw new IOException("El servidor cerró la conexión");
            off += n; len -= n; bytesIn += n;
        }
    }

    /** Lee un mensaje completo. Devuelve {type, stream, payload}. */
    private Object[] readMessage() throws IOException {
        while (true) {
            int b0 = readB();
            int fmt = b0 >> 6;
            int csid = b0 & 0x3F;
            if (csid == 0) csid = readB() + 64;
            else if (csid == 1) { int lo = readB(); int hi = readB(); csid = hi * 256 + lo + 64; }
            ChunkState st = states.get(csid);
            if (st == null) { st = new ChunkState(); states.put(csid, st); }
            if (fmt == 0) {
                int ts = (readB() << 16) | (readB() << 8) | readB();
                st.len = (readB() << 16) | (readB() << 8) | readB();
                st.type = readB();
                st.stream = readB() | (readB() << 8) | (readB() << 16) | (readB() << 24);
                st.ext = ts == 0xFFFFFF;
                if (st.ext) ts = (readB() << 24) | (readB() << 16) | (readB() << 8) | readB();
                st.ts = ts;
                st.buf.reset(); st.got = 0;
            } else if (fmt == 1) {
                int d = (readB() << 16) | (readB() << 8) | readB();
                st.len = (readB() << 16) | (readB() << 8) | readB();
                st.type = readB();
                st.ext = d == 0xFFFFFF;
                if (st.ext) d = (readB() << 24) | (readB() << 16) | (readB() << 8) | readB();
                st.tsDelta = d;
                st.buf.reset(); st.got = 0;
            } else if (fmt == 2) {
                int d = (readB() << 16) | (readB() << 8) | readB();
                st.ext = d == 0xFFFFFF;
                if (st.ext) d = (readB() << 24) | (readB() << 16) | (readB() << 8) | readB();
                st.tsDelta = d;
                st.buf.reset(); st.got = 0;
            } else {
                if (st.ext) { for (int i = 0; i < 4; i++) readB(); }
            }
            int n = Math.min(inChunk, st.len - st.got);
            if (n > 0) {
                byte[] tmp = new byte[n];
                readFully(tmp, 0, n);
                st.buf.write(tmp, 0, n);
                st.got += n;
            }
            if (st.got >= st.len) {
                byte[] payload = st.buf.toByteArray();
                st.buf.reset(); st.got = 0;
                return new Object[]{st.type, st.stream, payload};
            }
        }
    }

    /** Procesa mensajes de control. Devuelve true si el mensaje era de control (ya atendido). */
    private boolean handleControl(int type, byte[] p) throws IOException {
        switch (type) {
            case 1:
                if (p.length >= 4) inChunk = Math.max(1, get32(p, 0) & 0x7FFFFFFF);
                return true;
            case 3: case 6:
                return true;
            case 5:
                if (p.length >= 4) windowAck = Math.max(1, get32(p, 0));
                return true;
            case 4: {
                int ev = p.length >= 2 ? ((p[0] & 0xFF) << 8) | (p[1] & 0xFF) : -1;
                if (ev == 6 && p.length >= 6) {          // PingRequest -> PingResponse
                    byte[] r = new byte[6];
                    r[0] = 0; r[1] = 7;
                    System.arraycopy(p, 2, r, 2, 4);
                    writeMessage(CS_PROTO, 4, 0, 0, r);
                    synchronized (writeLock) { out.flush(); }
                }
                return true;
            }
            default:
                return false;
        }
    }

    private void maybeAck() throws IOException {
        if (bytesIn - lastAck >= windowAck / 2) {
            lastAck = bytesIn;
            byte[] r = new byte[4];
            put32(r, 0, (int) (bytesIn & 0xFFFFFFFFL));
            writeMessage(CS_PROTO, 3, 0, 0, r);
            synchronized (writeLock) { out.flush(); }
        }
    }

    private void readLoop() {
        try {
            while (open) {
                Object[] m = readMessage();
                int type = (Integer) m[0];
                byte[] p = (byte[]) m[2];
                handleControl(type, p);
                if (type == 20) {
                    List<Object> v = AmfReader.parse(p);
                    if (v.size() > 3 && "onStatus".equals(v.get(0))) {
                        Object info = v.get(3);
                        if (info instanceof Map) {
                            Object level = ((Map<?, ?>) info).get("level");
                            Object code = ((Map<?, ?>) info).get("code");
                            if ("error".equals(level) || (code instanceof String && ((String) code).contains("Failed"))) {
                                fail("El servidor rechazó la transmisión: " + code);
                                return;
                            }
                        }
                    }
                }
                maybeAck();
            }
        } catch (Exception e) {
            if (open) fail("Se perdió la conexión: " + e.getMessage());
        }
    }

    // Esperas durante el arranque (se ejecutan en el hilo que llama a connect)

    private Object waitResult(String what, double txn) throws IOException {
        for (int i = 0; i < 40; i++) {
            Object[] m = readMessage();
            int type = (Integer) m[0];
            byte[] p = (byte[]) m[2];
            if (handleControl(type, p)) continue;
            if (type != 20) continue;
            List<Object> v = AmfReader.parse(p);
            if (v.isEmpty()) continue;
            Object cmd = v.get(0);
            if ("_result".equals(cmd) && v.size() > 1 && v.get(1) instanceof Double && (Double) v.get(1) == txn) {
                return v.size() > 3 ? v.get(3) : null;
            }
            if ("_error".equals(cmd)) {
                throw new IOException("El servidor rechazó «" + what + "»" + describe(v));
            }
        }
        throw new IOException("Sin respuesta del servidor a «" + what + "»");
    }

    private String describe(List<Object> v) {
        for (Object o : v) {
            if (o instanceof Map) {
                Object d = ((Map<?, ?>) o).get("description");
                Object c = ((Map<?, ?>) o).get("code");
                return ": " + (d != null ? d : c);
            }
        }
        return "";
    }

    private void waitStatus(String code) throws IOException {
        for (int i = 0; i < 60; i++) {
            Object[] m = readMessage();
            int type = (Integer) m[0];
            byte[] p = (byte[]) m[2];
            if (handleControl(type, p)) continue;
            if (type != 20) continue;
            List<Object> v = AmfReader.parse(p);
            if (v.size() > 3 && "onStatus".equals(v.get(0)) && v.get(3) instanceof Map) {
                Map<?, ?> info = (Map<?, ?>) v.get(3);
                Object c = info.get("code");
                if (code.equals(c)) return;
                if ("error".equals(info.get("level"))) {
                    throw new IOException("El servidor rechazó la transmisión: " + c
                            + (info.get("description") != null ? " (" + info.get("description") + ")" : ""));
                }
            }
        }
        throw new IOException("El servidor no confirmó la transmisión");
    }

    // ------------------------------------------------------------------ datos de audio/video

    private int tsMs(long ptsUs) {
        if (firstTsUs == Long.MIN_VALUE) firstTsUs = ptsUs;
        long d = (ptsUs - firstTsUs) / 1000;
        return (int) Math.max(0, d);
    }

    private void enqueue(Msg m) {
        if (!open) return;
        if (!queue.offer(m)) {
            if (m.droppable) { dropUntilKey = true; return; }
            // Audio o cabeceras: se hace sitio quitando lo más viejo que se pueda descartar
            for (Msg q : queue) {
                if (q.droppable && queue.remove(q)) break;
            }
            dropUntilKey = true;
            queue.offer(m);
        }
    }

    /** Envía los metadatos del stream (ancho, alto, fps). */
    public void sendMetadata(int width, int height, int fps, int videoKbps, boolean audio, int audioKbps) {
        AmfWriter a = new AmfWriter();
        a.str("@setDataFrame");
        a.str("onMetaData");
        a.ecmaStart(audio ? 12 : 6);
        a.prop("duration", 0.0);
        a.prop("width", width);
        a.prop("height", height);
        a.prop("videodatarate", videoKbps);
        a.prop("framerate", fps);
        a.prop("videocodecid", 7.0);
        if (audio) {
            a.prop("audiodatarate", audioKbps);
            a.prop("audiosamplerate", 44100.0);
            a.prop("audiosamplesize", 16.0);
            a.prop("stereo", true);
            a.prop("audiocodecid", 10.0);
        }
        a.objEnd();
        enqueueRaw(new Msg(CS_AUDIO, 18, streamId, 0, a.bytes(), false));
    }

    private void enqueueRaw(Msg m) { enqueue(m); }

    /** sps y pps sin los 4 bytes de inicio (00 00 00 01). */
    public void sendVideoConfig(byte[] sps, byte[] pps) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0x17); b.write(0); b.write(0); b.write(0); b.write(0);
        b.write(1);
        b.write(sps[1]); b.write(sps[2]); b.write(sps[3]);
        b.write(0xFF);
        b.write(0xE1);
        b.write(sps.length >> 8); b.write(sps.length & 0xFF);
        b.write(sps, 0, sps.length);
        b.write(1);
        b.write(pps.length >> 8); b.write(pps.length & 0xFF);
        b.write(pps, 0, pps.length);
        enqueue(new Msg(CS_VIDEO, 9, streamId, 0, b.toByteArray(), false));
    }

    /** Fotograma H.264 en formato Annex B (como lo entrega MediaCodec). */
    public void sendVideoFrame(byte[] annexB, boolean key, long ptsUs) {
        if (dropUntilKey) {
            if (!key) return;
            dropUntilKey = false;
        }
        List<int[]> nals = splitAnnexB(annexB);
        int total = 5;
        for (int[] n : nals) total += 4 + n[1];
        byte[] d = new byte[total];
        d[0] = (byte) (key ? 0x17 : 0x27);
        d[1] = 1; d[2] = 0; d[3] = 0; d[4] = 0;
        int p = 5;
        for (int[] n : nals) {
            put32(d, p, n[1]);
            System.arraycopy(annexB, n[0], d, p + 4, n[1]);
            p += 4 + n[1];
        }
        enqueue(new Msg(CS_VIDEO, 9, streamId, tsMs(ptsUs), d, !key));
    }

    /** AudioSpecificConfig de AAC-LC, 44,1 kHz, estéreo. */
    public void sendAudioConfig() {
        enqueue(new Msg(CS_AUDIO, 8, streamId, 0, new byte[]{(byte) 0xAF, 0, 0x12, 0x10}, false));
    }

    public void sendAudioFrame(byte[] aac, long ptsUs) {
        byte[] d = new byte[aac.length + 2];
        d[0] = (byte) 0xAF; d[1] = 1;
        System.arraycopy(aac, 0, d, 2, aac.length);
        enqueue(new Msg(CS_AUDIO, 8, streamId, tsMs(ptsUs), d, false));
    }

    /** Devuelve pares {inicio, longitud} de cada NAL en un buffer Annex B. */
    public static List<int[]> splitAnnexB(byte[] b) {
        List<int[]> r = new ArrayList<>();
        int i = 0, n = b.length, start = -1;
        while (i + 2 < n) {
            if (b[i] == 0 && b[i + 1] == 0 && (b[i + 2] == 1 || (b[i + 2] == 0 && i + 3 < n && b[i + 3] == 1))) {
                int sc = b[i + 2] == 1 ? 3 : 4;
                if (start >= 0) r.add(new int[]{start, i - start});
                start = i + sc;
                i += sc;
            } else {
                i++;
            }
        }
        if (start >= 0 && start < n) r.add(new int[]{start, n - start});
        return r;
    }

    public int queued() { return queue.size(); }

    public void close() {
        open = false;
        closeQuiet();
        if (writer != null) writer.interrupt();
    }

    private void closeQuiet() {
        try { if (socket != null) socket.close(); } catch (Exception e) { }
    }

    // ------------------------------------------------------------------ utilidades

    static void put32(byte[] b, int o, int v) {
        b[o] = (byte) (v >> 24); b[o + 1] = (byte) (v >> 16); b[o + 2] = (byte) (v >> 8); b[o + 3] = (byte) v;
    }

    static int get32(byte[] b, int o) {
        return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    // ------------------------------------------------------------------ AMF0

    static class AmfWriter {
        private final ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] bytes() { return o.toByteArray(); }
        void str(String s) {
            byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            o.write(2); o.write(b.length >> 8); o.write(b.length & 0xFF); o.write(b, 0, b.length);
        }
        void num(double d) {
            o.write(0);
            long l = Double.doubleToLongBits(d);
            for (int i = 7; i >= 0; i--) o.write((int) (l >> (i * 8)) & 0xFF);
        }
        void bool(boolean v) { o.write(1); o.write(v ? 1 : 0); }
        void nul() { o.write(5); }
        void objStart() { o.write(3); }
        void ecmaStart(int count) { o.write(8); o.write(0); o.write(0); o.write(0); o.write(count); }
        void objEnd() { o.write(0); o.write(0); o.write(9); }
        private void key(String k) {
            byte[] b = k.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            o.write(b.length >> 8); o.write(b.length & 0xFF); o.write(b, 0, b.length);
        }
        void prop(String k, String v) { key(k); str(v); }
        void prop(String k, double v) { key(k); num(v); }
        void prop(String k, int v) { key(k); num(v); }
        void prop(String k, boolean v) { key(k); bool(v); }
    }

    static class AmfReader {
        private final byte[] b;
        private int p = 0;
        private AmfReader(byte[] b) { this.b = b; }

        static List<Object> parse(byte[] data) {
            List<Object> r = new ArrayList<>();
            AmfReader a = new AmfReader(data);
            try {
                while (a.p < data.length) r.add(a.value());
            } catch (RuntimeException e) {
                // Datos raros: se devuelve lo leído hasta aquí
            }
            return r;
        }

        private int u8() { return b[p++] & 0xFF; }
        private int u16() { int v = ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF); p += 2; return v; }
        private String string(int n) {
            String s = new String(b, p, n, java.nio.charset.StandardCharsets.UTF_8);
            p += n;
            return s;
        }

        private Object value() {
            int t = u8();
            switch (t) {
                case 0: {
                    long l = 0;
                    for (int i = 0; i < 8; i++) l = (l << 8) | u8();
                    return Double.longBitsToDouble(l);
                }
                case 1: return u8() != 0;
                case 2: return string(u16());
                case 3: return object();
                case 5: case 6: return null;
                case 8: { p += 4; return object(); }
                case 10: {
                    int n = (u16() << 16) | u16();
                    List<Object> l = new ArrayList<>();
                    for (int i = 0; i < n; i++) l.add(value());
                    return l;
                }
                case 17: return value();
                default: throw new RuntimeException("tipo AMF " + t);
            }
        }

        private Map<String, Object> object() {
            Map<String, Object> m = new HashMap<>();
            while (true) {
                int n = u16();
                if (n == 0 && b[p] == 9) { p++; break; }
                String k = string(n);
                m.put(k, value());
            }
            return m;
        }
    }
}
