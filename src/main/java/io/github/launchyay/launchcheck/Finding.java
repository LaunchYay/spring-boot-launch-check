package io.github.launchyay.launchcheck;

import java.util.Locale;

/** One thing that was looked at, and what was found. */
public final class Finding {
    /** How much it matters. */
    public enum Level {
        /** Hurts a launch. */
        MEND,
        /** Needs your judgment. */
        LOOK,
        /** Nothing wrong. */
        OK
    }

    /** How much it matters. */
    public final Level level;
    /** The short name of the check, as {@code -Dleave=} takes it. */
    public final String check;
    /** What was found. */
    public final String found;
    /** Where or how to mend it; empty when there is nothing to do. */
    public final String mend;

    Finding(Level level, String check, String found, String mend) {
        this.level = level;
        this.check = check;
        this.found = found;
        this.mend = mend == null ? "" : mend;
    }

    String json() {
        return "{\"level\":" + quote(level.name().toLowerCase(Locale.ROOT)) + ",\"check\":" + quote(check)
                + ",\"found\":" + quote(found) + ",\"mend\":" + quote(mend) + "}";
    }

    private static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') {
                b.append('\\').append(c);
            } else if (c < 32) {
                b.append(String.format("\\u%04x", (int) c));
            } else {
                b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
