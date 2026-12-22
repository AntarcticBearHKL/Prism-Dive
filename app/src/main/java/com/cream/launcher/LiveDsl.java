package com.cream.launcher;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Line-oriented action DSL for PRISM DIVE live turns. The model emits one
 * compact command per line; {@link LiveAgentSession} parses and executes each
 * completed line while the rest of the response is still streaming.
 */
final class LiveDsl {
    static final String SAY = "say";
    static final String DONE = "done";
    static final String ASK = "ask";
    static final String CONFIRM = "confirm";
    static final String SILENT = "silent";
    static final String TAP = "tap";
    static final String LONG_PRESS = "longpress";
    static final String TYPE = "type";
    static final String ENTER = "enter";
    static final String SCROLL = "scroll";
    static final String SWIPE = "swipe";
    static final String PRESS_KEY = "press_key";
    static final String OPEN = "open";
    static final String WAIT = "wait";
    static final String CIRCLE = "circle";
    static final String HIGHLIGHT = "highlight";
    static final String ARROW = "arrow";
    static final String LINE = "line";
    static final String LABEL = "label";
    static final String TAPMARK = "tapmark";
    static final String CLEAR = "clear";
    static final String MODE = "mode";
    static final String NOOP = "noop";
    static final String INVALID = "invalid";
    static final String SAY_LOCAL = "say_local";

    static final class Action {
        String kind = "";
        String raw = "";
        String eid = "";
        String text = "";
        String direction = "";
        int x = -1;
        int y = -1;
        int x2 = -1;
        int y2 = -1;
        int r = 48;
        int ms = -1;
        boolean submit;
        boolean hasPoint;

        boolean isControl() {
            return TAP.equals(kind) || LONG_PRESS.equals(kind) || TYPE.equals(kind) || ENTER.equals(kind)
                    || SCROLL.equals(kind) || SWIPE.equals(kind) || PRESS_KEY.equals(kind)
                    || OPEN.equals(kind);
        }

        boolean isAnnotation() {
            return CIRCLE.equals(kind) || HIGHLIGHT.equals(kind) || ARROW.equals(kind)
                    || LINE.equals(kind) || LABEL.equals(kind) || TAPMARK.equals(kind)
                    || CLEAR.equals(kind);
        }

        boolean isTerminal() {
            return DONE.equals(kind) || ASK.equals(kind) || SILENT.equals(kind);
        }

        String targetSummary() {
            switch (kind) {
                case TAP:
                    return "点击" + (hasPoint ? " " + x + "," + y : " " + eid);
                case LONG_PRESS:
                    return "长按" + (hasPoint ? " " + x + "," + y : " " + eid);
                case TYPE:
                    return (submit ? "输入并提交：" : "输入：") + shorten(text, 36);
                case ENTER:
                    return "按下回车";
                case SCROLL:
                    return "滑动 " + direction;
                case SWIPE:
                    return "划动 " + x + "," + y + " → " + x2 + "," + y2;
                case PRESS_KEY:
                    return "按键 " + text;
                case OPEN:
                    return "打开 " + text;
                case CONFIRM:
                    return "确认：" + shorten(text, 48);
                case WAIT:
                    return "等待 " + ms + "ms";
                case MODE:
                    return "切换模式 " + text;
                default:
                    return kind;
            }
        }

        String label() {
            return hasPoint ? kind + "@" + x + "," + y : (eid.isEmpty() ? kind : kind + "@" + eid);
        }
    }

    private LiveDsl() {
    }

    /**
     * Parses one line. Returns null for structural noise (markdown fences,
     * JSON fragments) that should simply be skipped.
     */
    static Action parseLine(String rawLine) {
        if (rawLine == null) return null;
        String line = rawLine.replace("\r", "").replace("\uFEFF", "").trim();
        if (line.isEmpty()) return null;
        if (line.startsWith("```")) return null;
        if (line.startsWith("{") || line.startsWith("}") || line.startsWith("[") || line.startsWith("]")
                || line.startsWith("<") || line.startsWith("//")) {
            return null;
        }
        // Models occasionally decorate commands with bullets or bold markers.
        while (line.length() > 1) {
            if (line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ")
                    || line.startsWith("> ")) {
                line = line.substring(2).trim();
            } else if (line.startsWith("**") && line.endsWith("**") && line.length() > 4) {
                line = line.substring(2, line.length() - 2).trim();
            } else if (line.startsWith("`") && line.endsWith("`") && line.length() > 2) {
                line = line.substring(1, line.length() - 1).trim();
            } else {
                break;
            }
        }
        if (line.isEmpty() || line.startsWith("```")) return null;

        int split = 0;
        while (split < line.length() && !Character.isWhitespace(line.charAt(split))
                && line.charAt(split) != ':' && line.charAt(split) != '：') {
            split++;
        }
        String word = line.substring(0, split).toLowerCase(Locale.ROOT).replace("_", "")
                .replace("-", "");
        if (split < line.length() && (line.charAt(split) == ':' || line.charAt(split) == '：')) {
            split++;
        }
        String rest = split < line.length() ? line.substring(split).trim() : "";
        // Also accept "command: args" and "command:args" where the colon had no space.
        Action action = new Action();
        action.raw = line;
        switch (word) {
            case "say":
            case "speak":
            case "tell":
                action.kind = SAY;
                action.text = cleanText(rest);
                return action.text.isEmpty() ? null : action;
            case "done":
            case "finish":
                action.kind = DONE;
                action.text = cleanText(rest);
                return action;
            case "ask":
            case "question":
                action.kind = ASK;
                action.text = cleanText(rest);
                return action;
            case "confirm":
            case "approve":
                action.kind = CONFIRM;
                action.text = cleanText(rest);
                if (action.text.isEmpty()) action.text = "这个动作可能无法撤销，要继续吗？";
                return action;
            case "silent":
            case "none":
            case "noop":
            case "pass":
                action.kind = SILENT.equals(word) || "none".equals(word) ? SILENT : NOOP;
                return action;
            case "tap":
            case "click": {
                action.kind = TAP;
                String[] p = tokens(rest);
                if (p.length >= 1 && isEid(p[0])) {
                    action.eid = p[0].toLowerCase(Locale.ROOT);
                    return action;
                }
                if (p.length >= 2) {
                    action.x = number(p[0], -1);
                    action.y = number(p[1], -1);
                    if (validPoint(action.x, action.y)) {
                        action.hasPoint = true;
                        return action;
                    }
                }
                action.kind = INVALID;
                action.text = "tap 需要 eid 或 x y（0–1000）";
                return action;
            }
            case "longpress":
            case "longclick": {
                action.kind = LONG_PRESS;
                String[] p = tokens(rest);
                if (p.length >= 1 && isEid(p[0])) {
                    action.eid = p[0].toLowerCase(Locale.ROOT);
                    return action;
                }
                if (p.length >= 2) {
                    action.x = number(p[0], -1);
                    action.y = number(p[1], -1);
                    if (validPoint(action.x, action.y)) {
                        action.hasPoint = true;
                        return action;
                    }
                }
                action.kind = INVALID;
                action.text = "longpress 需要 eid 或 x y（0–1000）";
                return action;
            }
            case "type":
            case "input":
            case "fill": {
                action.kind = TYPE;
                String body = rest;
                int firstSpace = firstSpace(body);
                String first = firstSpace < 0 ? body : body.substring(0, firstSpace);
                if (!isEid(first)) {
                    action.kind = INVALID;
                    action.text = "type 需要 eid，例如 type e12 你好 | submit";
                    return action;
                }
                action.eid = first.toLowerCase(Locale.ROOT);
                String content = firstSpace < 0 ? "" : body.substring(firstSpace).trim();
                String lower = content.toLowerCase(Locale.ROOT);
                if (lower.endsWith("| submit") || lower.endsWith("|| submit")
                        || lower.endsWith("| enter") || lower.endsWith("|| enter")) {
                    action.submit = true;
                    int cut = content.lastIndexOf('|');
                    // Drop the separator and the optional second bar.
                    while (cut > 0 && content.charAt(cut - 1) == '|') cut--;
                    content = content.substring(0, cut).trim();
                }
                action.text = cleanText(content);
                return action;
            }
            case "enter":
            case "submit": {
                action.kind = ENTER;
                return action;
            }
            case "scroll": {
                action.kind = SCROLL;
                String[] p = tokens(rest);
                if (p.length == 0) {
                    action.kind = INVALID;
                    action.text = "scroll 需要方向 up/down/left/right";
                    return action;
                }
                String dir = normalizeDirection(p[0]);
                if (dir.isEmpty()) {
                    action.kind = INVALID;
                    action.text = "scroll 方向无效";
                    return action;
                }
                action.direction = dir;
                if (p.length > 1 && isEid(p[1])) action.eid = p[1].toLowerCase(Locale.ROOT);
                return action;
            }
            case "swipe": {
                String[] p = tokens(rest);
                if (p.length == 1) {
                    String dir = normalizeDirection(p[0]);
                    if (!dir.isEmpty()) {
                        action.kind = SWIPE;
                        if ("up".equals(dir)) {
                            action.x = 500; action.y = 720; action.x2 = 500; action.y2 = 300;
                        } else if ("down".equals(dir)) {
                            action.x = 500; action.y = 300; action.x2 = 500; action.y2 = 720;
                        } else if ("left".equals(dir)) {
                            action.x = 720; action.y = 500; action.x2 = 300; action.y2 = 500;
                        } else {
                            action.x = 300; action.y = 500; action.x2 = 720; action.y2 = 500;
                        }
                        action.ms = 280;
                        action.direction = dir;
                        return action;
                    }
                }
                if (p.length >= 4) {
                    action.kind = SWIPE;
                    action.x = number(p[0], -1);
                    action.y = number(p[1], -1);
                    action.x2 = number(p[2], -1);
                    action.y2 = number(p[3], -1);
                    action.ms = p.length >= 5 ? clamp(number(p[4], 300), 80, 2500) : 300;
                    if (validPoint(action.x, action.y) && validPoint(action.x2, action.y2)) {
                        return action;
                    }
                }
                action.kind = INVALID;
                action.text = "swipe 需要 x1 y1 x2 y2 [ms]";
                return action;
            }
            case "back":
            case "home":
            case "recents":
            case "notifications":
            case "notification":
            case "shade":
                action.kind = PRESS_KEY;
                action.text = word.startsWith("notification") || "shade".equals(word) ? "notifications" : word;
                return action;
            case "open":
            case "openapp":
            case "launch": {
                action.kind = OPEN;
                action.text = stripQuotes(rest);
                if (action.text.isEmpty()) {
                    action.kind = INVALID;
                    action.text = "open 需要应用名或包名";
                }
                return action;
            }
            case "wait":
            case "sleep": {
                action.kind = WAIT;
                String[] p = tokens(rest);
                action.ms = clamp(p.length == 0 ? 300 : number(p[0], 300), 60, 3000);
                action.direction = "wait";
                return action;
            }
            case "circle":
            case "ring": {
                action.kind = CIRCLE;
                String[] p = tokens(rest);
                if (p.length < 3) {
                    action.kind = INVALID;
                    action.text = "circle 需要 x y r [标签]";
                    return action;
                }
                action.x = number(p[0], -1);
                action.y = number(p[1], -1);
                action.r = clamp(number(p[2], 48), 12, 600);
                action.text = cleanText(afterTokens(rest, 3));
                if (!validPoint(action.x, action.y)) {
                    action.kind = INVALID;
                    action.text = "circle 坐标无效";
                }
                return action;
            }
            case "highlight":
            case "box": {
                action.kind = HIGHLIGHT;
                String[] p = tokens(rest);
                if (p.length < 4) {
                    action.kind = INVALID;
                    action.text = "highlight 需要 x1 y1 x2 y2 [标签]";
                    return action;
                }
                action.x = number(p[0], -1);
                action.y = number(p[1], -1);
                action.x2 = number(p[2], -1);
                action.y2 = number(p[3], -1);
                action.text = cleanText(afterTokens(rest, 4));
                if (!validPoint(action.x, action.y) || !validPoint(action.x2, action.y2)) {
                    action.kind = INVALID;
                    action.text = "highlight 坐标无效";
                }
                return action;
            }
            case "arrow":
            case "line": {
                action.kind = "arrow".equals(word) ? ARROW : LINE;
                String[] p = tokens(rest);
                if (p.length < 4) {
                    action.kind = INVALID;
                    action.text = word + " 需要 x1 y1 x2 y2 [标签]";
                    return action;
                }
                action.x = number(p[0], -1);
                action.y = number(p[1], -1);
                action.x2 = number(p[2], -1);
                action.y2 = number(p[3], -1);
                action.text = cleanText(afterTokens(rest, 4));
                if (!validPoint(action.x, action.y) || !validPoint(action.x2, action.y2)) {
                    action.kind = INVALID;
                    action.text = word + " 坐标无效";
                }
                return action;
            }
            case "label":
            case "plaque":
            case "note":
            case "text": {
                action.kind = LABEL;
                String[] p = tokens(rest);
                if (p.length < 3) {
                    action.kind = INVALID;
                    action.text = "label 需要 x y 文本";
                    return action;
                }
                action.x = number(p[0], -1);
                action.y = number(p[1], -1);
                action.text = cleanText(afterTokens(rest, 2));
                if (!validPoint(action.x, action.y) || action.text.isEmpty()) {
                    action.kind = INVALID;
                    action.text = "label 参数无效";
                }
                return action;
            }
            case "tapmark":
            case "point": {
                action.kind = TAPMARK;
                String[] p = tokens(rest);
                if (p.length < 2) {
                    action.kind = INVALID;
                    action.text = "tapmark 需要 x y [标签]";
                    return action;
                }
                action.x = number(p[0], -1);
                action.y = number(p[1], -1);
                action.text = cleanText(afterTokens(rest, 2));
                if (!validPoint(action.x, action.y)) {
                    action.kind = INVALID;
                    action.text = "tapmark 坐标无效";
                }
                return action;
            }
            case "clear":
            case "clearannotations":
                action.kind = CLEAR;
                return action;
            case "mode": {
                action.kind = MODE;
                String[] p = tokens(rest);
                String value = p.length == 0 ? "" : p[0].toLowerCase(Locale.ROOT);
                if ("drive".equals(value) || "control".equals(value) || "操控".equals(value)) {
                    action.text = "drive";
                } else if ("guide".equals(value) || "讲解".equals(value) || "annotate".equals(value)) {
                    action.text = "guide";
                } else {
                    action.kind = INVALID;
                    action.text = "mode 需要 drive 或 guide";
                }
                return action;
            }
            case "observe":
            case "look":
                action.kind = NOOP;
                return action;
            default:
                break;
        }

        // Unrecognized lines: keep natural-language progress notes as speech,
        // but drop obvious markup/code/reasoning noise.
        if (line.startsWith("#") || line.startsWith("|") || line.startsWith("```")) return null;
        if (line.length() > 220) return null;
        if (line.matches("(?is)^(thinking|reasoning|thought|analysis|plan|思考|分析|推理|计划|内心|说明|注意)\\s*[:：].*")) {
            return null;
        }
        action.kind = SAY;
        action.text = cleanText(line);
        return action.text.isEmpty() ? null : action;
    }

    static boolean isEid(String token) {
        return token != null && token.matches("(?i)e\\d{1,4}");
    }

    static boolean validPoint(int x, int y) {
        return x >= 0 && x <= 1000 && y >= 0 && y <= 1000;
    }

    static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    static List<Action> parseAll(String text) {
        List<Action> out = new ArrayList<>();
        if (text == null) return out;
        for (String line : text.split("\\r?\\n")) {
            Action action = parseLine(line);
            if (action != null) out.add(action);
        }
        return out;
    }

    private static int firstSpace(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) return i;
        }
        return -1;
    }

    private static String[] tokens(String value) {
        if (value == null) return new String[0];
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return new String[0];
        return trimmed.split("\\s+");
    }

    private static String afterTokens(String value, int count) {
        if (value == null) return "";
        String trimmed = value.trim();
        int index = 0;
        int seen = 0;
        while (index < trimmed.length() && seen < count) {
            while (index < trimmed.length() && Character.isWhitespace(trimmed.charAt(index))) index++;
            if (index >= trimmed.length()) break;
            while (index < trimmed.length() && !Character.isWhitespace(trimmed.charAt(index))) index++;
            seen++;
        }
        return trimmed.substring(Math.min(index, trimmed.length())).trim();
    }

    private static int number(String token, int fallback) {
        if (token == null) return fallback;
        String cleaned = token.replace(",", "").replace("，", "").trim();
        try {
            return Math.round(Float.parseFloat(cleaned));
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static String normalizeDirection(String token) {
        String value = token == null ? "" : token.toLowerCase(Locale.ROOT);
        if (value.contains("down") || value.contains("next") || value.contains("下")) return "down";
        if (value.contains("up") || value.contains("prev") || value.contains("上")) return "up";
        if (value.contains("left") || value.contains("左")) return "left";
        if (value.contains("right") || value.contains("右")) return "right";
        return "";
    }

    private static String stripQuotes(String value) {
        String v = cleanText(value);
        return v;
    }

    private static String cleanText(String value) {
        if (value == null) return "";
        String v = value.trim();
        if (v.length() >= 2) {
            char first = v.charAt(0);
            char last = v.charAt(v.length() - 1);
            if ((first == '"' && last == '"') || (first == '“' && last == '”')
                    || (first == '「' && last == '」') || (first == '\'' && last == '\'')
                    || (first == '`' && last == '`')) {
                v = v.substring(1, v.length() - 1).trim();
            }
        }
        // Speech-friendly single line.
        v = v.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s{2,}", " ").trim();
        return v;
    }

    private static String shorten(String value, int max) {
        if (value == null) return "";
        String v = value.replace('\n', ' ').trim();
        return v.length() <= max ? v : v.substring(0, max) + "…";
    }
}
