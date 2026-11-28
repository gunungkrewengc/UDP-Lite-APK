package hev.sockstun;

public class TProxyService {
    private static volatile boolean loaded = false;
    private static volatile String loadError = null;

    public static synchronized boolean ensureLoaded() {
        if (loaded) return true;
        try {
            System.loadLibrary("hev-socks5-tunnel");
            loaded = true;
            loadError = null;
            return true;
        } catch (Throwable t) {
            loadError = t.getClass().getSimpleName() + ": " + t.getMessage();
            return false;
        }
    }

    public static String getLoadError() {
        return loadError;
    }

    public static void startSafe(String configPath, String configYaml, int fd) {
        if (!ensureLoaded()) {
            throw new IllegalStateException("Gagal memuat libhev-socks5-tunnel.so -> " + loadError);
        }
        TProxyStartService(configPath, fd);
    }

    public static void stopSafe() {
        if (!loaded) return;
        TProxyStopService();
    }

    public static long[] getStatsSafe() {
        if (!loaded) return new long[]{0L, 0L, 0L, 0L};
        return TProxyGetStats();
    }

    public static native void TProxyStartService(String configPath, int fd);
    public static native void TProxyStopService();
    public static native long[] TProxyGetStats();
}
