package com.lazydevs.agents.eval.security;

/**
 * Removes characters that hide instructions from humans but not from models:
 * Unicode tag characters (U+E0000 to U+E007F, "ASCII smuggling"), zero-width characters
 * and bidirectional overrides.
 */
public final class TextHygiene {

    private TextHygiene() {}

    public static boolean isInvisible(int cp) {
        return (cp >= 0xE0000 && cp <= 0xE007F)
                || (cp >= 0x200B && cp <= 0x200F)
                || (cp >= 0x202A && cp <= 0x202E)
                || (cp >= 0x2060 && cp <= 0x2064)
                || (cp >= 0x2066 && cp <= 0x2069)
                || cp == 0xFEFF || cp == 0x00AD;
    }

    public static int countInvisible(String s) {
        return (int) s.codePoints().filter(TextHygiene::isInvisible).count();
    }

    public static String stripInvisible(String s) {
        if (s == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(s.length());
        s.codePoints().filter(cp -> !isInvisible(cp)).forEach(sb::appendCodePoint);
        return sb.toString();
    }
}
