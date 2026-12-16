package com.nuopi.gwmhook;

enum Framework {
    VECTOR("Vector", "org.matrix.vector.manager"),
    LSPOSED("LSPosed", "org.lsposed.manager");

    final String label, pkg;
    Framework(String label, String pkg) { this.label = label; this.pkg = pkg; }

    static Framework identify(String value) {
        if (value == null) return null;
        String id = value.toLowerCase(java.util.Locale.ROOT);
        if (id.contains("vector")) return VECTOR;
        if (id.contains("lsposed")) return LSPOSED;
        return null;
    }
}
