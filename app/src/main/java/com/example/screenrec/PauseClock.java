package com.example.screenrec;

import java.util.Arrays;

/** Lógica pura de pausas: convierte marcas de tiempo reales en marcas sin el tiempo pausado. */
final class PauseClock {
    private long[] starts = new long[8];
    private long[] ends = new long[8];
    private int n = 0;
    private long open = -1;
    private long done = 0;

    synchronized void pause(long t) {
        if (open >= 0) return;
        open = t;
    }

    synchronized void resume(long t) {
        if (open < 0) return;
        if (t < open) t = open;
        if (n == starts.length) {
            starts = Arrays.copyOf(starts, n * 2);
            ends = Arrays.copyOf(ends, n * 2);
        }
        starts[n] = open;
        ends[n] = t;
        n++;
        done += t - open;
        open = -1;
    }

    synchronized boolean isPaused() { return open >= 0; }

    /** Suma de las pausas ya terminadas. */
    synchronized long totalPaused() { return done; }

    /** Devuelve -1 si t cae dentro de una pausa; si no, t menos el tiempo pausado antes de t. */
    synchronized long map(long t) {
        long sub = 0;
        for (int i = 0; i < n; i++) {
            if (t >= ends[i]) sub += ends[i] - starts[i];
            else if (t >= starts[i]) return -1;
        }
        if (open >= 0 && t >= open) return -1;
        return t - sub;
    }
}
