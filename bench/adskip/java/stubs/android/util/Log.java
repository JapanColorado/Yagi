package android.util;

/** JVM stand-in for android.util.Log: the bench prints warnings and errors only. */
public final class Log {
    private Log() {
    }

    public static int v(String tag, String msg) { return 0; }
    public static int d(String tag, String msg) { return 0; }
    public static int i(String tag, String msg) { return 0; }
    public static int w(String tag, String msg) { System.err.println("W/" + tag + ": " + msg); return 0; }
    public static int w(String tag, String msg, Throwable t) { System.err.println("W/" + tag + ": " + msg + " " + t); return 0; }
    public static int e(String tag, String msg) { System.err.println("E/" + tag + ": " + msg); return 0; }
    public static int e(String tag, String msg, Throwable t) { System.err.println("E/" + tag + ": " + msg + " " + t); return 0; }
}
