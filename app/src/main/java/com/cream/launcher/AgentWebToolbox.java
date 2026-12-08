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

/** Free, keyless web search (DuckDuckGo HTML) and page reader. */
final class AgentWebToolbox {
    private static final String USER_AGENT =
            "Mozilla/5.0 (Android; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";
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

    private static AgentToolbox.Result search(JSONObject args) throws Exception {
        String query = AgentToolbox.str(args, "query", "").trim();
        if (query.isEmpty()) return AgentToolbox.err("query 不能为空");
        int limit = Math.max(1, Math.min(10, args.optInt("limit", 5)));
        String url = "https://html.duckduckgo.com/html/?q="
                + URLEncoder.encode(query, StandardCharsets.UTF_8.name());
        String html = get(url, 15_000);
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
        JSONObject data = new JSONObject()
                .put("query", query)
                .put("count", array.length())
                .put("results", array);
        if (array.length() == 0) {
            return AgentToolbox.ok("没有搜到结果（DuckDuckGo 可能限流或改版）", data);
        }
        return AgentToolbox.ok("搜索到 " + array.length() + " 条结果", data);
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
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                return AgentToolbox.err("网页返回 HTTP " + code);
            }
            String html = read(connection.getInputStream(), MAX_BODY);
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

    private static String get(String url, int timeoutMs) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(timeoutMs);
            connection.setReadTimeout(timeoutMs);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", USER_AGENT);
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
