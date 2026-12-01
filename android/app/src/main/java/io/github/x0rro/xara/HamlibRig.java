package io.github.x0rro.xara;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Rig control on Hamlib (libhamlib.so, LGPL, see hamlib/README.md) through libxara-rig.so.
 * Adapted from Rattlegram Plus Plus (0BSD).
 * The libraries are only loaded by {@link #load()}, which the app calls once the user turns Hamlib on.
 */
public final class HamlibRig {
    /** One Hamlib rig model, for the model picker. */
    public static final class Model {
        final int id;
        final String manufacturer, name;

        Model(int id, String manufacturer, String name) {
            this.id = id;
            this.manufacturer = manufacturer;
            this.name = name;
        }

        @Override
        public String toString() {
            return manufacturer + " " + name + " (" + id + ")";
        }
    }

    /** Serial settings and supported operations of a model, from Hamlib's capabilities. */
    public static final class ModelInfo {
        final int rateMin, rateMax, dataBits, stopBits, parity;
        final boolean serial, canGetFrequency, canSetFrequency, canSetPtt, canGetPtt, canGetMode, canSetMode;

        ModelInfo(int[] info) {
            rateMin = info[0];
            rateMax = info[1];
            dataBits = info[2];
            stopBits = info[3];
            parity = info[4];
            serial = info[5] == 1; // RIG_PORT_SERIAL
            canGetFrequency = info[6] != 0;
            canSetFrequency = info[7] != 0;
            canSetPtt = info[8] != 0;
            canGetPtt = info.length > 9 && info[9] != 0;
            canGetMode = info.length > 10 && info[10] != 0;
            canSetMode = info.length > 11 && info[11] != 0;
        }
    }

    private static Boolean loaded;
    private static String loadError;

    private static final int PTT_CHECKS = 20; // up to 1 s: some radios (the QMX) report TX slowly over CAT
    private static final long PTT_CHECK_INTERVAL_MS = 50;

    private long handle;
    /** The open model can report whether it is transmitting, so every PTT change is checked. */
    private boolean verifyPtt;

    /** Loads Hamlib and the bridge once; false (see {@link #loadError()}) if this phone cannot run them. */
    static synchronized boolean load() {
        if (loaded == null) {
            try {
                System.loadLibrary("hamlib");
                System.loadLibrary("xara-rig");
                loaded = true;
            } catch (Throwable e) {
                // e.g. a 32-bit x86 phone, which has no Hamlib build
                loadError = e.getMessage();
                loaded = false;
            }
        }
        return loaded;
    }

    static synchronized String loadError() {
        return loadError;
    }

    static String version() {
        return nativeVersion();
    }

    /** All serial-port rig models Hamlib knows, sorted by manufacturer and name. */
    static List<Model> models() {
        List<String> lines = new ArrayList<>();
        nativeListModels(lines);
        List<Model> models = new ArrayList<>();
        for (String line : lines) {
            String[] f = line.split("\t", 3);
            if (f.length < 3)
                continue;
            int id = Integer.parseInt(f[0]);
            int[] info = nativeModelInfo(id);
            if (info != null && new ModelInfo(info).serial)
                models.add(new Model(id, f[1].trim(), f[2].trim()));
        }
        Collections.sort(models, (a, b) -> {
            int c = a.manufacturer.compareToIgnoreCase(b.manufacturer);
            return c != 0 ? c : a.name.compareToIgnoreCase(b.name);
        });
        return models;
    }

    static ModelInfo modelInfo(int model) {
        int[] info = nativeModelInfo(model);
        return info == null ? null : new ModelInfo(info);
    }

    public void open(int model, int baudRate, String serialPath, boolean pttRts) throws RigException {
        close();
        ModelInfo info = modelInfo(model);
        if (info == null)
            throw new RigException("Hamlib does not know rig model " + model);
        String[] parities = {"None", "Odd", "Even", "Mark", "Space"};
        String parity = info.parity >= 0 && info.parity < parities.length ? parities[info.parity] : "None";
        long[] h = new long[1];
        int rc = nativeOpen(model, serialPath, baudRate, info.dataBits, info.stopBits, parity, pttRts, h);
        if (rc != 0 || h[0] == 0)
            throw new RigException(nativeErrorText(rc));
        handle = h[0];
        verifyPtt = info.canGetPtt;
    }

    public void close() {
        if (handle != 0) {
            nativeClose(handle);
            handle = 0;
        }
    }

    public boolean isOpen() {
        return handle != 0;
    }

    public double getFrequency() throws RigException {
        check();
        double hz = nativeGetFreq(handle);
        if (hz < 0)
            throw new RigException(nativeErrorText((int) hz));
        return hz;
    }

    public void setFrequency(double hz) throws RigException {
        check();
        int rc = nativeSetFreq(handle, hz);
        if (rc != 0)
            throw new RigException(nativeErrorText(rc));
    }

    public long[] getMode() throws RigException {
        check();
        long[] mode = new long[2];
        int rc = nativeGetMode(handle, mode);
        if (rc != 0)
            throw new RigException(nativeErrorText(rc));
        return mode;
    }

    public void setMode(long mode, long width) throws RigException {
        check();
        int rc = nativeSetMode(handle, mode, width);
        if (rc != 0)
            throw new RigException(nativeErrorText(rc));
    }

    /**
     * Sets PTT and, where the radio can report it, reads it back: some radios (the FT-857 among them) give no
     * reliable acknowledgement, so "OK" alone does not prove the radio keyed or unkeyed.
     */
    public void setPtt(boolean on) throws RigException {
        check();
        int rc = nativeSetPtt(handle, on);
        if (rc != 0)
            throw new RigException(nativeErrorText(rc));
        if (!verifyPtt)
            return;
        // A radio may take a few tens of milliseconds to switch over
        for (int attempt = 0; ; ++attempt) {
            int state = nativeGetPtt(handle);
            if (state < 0) {
                // The model can report PTT but this radio did not answer: do not trust the command either
                throw new RigException(nativeErrorText(state));
            }
            if ((state != 0) == on)
                return;
            if (attempt == PTT_CHECKS - 1) {
                // Keying: the radio took the command but has not reported TX yet; the modem's PTT lead covers
                // the switch, so carry on. Unkeying must be confirmed: a radio left transmitting is the danger.
                if (on)
                    return;
                throw new RigException("the radio is still transmitting");
            }
            try {
                Thread.sleep(PTT_CHECK_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RigException("interrupted");
            }
        }
    }

    private void check() throws RigException {
        if (handle == 0)
            throw new RigException("Radio not connected");
    }

    private static native void nativeListModels(List<String> out);

    private static native int[] nativeModelInfo(int model);

    private static native int nativeOpen(int model, String path, int baudRate, int dataBits, int stopBits, String parity,
                                         boolean pttRts, long[] handleOut);

    private static native void nativeClose(long handle);

    private static native double nativeGetFreq(long handle);

    private static native int nativeSetFreq(long handle, double hz);

    private static native int nativeSetPtt(long handle, boolean on);

    private static native int nativeGetPtt(long handle);

    private static native int nativeGetMode(long handle, long[] out);

    private static native int nativeSetMode(long handle, long mode, long width);

    private static native String nativeErrorText(int code);

    private static native String nativeVersion();
}
