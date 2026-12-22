package com.cream.launcher;

import android.graphics.Rect;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Local safety gate for real-time screen control. It is intentionally
 * deterministic: the model can request a risky step, but it cannot talk the
 * device into granting it. Anything that sends, pays, deletes, uninstalls or
 * authorizes needs the user's explicit tap or voice confirmation.
 */
final class LiveSafety {
    private static final List<String> DIRECT_RISK = Arrays.asList(
            "发送", "发出", "支付", "付款", "转账", "提现", "购买", "下单", "删除", "移除", "清空",
            "格式化", "卸载", "注销", "退出登录", "拉黑", "举报", "发布", "提交订单", "确认订单",
            "立即支付", "立即购买", "确认支付", "确认转账", "确认删除", "确认卸载", "确认退出",
            "修改密码", "重置密码", "拨号", "呼叫", "充值", "打赏", "订购", "授权", "允许", "同意",
            "签约", "关闭账户", "解绑", "恢复出厂", "确认提交", "提交发布",
            "send", "pay", "buy", "purchase", "delete", "erase", "uninstall", "remove", "transfer",
            "publish", "post", "submit", "call", "dial", "reset", "logout", "log out", "sign out",
            "deactivate", "authorize", "allow", "confirm payment", "confirm purchase"
    );
    private static final List<String> GENERIC_CONFIRM = Arrays.asList(
            "确定", "确认", "是", "好的", "好", "继续", "允许", "同意", "ok", "okay", "yes",
            "confirm", "allow", "continue", "sure", "accept"
    );
    private static final List<String> CONTEXT_RISK = Arrays.asList(
            "确认发送", "确认支付", "确认付款", "确认转账", "确认删除", "永久删除", "清空聊天",
            "清空记录", "删除聊天", "删除对话", "发送消息", "发送给", "立即支付", "确认订单",
            "提交订单", "立即购买", "确认卸载", "退出登录", "恢复出厂", "格式化", "注销账号",
            "解除绑定", "修改密码", "重置密码", "不再提醒", "不可撤销", "无法恢复",
            "confirm payment", "confirm purchase", "delete permanently", "send message",
            "are you sure", "cannot be undone", "irreversible", "uninstall", "log out", "sign out"
    );
    private static final List<String> SEARCH_SAFE = Arrays.asList(
            "搜索", "查找", "search", "find", "query", "filter"
    );
    private static final List<String> SENSITIVE_PACKAGE_KEYS = Arrays.asList(
            "password", "authenticator", "keychain", "keepass", "bitwarden", "1password",
            "lastpass", "dashlane", "keeper", "enpass", "aegis", "andotp",
            "wallet", "paypal", "venmo", "cashapp", "alipay", "unionpay", "bank", "banking",
            "com.eg.android.alipaygphone", "com.tencent.mm.plugin.wallet", "com.icbc", "cmbchina",
            "com.ccbclient", "com.chinamworld", "com.android.bankabc", "com.bankcomm",
            "com.spdb.mobilebank", "com.cgbchina", "com.psbc", "com.chase", "wellsfargo",
            "citibank", "revolut", "monzo", "hsbc", "barclays", "coinbase", "binance",
            "okx", "crypto.com", "metamask", "trustwallet"
    );
    private static final Set<String> STOP_WORDS = new HashSet<>(Arrays.asList(
            "停", "停下", "停止", "停一下", "先停", "别动", "不要动", "暂停", "等一下", "等等",
            "算了", "stop", "pause", "halt", "wait", "cancel"
    ));
    private static final Set<String> ALLOW_WORDS = new HashSet<>(Arrays.asList(
            "允许", "确认", "确定", "可以", "继续", "执行", "好", "好的", "同意", "yes", "ok",
            "okay", "allow", "confirm", "go", "goahead", "doit", "sure"
    ));
    private static final Set<String> CANCEL_WORDS = new HashSet<>(Arrays.asList(
            "取消", "不要", "不用", "算了", "不行", "拒绝", "别", "no", "cancel", "deny", "nope"
    ));

    private LiveSafety() {
    }

    static boolean isSensitivePackage(String packageName) {
        if (packageName == null) return false;
        String pkg = packageName.toLowerCase(Locale.ROOT);
        for (String key : SENSITIVE_PACKAGE_KEYS) {
            if (pkg.contains(key)) return true;
        }
        return false;
    }

    /** Returns a human-readable reason when this control action should pause for approval. */
    static String riskReason(LiveDsl.Action action, CreamAccessibilityService.Snapshot snapshot) {
        if (action == null || snapshot == null) return null;
        switch (action.kind) {
            case LiveDsl.CONFIRM:
                return action.text == null || action.text.trim().isEmpty()
                        ? "这个动作需要你确认" : action.text.trim();
            case LiveDsl.TAP:
            case LiveDsl.LONG_PRESS: {
                String target = targetLabel(action, snapshot);
                String label = target == null ? "" : target;
                if (matchesAny(label, DIRECT_RISK)) {
                    return action.targetSummary() + " · 点「" + clip(label, 24) + "」可能无法撤销";
                }
                String normalized = normalizeLabel(label);
                boolean generic = normalized.isEmpty() || isGenericConfirm(normalized);
                if (generic && contextRisky(snapshot)) {
                    return action.targetSummary() + " · 当前界面似乎在等待不可逆操作确认";
                }
                return null;
            }
            case LiveDsl.TYPE: {
                if (!action.submit) return null;
                String target = targetLabel(action, snapshot);
                String all = (target == null ? "" : target) + " " + allLabels(snapshot);
                if (matchesAny(all, SEARCH_SAFE) && !matchesAny(target == null ? "" : target, DIRECT_RISK)) {
                    // Enter inside an obvious search box is harmless.
                    String targetOnly = target == null ? "" : target;
                    if (matchesAny(targetOnly, SEARCH_SAFE)) return null;
                }
                if (matchesAny(all, DIRECT_RISK) || contextRisky(snapshot)) {
                    return "输入并提交 · " + clip(action.text, 28) + "（可能发送消息、提交表单或触发交易）";
                }
                return null;
            }
            case LiveDsl.ENTER: {
                if (contextRisky(snapshot) || matchesAny(allLabels(snapshot), DIRECT_RISK)) {
                    return "按下回车提交 · 当前界面可能有发送/提交/支付动作";
                }
                return null;
            }
            case LiveDsl.SWIPE:
            case LiveDsl.SCROLL:
            case LiveDsl.PRESS_KEY:
            case LiveDsl.OPEN:
            case LiveDsl.WAIT:
            case LiveDsl.MODE:
                return null;
            default:
                return null;
        }
    }

    static boolean isStopWord(String text) {
        String norm = normalizePhrase(text);
        if (norm.isEmpty()) return false;
        if (STOP_WORDS.contains(norm)) return true;
        return norm.matches("^(停| stop| pause| halt)+$");
    }

    static boolean isAllowWord(String text) {
        return ALLOW_WORDS.contains(normalizePhrase(text));
    }

    static boolean isCancelWord(String text) {
        String norm = normalizePhrase(text);
        if (norm.isEmpty()) return false;
        return CANCEL_WORDS.contains(norm) || norm.startsWith("取消") || norm.startsWith("不要")
                || norm.startsWith("不用") || norm.startsWith("算了");
    }

    static String normalizePhrase(String text) {
        if (text == null) return "";
        return text.toLowerCase(Locale.ROOT)
                .replaceAll("[\\p{Punct}\\s，。！？、；：\"'“”‘’（）()【】\\[\\]…~～]", "").trim();
    }

    private static String targetLabel(LiveDsl.Action action, CreamAccessibilityService.Snapshot snapshot) {
        if (!action.eid.isEmpty()) {
            CreamAccessibilityService.Node node = snapshot.nodes.get(action.eid);
            if (node == null) return "";
            return (node.label == null ? "" : node.label) + " " + (node.viewId == null ? "" : node.viewId)
                    + " " + (node.role == null ? "" : node.role);
        }
        if (action.hasPoint && snapshot.width > 0 && snapshot.height > 0) {
            int px = Math.round(action.x * snapshot.width / 1000f);
            int py = Math.round(action.y * snapshot.height / 1000f);
            CreamAccessibilityService.Node best = null;
            long bestArea = Long.MAX_VALUE;
            for (CreamAccessibilityService.Node node : snapshot.nodes.values()) {
                if (node == null || node.label == null || node.label.trim().isEmpty()) continue;
                Rect rect = new Rect(node.left, node.top, node.right, node.bottom);
                if (!rect.contains(px, py)) continue;
                long area = Math.max(1, rect.width()) * (long) Math.max(1, rect.height());
                if (area < bestArea) {
                    bestArea = area;
                    best = node;
                }
            }
            if (best != null) return best.label + " " + (best.viewId == null ? "" : best.viewId);
        }
        return "";
    }

    private static boolean contextRisky(CreamAccessibilityService.Snapshot snapshot) {
        String all = allLabels(snapshot);
        return matchesAny(all, CONTEXT_RISK);
    }

    private static String allLabels(CreamAccessibilityService.Snapshot snapshot) {
        if (snapshot == null || snapshot.nodes == null) return "";
        StringBuilder out = new StringBuilder();
        for (CreamAccessibilityService.Node node : snapshot.nodes.values()) {
            if (node == null) continue;
            if (node.label != null && !node.label.isEmpty()) out.append(node.label).append(' ');
            if (node.viewId != null && !node.viewId.isEmpty()) out.append(node.viewId).append(' ');
        }
        return out.toString();
    }

    private static boolean matchesAny(String text, List<String> keywords) {
        if (text == null || text.isEmpty()) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        for (String keyword : keywords) {
            if (containsKeyword(lower, keyword)) return true;
        }
        return false;
    }

    private static boolean containsKeyword(String lowerText, String keyword) {
        String kw = keyword.toLowerCase(Locale.ROOT);
        if (kw.matches("[a-z0-9 ._-]+")) {
            return lowerText.matches("(?s).*(?<![a-z0-9])" + java.util.regex.Pattern.quote(kw)
                    + "(?![a-z0-9]).*");
        }
        return lowerText.contains(kw);
    }

    private static boolean isGenericConfirm(String normalized) {
        for (String keyword : GENERIC_CONFIRM) {
            String kw = keyword.toLowerCase(Locale.ROOT);
            if (normalized.equals(kw) || normalized.equals(kw + "吗") || normalized.equals(kw + "吧")) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeLabel(String label) {
        if (label == null) return "";
        return label.toLowerCase(Locale.ROOT).replaceAll("[\\p{Punct}\\s，。！？、；：\"'“”‘’（）()【】\\[\\]…~～]", "").trim();
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        String v = value.replace('\n', ' ').trim();
        return v.length() <= max ? v : v.substring(0, max) + "…";
    }
}
