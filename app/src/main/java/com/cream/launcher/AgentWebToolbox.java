package com.cream.launcher;

import android.app.Activity;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Keyless web search with a Bing fallback, and a page/JSON reader. */
final class AgentWebToolbox {
    private static final String USER_AGENT =
            "Mozilla/5.0 (Android; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";
    private static final String HTML_ACCEPT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";
    private static final int MAX_BODY = 5_000_000;

    private AgentWebToolbox() {
    }

    static AgentToolbox.Result run(Activity activity, String name, JSONObject args) {
        try {
            if ("web_search".equals(name)) return search(args);
            if ("fetch_webpage".equals(name)) return fetch(args);
            return AgentToolbox.err("未知网络工具: " + name);
        } catch (Exception error) {
            return AgentToolbox.err(error.getClass().getSimpleName() + ": " + message(error));
        }
    }

    private static AgentToolbox.Result search(JSONObject args) {
        String query = AgentToolbox.str(args, "query", "").trim();
        if (query.isEmpty()) return AgentToolbox.err("query 不能为空");
        int limit = Math.max(1, Math.min(10, args.optInt("limit", 5)));
        JSONArray results = new JSONArray();
        String engine = "duckduckgo";
        try {
            results = duckDuckGo(query, limit);
        } catch (Exception error) {
            results = new JSONArray();
        }
        if (results.length() == 0) {
            try {
                results = bing(query, limit);
                engine = "bing";
            } catch (Exception error) {
                results = new JSONArray();
            }
        }
        JSONObject data = new JSONObject();
        try {
            data.put("query", query)
                    .put("engine", engine)
                    .put("count", results.length())
                    .put("results", results);
        } catch (Exception ignored) {
        }
        if (results.length() == 0) {
            return AgentToolbox.ok("没有搜到结果（DuckDuckGo 可能要求验证码，Bing 也为空）", data);
        }
        return AgentToolbox.ok("搜索到 " + results.length() + " 条结果（" + engine + "）", data);
    }

    private static JSONArray duckDuckGo(String query, int limit) throws Exception {
        String url = "https://html.duckduckgo.com/html/?q="
                + URLEncoder.encode(query, StandardCharsets.UTF_8.name());
        String html = get(url, 15_000);
        if (isDuckDuckGoChallenge(html)) return new JSONArray();
        Document doc = Jsoup.parse(html);
        Elements results = doc.select(".result");
        JSONArray array = new JSONArray();
        for (Element element : results) {
            if (array.length() >= limit) break;
            Element link = element.selectFirst(".result__a");
            if (link == null) continue;
            String title = link.text().trim();
            String href = resolveResultUrl(link.attr("href").trim());
            Element snippet = element.selectFirst(".result__snippet");
            if (title.isEmpty() || href.isEmpty()) continue;
            array.put(new JSONObject()
                    .put("title", title)
                    .put("url", href)
                    .put("snippet", snippet == null ? "" : snippet.text().trim()));
        }
        return array;
    }

    private static JSONArray bing(String query, int limit) throws Exception {
        String url = "https://www.bing.com/search?q="
                + URLEncoder.encode(query, StandardCharsets.UTF_8.name());
        String html = get(url, 15_000);
        Document doc = Jsoup.parse(html);
        Elements results = doc.select("li.b_algo");
        JSONArray array = new JSONArray();
        for (Element element : results) {
            if (array.length() >= limit) break;
            Element link = element.selectFirst("h2 a");
            if (link == null) continue;
            String title = link.text().trim();
            String href = link.absUrl("href");
            if (href.isEmpty()) href = link.attr("href").trim();
            if (href.startsWith("/")) href = "https://www.bing.com" + href;
            Element snippet = element.selectFirst(".b_caption p");
            if (snippet == null) snippet = element.selectFirst(".b_snippet");
            if (snippet == null) snippet = element.selectFirst(".b_lineclamp2");
            if (title.isEmpty() || href.isEmpty()) continue;
            array.put(new JSONObject()
                    .put("title", title)
                    .put("url", href)
                    .put("snippet", snippet == null ? "" : snippet.text().trim()));
        }
        return array;
    }

    private static AgentToolbox.Result fetch(JSONObject args) throws Exception {
        String raw = AgentToolbox.str(args, "url", "").trim();
        if (raw.isEmpty()) return AgentToolbox.err("url 不能为空");
        URL url = new URL(raw);
        String protocol = url.getProtocol();
        if (!"http".equalsIgnoreCase(protocol) && !"https".equalsIgnoreCase(protocol)) {
            return AgentToolbox.err("只支持 http/https");
        }
        String host = url.getHost();
        if (host == null || host.isEmpty()) return AgentToolbox.err("URL 没有 host");
        for (InetAddress address : InetAddress.getAllByName(host)) {
            if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                    || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                    || address.isMulticastAddress()) {
                return AgentToolbox.err("禁止访问私网/本机地址");
            }
        }
        int maxLength = Math.max(200, Math.min(20000, args.optInt("max_length", 2000)));
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        try {
            connection.setConnectTimeout(15_000);
            connection.setReadTimeout(15_000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Accept", HTML_ACCEPT);
            connection.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            int code = connection.getResponseCode();
            if (code == 401 || code == 403) {
                return AgentToolbox.err("网页需要登录或 API Key（HTTP " + code
                        + "）；不要反复重试，换公开页面或搜索结果");
            }
            if (code == 404) {
                return AgentToolbox.err("页面不存在（HTTP 404）；不要凭猜构造 API 端点，先 web_search");
            }
            if (code == 400) {
                return AgentToolbox.err("请求被拒绝（HTTP 400）；检查查询参数，或改用普通网页");
            }
            if (code < 200 || code >= 300) {
                return AgentToolbox.err("网页返回 HTTP " + code);
            }
            String html = read(connection.getInputStream(), MAX_BODY);
            if (isDuckDuckGoChallenge(html)) {
                return AgentToolbox.err("DuckDuckGo 要求人机验证；请改用 web_search 的 Bing 兜底");
            }
            String contentType = connection.getContentType();
            String lowerType = contentType == null
                    ? "" : contentType.toLowerCase(Locale.ROOT);
            boolean json = lowerType.contains("json")
                    || (html.trim().startsWith("{") && html.trim().endsWith("}"))
                    || (html.trim().startsWith("[") && html.trim().endsWith("]"));
            if (json) {
                boolean truncated = html.length() > maxLength;
                String content = truncated ? html.substring(0, maxLength) : html;
                JSONObject data = new JSONObject()
                        .put("url", raw)
                        .put("title", "")
                        .put("content", content)
                        .put("content_length", content.length())
                        .put("truncated", truncated)
                        .put("content_type", "json");
                return AgentToolbox.ok("已读取 JSON 接口", data);
            }
            Document doc = Jsoup.parse(html, raw);
            doc.select("script, style, noscript, nav, footer, header, aside").remove();
            String title = doc.title().trim();
            String text = doc.body() == null ? "" : doc.body().text().trim();
            boolean truncated = text.length() > maxLength;
            if (truncated) text = text.substring(0, maxLength);
            JSONObject data = new JSONObject()
                    .put("url", raw)
                    .put("title", title)
                    .put("content", text)
                    .put("content_length", text.length())
                    .put("truncated", truncated);
            return AgentToolbox.ok(title.isEmpty() ? "已读取网页" : title, data);
        } finally {
            connection.disconnect();
        }
    }

    private static boolean isDuckDuckGoChallenge(String html) {
        if (html == null) return false;
        return html.contains("Unfortunately, bots use DuckDuckGo")
                || html.contains("Select all squares containing a duck")
                || html.contains("anomaly-modal");
    }

    private static String get(String url, int timeoutMs) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(timeoutMs);
            connection.setReadTimeout(timeoutMs);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Accept", HTML_ACCEPT);
            connection.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code);
            }
            return read(connection.getInputStream(), MAX_BODY);
        } finally {
            connection.disconnect();
        }
    }

    private static String read(InputStream input, int limit) throws Exception {
        if (input == null) return "";
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) >= 0) {
            output.write(buffer, 0, count);
            if (output.size() >= limit) break;
        }
        byte[] bytes = output.toByteArray();
        int size = Math.min(bytes.length, limit);
        return new String(bytes, 0, size, StandardCharsets.UTF_8);
    }

    private static String resolveResultUrl(String href) {
        int index = href.indexOf("uddg=");
        if (index < 0) return href;
        int end = href.indexOf('&', index);
        String encoded = end < 0 ? href.substring(index + 5) : href.substring(index + 5, end);
        try {
            return URLDecoder.decode(encoded, StandardCharsets.UTF_8.name());
        } catch (Exception ignored) {
            return href;
        }
    }

    private static String message(Throwable error) {
        return error.getMessage() == null ? "" : error.getMessage();
    }
}
