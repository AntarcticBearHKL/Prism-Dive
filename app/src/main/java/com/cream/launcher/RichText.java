package com.cream.launcher;

/** Turns a Markdown answer into a short plain-text line for the home feed. */
final class RichText {

    private RichText() {
    }

    static String excerpt(String markdown, int max) {
        if (markdown == null) return "";
        String plain = unescapeLines(markdown);
        plain = plain.replaceAll("(?s)```.*?```", " ");
        plain = plain.replaceAll("!\\[([^\\]]*)\\]\\([^)]*\\)", "$1");
        plain = plain.replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1");
        plain = plain.replaceAll("(?m)^\\s{0,3}#{1,6}\\s*", "");
        plain = plain.replaceAll("(?m)^\\s*[-*+]\\s+", "");
        plain = plain.replaceAll("(?m)^\\s*\\d+[.)]\\s+", "");
        plain = plain.replaceAll("(?m)^\\s*>\\s?", "");
        plain = plain.replaceAll("(?m)^\\s*\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)+\\|?\\s*$", " ");
        plain = plain.replaceAll("(?m)^\\s*\\|(.*)\\|\\s*$", " $1 ");
        plain = plain.replace('|', ' ');
        plain = plain.replaceAll("<[^>]+>", " ");
        plain = plain.replaceAll("[*_`~#]+", " ");
        plain = plain.replaceAll("\\s+", " ").trim();
        if (plain.isEmpty()) return "";

        int cut = Math.min(max, plain.length());
        int sentence = Math.max(plain.lastIndexOf('.', cut), plain.lastIndexOf('。', cut));
        if (sentence > cut * 0.6) cut = sentence + 1;
        String result = plain.substring(0, cut).trim();
        if (plain.length() > cut) result += "…";
        return result;
    }

    /**
     * Some model replies double-escape newlines inside tool arguments, so a
     * stored card contains a literal "\n" instead of a line break. Restore
     * the escapes for display.
     */
    static String unescapeLines(String text) {
        if (text == null || text.isEmpty()) return "";
        if (text.indexOf("\\n") < 0 && text.indexOf("\\r") < 0
                && text.indexOf("\\t") < 0) {
            return text;
        }
        return text
                .replace("\\r\\n", "\n")
                .replace("\\n", "\n")
                .replace("\\r", "\n")
                .replace("\\t", "\t");
    }
}
