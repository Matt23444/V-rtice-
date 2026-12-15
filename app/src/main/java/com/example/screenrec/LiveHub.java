package com.example.screenrec;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Reparte el flujo fMP4 entre los espectadores. Guarda lo emitido desde el último fotograma clave para
 * que quien entra vea imagen al instante. Si alguien se atrasa, se le vacía la cola y sigue en el próximo clave.
 */
public final class LiveHub {

    public static final class Client {
        public final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(400);
        private boolean waitingKey = true;
    }

    private static final int MAX_CACHE = 6 * 1024 * 1024;

    private final CopyOnWriteArrayList<Client> clients = new CopyOnWriteArrayList<>();
    private final List<byte[]> gop = new ArrayList<>();
    private int gopBytes = 0;
    private volatile byte[] init;
    private volatile String codecs = "";
    private volatile int drops = 0;
    /** Se llama al entrar o salir un espectador. */
    public volatile Runnable onClients;

    public void setInit(byte[] data, String codecs) {
        this.codecs = codecs;
        this.init = data;
    }

    public byte[] init() { return init; }
    public String codecs() { return codecs; }
    public int count() { return clients.size(); }

    /** Cuántas veces se atascó un espectador desde la última consulta (para bajar la calidad). */
    public synchronized int takeDrops() {
        int d = drops;
        drops = 0;
        return d;
    }

    public synchronized void push(byte[] fragment, boolean videoKey) {
        if (videoKey) {
            gop.clear();
            gopBytes = 0;
        }
        if (videoKey || !gop.isEmpty()) {
            gop.add(fragment);
            gopBytes += fragment.length;
            if (gopBytes > MAX_CACHE) {
                gop.clear();
                gopBytes = 0;
            }
        }
        for (Client c : clients) {
            if (c.waitingKey) {
                if (!videoKey) continue;
                c.waitingKey = false;
            }
            if (!c.queue.offer(fragment)) {
                c.queue.clear();
                c.waitingKey = true;
                drops++;
            }
        }
    }

    public synchronized void clearCache() {
        gop.clear();
        gopBytes = 0;
    }

    public Client add() {
        Client c = new Client();
        synchronized (this) {
            if (!gop.isEmpty() && gop.size() <= 300) {
                for (byte[] f : gop) c.queue.offer(f);
                c.waitingKey = false;
            }
            clients.add(c);
        }
        Runnable r = onClients;
        if (r != null) r.run();
        return c;
    }

    public void remove(Client c) {
        clients.remove(c);
        Runnable r = onClients;
        if (r != null) r.run();
    }
}
