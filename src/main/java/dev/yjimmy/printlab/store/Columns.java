package dev.yjimmy.printlab.store;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Makes text fit the schema's columns. Values come from input files, job tickets and exception
 * messages, and one that doesn't fit would fail the whole save, leaving the job's row behind its
 * real state for good. So the database copy is cut short instead, ending in {@code ...}; the
 * job's own files keep the full text. NUL, which PostgreSQL can't store, is dropped.
 */
final class Columns {

    static final int PROPERTY_NAME = 255;
    static final int PROPERTY_VALUE = 2000;
    static final int ERROR_MESSAGE = 4000;
    static final int STEP_NAME = 255;
    static final int QUEUE = 255;
    static final int FORMAT = 16;

    private static final String CUT = "...";

    private Columns() {
    }

    /** {@code text} cut to {@code max} characters, or null if it's null. */
    static String fit(String text, int max) {
        if (text == null) {
            return null;
        }
        String clean = text.indexOf('\0') < 0 ? text : text.replace("\0", "");
        if (clean.length() <= max) {
            return clean;
        }
        int end = max - CUT.length();
        if (Character.isHighSurrogate(clean.charAt(end - 1))) {
            end--;
        }
        return clean.substring(0, end) + CUT;
    }

    /** The properties as stored. Of two names that are cut to the same one, the first is kept. */
    static Map<String, String> fit(Map<String, String> properties) {
        Map<String, String> fitted = new LinkedHashMap<>();
        properties.forEach((name, value) -> fitted.putIfAbsent(
                fit(name, PROPERTY_NAME), fit(value, PROPERTY_VALUE)));
        return fitted;
    }
}
