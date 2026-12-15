package com.example.screenrec;

import java.io.ByteArrayOutputStream;

/** MP4 fragmentado (fMP4) para verlo en vivo con MSE: un segmento de inicio y un fragmento por muestra. */
public final class FragMp4Muxer {
    public static final int VIDEO_SCALE = 90000;

    private final int width, height, sampleRate, channels;
    private final byte[] sps, pps;
    private final boolean audio;
    private int sequence = 0;

    /** sps y pps sin código de inicio. sampleRate = 0 si no hay audio. */
    public FragMp4Muxer(int width, int height, byte[] sps, byte[] pps, int sampleRate, int channels) {
        this.width = width;
        this.height = height;
        this.sps = sps;
        this.pps = pps;
        this.sampleRate = sampleRate;
        this.channels = channels;
        this.audio = sampleRate > 0;
    }

    public String codecs() {
        String v = String.format("avc1.%02x%02x%02x", sps[1] & 255, sps[2] & 255, sps[3] & 255);
        return audio ? v + ",mp4a.40.2" : v;
    }

    // ------------------------------------------------------------ inicio

    public byte[] init() {
        byte[] ftyp = box("ftyp", str("isom"), u32(512), str("isomiso5avc1mp41"));
        byte[] mvhd = full("mvhd", 0, 0, u32(0), u32(0), u32(1000), u32(0), u32(0x10000), u16(0x100),
                new byte[10], matrix(), new byte[24], u32(3));
        byte[] video = trak(1, VIDEO_SCALE, "vide", full("vmhd", 0, 1, new byte[8]), avc1(), width, height);
        byte[] trex1 = full("trex", 0, 0, u32(1), u32(1), u32(0), u32(0), u32(0));
        byte[] moov;
        if (audio) {
            byte[] sound = trak(2, sampleRate, "soun", full("smhd", 0, 0, new byte[4]), mp4a(), 0, 0);
            byte[] trex2 = full("trex", 0, 0, u32(2), u32(1), u32(0), u32(0), u32(0));
            moov = box("moov", mvhd, video, sound, box("mvex", trex1, trex2));
        } else {
            moov = box("moov", mvhd, video, box("mvex", trex1));
        }
        return cat(ftyp, moov);
    }

    private byte[] trak(int id, int scale, String handler, byte[] header, byte[] entry, int w, int h) {
        byte[] tkhd = full("tkhd", 0, 7, u32(0), u32(0), u32(id), u32(0), u32(0), new byte[8], u16(0), u16(0),
                u16(id == 2 ? 0x100 : 0), u16(0), matrix(), u32(w << 16), u32(h << 16));
        byte[] mdhd = full("mdhd", 0, 0, u32(0), u32(0), u32(scale), u32(0), u16(0x55c4), u16(0));
        byte[] hdlr = full("hdlr", 0, 0, u32(0), str(handler), new byte[12], str("Vortice\0"));
        byte[] dinf = box("dinf", full("dref", 0, 0, u32(1), full("url ", 0, 1)));
        byte[] stbl = box("stbl", full("stsd", 0, 0, u32(1), entry),
                full("stts", 0, 0, u32(0)), full("stsc", 0, 0, u32(0)),
                full("stsz", 0, 0, u32(0), u32(0)), full("stco", 0, 0, u32(0)));
        return box("trak", tkhd, box("mdia", mdhd, hdlr, box("minf", header, dinf, stbl)));
    }

    private byte[] avc1() {
        byte[] avcC = box("avcC", new byte[]{1, sps[1], sps[2], sps[3], (byte) 0xff, (byte) 0xe1},
                u16(sps.length), sps, new byte[]{1}, u16(pps.length), pps);
        return box("avc1", new byte[6], u16(1), new byte[16], u16(width), u16(height),
                u32(0x480000), u32(0x480000), u32(0), u16(1), new byte[32], u16(24), u16(0xffff), avcC);
    }

    private byte[] mp4a() {
        int[] rates = {96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000};
        int idx = 4;
        for (int i = 0; i < rates.length; i++) if (rates[i] == sampleRate) idx = i;
        int asc = (2 << 11) | (idx << 7) | (channels << 3);          // AAC-LC
        byte[] dsi = desc(5, u16(asc));
        byte[] dcd = desc(4, new byte[]{0x40, 0x15, 0, 0, 0}, u32(128000), u32(128000), dsi);
        byte[] es = desc(3, u16(2), new byte[]{0}, dcd, desc(6, new byte[]{2}));
        return box("mp4a", new byte[6], u16(1), new byte[8], u16(channels), u16(16), u32(0),
                u32(sampleRate << 16), full("esds", 0, 0, es));
    }

    // ------------------------------------------------------------ fragmentos

    /** data: muestra H.264 en formato AVCC (ver toAvcc). Tiempos en unidades de VIDEO_SCALE. */
    public byte[] video(byte[] data, long time, int duration, boolean key) {
        return fragment(1, data, time, duration, key ? 0x02000000 : 0x01010000);
    }

    /** data: trama AAC sin cabecera ADTS. Tiempo en muestras. */
    public byte[] audio(byte[] data, long time) {
        return fragment(2, data, time, 1024, 0x02000000);
    }

    private synchronized byte[] fragment(int track, byte[] data, long time, int duration, int flags) {
        byte[] mfhd = full("mfhd", 0, 0, u32(++sequence));
        byte[] tfhd = full("tfhd", 0, 0x020000, u32(track));
        byte[] tfdt = full("tfdt", 1, 0, u32((int) (time >>> 32)), u32((int) time));
        int moofSize = 8 + mfhd.length + 8 + tfhd.length + tfdt.length + 32;
        byte[] trun = full("trun", 0, 0x000701, u32(1), u32(moofSize + 8), u32(duration), u32(data.length), u32(flags));
        return cat(box("moof", mfhd, box("traf", tfhd, tfdt, trun)), box("mdat", data));
    }

    // ------------------------------------------------------------ H.264

    /** Convierte Annex B en AVCC (longitud + NAL), quitando SPS, PPS y delimitadores. */
    public static byte[] toAvcc(byte[] b, int len) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(len + 16);
        int start = nextStart(b, 0, len);
        while (start < len) {
            int code = nextStart(b, start, len);
            int end = code >= len ? len : code - 3;
            while (end > start && b[end - 1] == 0) end--;
            if (end > start) {
                int type = b[start] & 31;
                if (type != 7 && type != 8 && type != 9) {
                    byte[] n = u32(end - start);
                    out.write(n, 0, 4);
                    out.write(b, start, end - start);
                }
            }
            start = code;
        }
        return out.toByteArray();
    }

    /** Posición justo después del siguiente 00 00 01, o len. */
    private static int nextStart(byte[] b, int from, int len) {
        for (int i = from; i + 2 < len; i++) {
            if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1) return i + 3;
        }
        return len;
    }

    /** Quita el código de inicio de un SPS o PPS. */
    public static byte[] strip(byte[] b) {
        int s = nextStart(b, 0, Math.min(b.length, 5));
        if (s >= Math.min(b.length, 5)) return b;
        byte[] r = new byte[b.length - s];
        System.arraycopy(b, s, r, 0, r.length);
        return r;
    }

    // ------------------------------------------------------------ cajas

    private static byte[] cat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] r = new byte[n];
        int o = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, r, o, p.length);
            o += p.length;
        }
        return r;
    }

    private static byte[] box(String type, byte[]... parts) {
        byte[] body = cat(parts);
        return cat(u32(body.length + 8), str(type), body);
    }

    private static byte[] full(String type, int version, int flags, byte[]... parts) {
        return box(type, u32((version << 24) | flags), cat(parts));
    }

    private static byte[] desc(int tag, byte[]... parts) {
        byte[] body = cat(parts);
        return cat(new byte[]{(byte) tag, (byte) body.length}, body);
    }

    private static byte[] u32(int v) {
        return new byte[]{(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v};
    }

    private static byte[] u16(int v) {
        return new byte[]{(byte) (v >>> 8), (byte) v};
    }

    private static byte[] str(String s) {
        byte[] r = new byte[s.length()];
        for (int i = 0; i < r.length; i++) r[i] = (byte) s.charAt(i);
        return r;
    }

    private static byte[] matrix() {
        return cat(u32(0x10000), u32(0), u32(0), u32(0), u32(0x10000), u32(0), u32(0), u32(0), u32(0x40000000));
    }
}
