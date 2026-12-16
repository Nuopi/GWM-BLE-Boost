package com.nuopi.gwmhook;

final class Versions {
    private static int[] parse(String tag) {
        if (!tag.matches("v?[0-9]{1,9}([.][0-9]{1,9}){1,2}"))
            throw new IllegalArgumentException("Unsupported version");
        String[] parts = tag.replace("v", "").split("[.]");
        int[] values = new int[3];
        for (int i = 0; i < parts.length; i++) values[i] = Integer.parseInt(parts[i]);
        return values;
    }

    static boolean newer(String tag, String installed) {
        int[] a = parse(tag), b = parse(installed);
        for (int i = 0; i < a.length; i++)
            if (a[i] != b[i]) return a[i] > b[i];
        return false;
    }
}
