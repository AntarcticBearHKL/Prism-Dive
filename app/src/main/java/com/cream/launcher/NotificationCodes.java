package com.cream.launcher;

import java.util.regex.Pattern;

/**
 * Local recognition for verification-code notifications. These never wait for
 * the LLM: they are collected into one time-ordered report immediately and do
 * not create memory, todos, reminders or analyzer threads.
 */
final class NotificationCodes {
    private static final Pattern KEYWORDS = Pattern.compile(
            "验证码|驗證碼|校验码|校驗碼|动态码|動態碼|动态密码|動態密碼|"
                    + "动态口令|確認碼|确认码|安全码|安全碼|登录码|登入碼|"
                    + "短信码|短信碼|一次性密码|一次性密碼|一次性口令|认证码|認證碼|"
                    + "verification\\s*code|verify\\s*code|security\\s*code|"
                    + "confirmation\\s*code|login\\s*code|sign[\\s-]?in\\s*code|"
                    + "one[\\s-]?time\\s*(?:code|password|passcode|pin)|passcode|"
                    + "\\botp\\b|2fa\\s*code|auth(?:entication)?\\s*code",
            Pattern.CASE_INSENSITIVE);

    /** 4-8 digit code, optional letter/hyphen prefix (G-123456), split 3+3, or 6-8 alphanumeric. */
    private static final Pattern CODE_TOKEN = Pattern.compile(
            "(?<![0-9A-Za-z])(?:[A-Za-z][-–—]?)?\\d{4,8}(?![0-9A-Za-z])"
                    + "|(?<![0-9A-Za-z])\\d{3}[\\s-]\\d{3}(?![0-9A-Za-z])"
                    + "|(?<![0-9A-Za-z])(?=[A-Za-z0-9]{6,8}(?![0-9A-Za-z]))"
                    + "(?=[A-Za-z0-9]*\\d)(?=[A-Za-z0-9]*[A-Za-z])[A-Za-z0-9]+");

    private static final Pattern URL = Pattern.compile("https?://\\S+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MASKED_NUMBER = Pattern.compile("\\d{2,4}\\*{2,}\\d{2,4}");
    private static final Pattern DATE = Pattern.compile(
            "\\d{4}[-/年]\\d{1,2}[-/月]\\d{1,2}日?");
    private static final Pattern PHONE = Pattern.compile(
            "\\+?\\d[\\d -]{7,}\\d");
    private static final Pattern CODE_UNIT_AFTER = Pattern.compile(
            "^[\\s)）]*(元|块|折|%|％|分钟|小时|天|个月|年|GB|MB|KB|积分|金币)");
    private static final Pattern MONEY_BEFORE = Pattern.compile(
            "(¥|￥|满|立减|减|省|优惠|券|返现|红包|送)[^，。；\\n]{0,6}$");

    private NotificationCodes() {
    }

    static boolean isVerificationCode(NotificationCenter.Item item) {
        return item != null && isVerificationCode(item.title, item.body);
    }

    static boolean isVerificationCode(String title, String body) {
        String text = normalize((title == null ? "" : title) + "\n"
                + (body == null ? "" : body));
        if (text.trim().isEmpty()) return false;
        if (!KEYWORDS.matcher(text).find()) return false;
        String scrub = URL.matcher(text).replaceAll(" ");
        scrub = MASKED_NUMBER.matcher(scrub).replaceAll(" ");
        scrub = DATE.matcher(scrub).replaceAll(" ");
        scrub = PHONE.matcher(scrub).replaceAll(" ");
        java.util.regex.Matcher token = CODE_TOKEN.matcher(scrub);
        while (token.find()) {
            int start = token.start();
            int end = token.end();
            String after = scrub.substring(end, Math.min(scrub.length(), end + 6));
            if (CODE_UNIT_AFTER.matcher(after).find()) continue;
            String before = scrub.substring(Math.max(0, start - 9), start);
            if (MONEY_BEFORE.matcher(before).find()) continue;
            return true;
        }
        return false;
    }

    private static String normalize(String raw) {
        if (raw == null) return "";
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= '０' && c <= '９') {
                out.append((char) ('0' + (c - '０')));
            } else if (c >= 'Ａ' && c <= 'Ｚ') {
                out.append((char) ('A' + (c - 'Ａ')));
            } else if (c >= 'ａ' && c <= 'ｚ') {
                out.append((char) ('a' + (c - 'ａ')));
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
