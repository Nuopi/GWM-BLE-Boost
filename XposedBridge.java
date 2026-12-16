package de.robv.android.xposed;
public class XposedBridge {
    public static void log(String s) { }
    public static void log(Throwable t) { }
    public static java.util.Set<XC_MethodHook.Unhook> hookAllMethods(Class<?> c, String m, XC_MethodHook h) { return null; }
}
