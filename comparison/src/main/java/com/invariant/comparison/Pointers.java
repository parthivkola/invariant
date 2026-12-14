package com.invariant.comparison;

/** Shared JSON Pointer addressing for schema, redaction and comparison. */
public final class Pointers {
    private Pointers() {}

    public static boolean valid(String value) {
        if (value == null || (!value.isEmpty() && value.charAt(0) != '/')) {
            return false;
        }
        for (int index = 0; index < value.length(); index++) {
            if (value.charAt(index) == '~' && (++index == value.length()
                    || (value.charAt(index) != '0' && value.charAt(index) != '1'))) {
                return false;
            }
        }
        return true;
    }

    public static String token(String value) {
        return value.replace("~", "~0").replace("/", "~1");
    }

    public static String child(String parent, String name) {
        return parent + "/" + token(name);
    }

    public static boolean covers(String parent, String path) {
        return path.equals(parent) || path.startsWith(parent + "/");
    }
}
