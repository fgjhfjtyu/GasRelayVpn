package hev.htproxy;

/** JNI binding of hev-socks5-tunnel (class name must match the native library's default). */
public class TProxyService {
    static { System.loadLibrary("hev-socks5-tunnel"); }
    public static native void TProxyStartService(String configPath, int fd);
    public static native void TProxyStopService();
    public static native long[] TProxyGetStats();
}
