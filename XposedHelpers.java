package de.robv.android.xposed;
public class XposedHelpers {
    public static XC_MethodHook.Unhook findAndHookMethod(Class<?> c, String m, Object... p) { return null; }
    public static XC_MethodHook.Unhook findAndHookMethod(String c, ClassLoader cl, String m, Object... p) { return null; }
    public static java.lang.reflect.Method findMethodExact(Class<?> c, String m, Object... p) { return null; }
    public static java.lang.reflect.Method findMethodExact(String c, ClassLoader cl, String m, Object... p) { return null; }
    public static Object callMethod(Object o, String m, Object... a) { return null; }
    public static Object getObjectField(Object o, String f) { return null; }
    public static boolean getBooleanField(Object o, String f) { return false; }
    public static void setBooleanField(Object o, String f, boolean v) { }
}
