package com.cream.launcher;

import android.content.Context;
import android.content.res.AssetManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Loopback HTTP server that hosts the embedded provider settings page and its
 * runtime API (/api/health, /api/provider/*, /api/state). Bound to 127.0.0.1 on
 * an ephemeral port, started lazily when the provider settings screen opens.
 */
final class ProviderServer {
    private static final int MAX_BODY = 16 * 1024 * 1024;

    private static final Map<String, ProviderServer> instances = new HashMap<>();

    private final Context context;
    private final AssetManager assets;
    private final String mode;
    private final Object lock = new Object();
    private ServerSocket socket;
    private int port;
    private ExecutorService pool;
    private volatile boolean running;

    private ProviderServer(Context context, String mode) {
        this.context = context.getApplicationContext();
        this.assets = this.context.getAssets();
        this.mode = ProviderStore.normalizeMode(mode);
    }

    static ProviderServer get(Context context) {
        return get(context, ProviderStore.MODE_LLM);
    }

    static ProviderServer get(Context context, String mode) {
        String key = ProviderStore.normalizeMode(mode);
        synchronized (instances) {
            ProviderServer server = instances.get(key);
            if (server == null) {
                server = new ProviderServer(context, key);
                instances.put(key, server);
            }
            return server;
        }
    }

    static String ensureStarted(Context context) throws IOException {
        return ensureStarted(context, ProviderStore.MODE_LLM);
    }

    static String ensureStarted(Context context, String mode) throws IOException {
        return get(context, mode).start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + port;
    }

    String start() throws IOException {
        synchronized (lock) {
            if (running && socket != null && !socket.isClosed()) return baseUrl();
            ServerSocket server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 64);
            this.socket = server;
            this.port = server.getLocalPort();
            final AtomicInteger seq = new AtomicInteger(1);
            this.pool = Executors.newCachedThreadPool(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable task) {
                    Thread t = new Thread(task, "bibiagent-provider-" + seq.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                }
            });
            this.running = true;
            Thread accept = new Thread(new Runnable() {
                @Override
                public void run() {
                    acceptLoop();
                }
            }, "bibiagent-provider-accept");
            accept.setDaemon(true);
            accept.start();
            return baseUrl();
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket client = socket.accept();
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        handleClient(client);
                    }
                });
            } catch (IOException e) {
                if (!running) break;
            } catch (Throwable ignored) {
            }
        }
    }

    private static final class Request {
        String method = "";
        String path = "";
        final Map<String, String> headers = new HashMap<>();
        byte[] body = new byte[0];
    }

    private void handleClient(Socket client) {
        try {
            client.setTcpNoDelay(true);
            client.setSoTimeout(120000);
            InputStream in = new BufferedInputStream(client.getInputStream());
            OutputStream out = client.getOutputStream();
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            Request req = new Request();
            req.method = parts.length > 0 ? parts[0].toUpperCase(Locale.ROOT) : "GET";
            String target = parts.length > 1 ? parts[1] : "/";
            int q = target.indexOf('?');
            String rawPath = q >= 0 ? target.substring(0, q) : target;
            try {
                req.path = URLDecoder.decode(rawPath, "UTF-8");
            } catch (Throwable ignored) {
                req.path = rawPath;
            }
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String value = line.substring(colon + 1).trim();
                    req.headers.put(name, value);
                }
            }
            String te = req.headers.get("transfer-encoding");
            if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) {
                req.body = readChunked(in);
            } else {
                int length = 0;
                String cl = req.headers.get("content-length");
                if (cl != null) {
                    try {
                        length = Integer.parseInt(cl.trim());
                    } catch (Throwable ignored) {
                        length = 0;
                    }
                }
                if (length > 0) {
                    if (length > MAX_BODY) {
                        writeJson(out, 413, new JSONObject().put("ok", false).put("error",
                            new JSONObject().put("message", "请求体过大").put("code", "too_large")));
                        return;
                    }
                    req.body = readFully(in, length);
                }
            }
            route(req, out);
        } catch (Throwable ignored) {
        } finally {
            try {
                client.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void route(Request req, OutputStream out) throws Exception {
        String method = req.method;
        String path = req.path == null ? "/" : req.path;
        if ("OPTIONS".equals(method)) {
            StringBuilder sb = new StringBuilder();
            sb.append("HTTP/1.1 204 No Content\r\n");
            sb.append("Access-Control-Allow-Origin: *\r\n");
            sb.append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n");
            sb.append("Access-Control-Allow-Headers: Content-Type, Accept, Authorization\r\n");
            sb.append("Content-Length: 0\r\nConnection: close\r\n\r\n");
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            return;
        }
        if ("GET".equals(method) || "HEAD".equals(method)) {
            if ("/api/health".equals(path)) {
                JSONObject j = new JSONObject();
                j.put("ok", true);
                j.put("runtime", "bibiagent-provider");
                j.put("mode", mode);
                j.put("version", "1.0");
                j.put("package", "com.bibiagent.app");
                JSONArray protocols = new JSONArray();
                protocols.put("openai-chat");
                protocols.put("openai-responses");
                protocols.put("anthropic-messages");
                protocols.put("google-generative");
                protocols.put("google-interactions");
                j.put("protocols", protocols);
                j.put("catalogProviders", 336);
                writeJson(out, 200, j);
                return;
            }
            if ("/api/state".equals(path)) {
                JSONObject outJson = new JSONObject();
                JSONObject state = ProviderStore.loadState(context, mode);
                outJson.put("ok", true);
                outJson.put("state", state == null ? JSONObject.NULL : state);
                writeJson(out, 200, outJson);
                return;
            }
            if ("/".equals(path) || "".equals(path)) {
                writeRedirect(out, "/index.html");
                return;
            }
            if ("/index.html".equals(path)) {
                serveIndex(out, "HEAD".equals(method));
                return;
            }
            if ("/catalog-data.js".equals(path)) {
                serveAsset(out, "provider/catalog-data.js", "text/javascript; charset=utf-8", "HEAD".equals(method));
                return;
            }
            if ("/favicon.ico".equals(path)) {
                writeText(out, 204, "");
                return;
            }
            writeJson(out, 404, new JSONObject().put("ok", false).put("error",
                new JSONObject().put("message", "Not found").put("code", "not_found")));
            return;
        }
        if ("POST".equals(method)) {
            JSONObject body = null;
            if ("/api/provider/chat".equals(path)) {
                try {
                    body = parseBody(req.body);
                } catch (Throwable e) {
                    writeSseError(out, "bad_request", e.getMessage());
                    return;
                }
                handleChat(body, out);
                return;
            }
            try {
                body = parseBody(req.body);
            } catch (Throwable e) {
                writeJson(out, 400, new JSONObject().put("ok", false).put("error",
                    new JSONObject().put("message", e.getMessage() == null ? "无效 JSON" : e.getMessage())
                        .put("code", "bad_request")));
                return;
            }
            if ("/api/state".equals(path)) {
                if (body == null || body.optJSONArray("providers") == null) {
                    writeJson(out, 400, new JSONObject().put("ok", false).put("error", "invalid state"));
                    return;
                }
                ProviderStore.saveState(context, mode, body.toString());
                writeJson(out, 200, new JSONObject().put("ok", true));
                return;
            }
            if ("/api/provider/test".equals(path)) {
                JSONObject report;
                try {
                    report = ProviderEngine.runConnectionTest(body, mode);
                } catch (Throwable e) {
                    report = new JSONObject();
                    report.put("ok", false);
                    report.put("steps", new JSONArray());
                    report.put("raw", new JSONObject());
                    report.put("meta", new JSONObject());
                    JSONObject result = new JSONObject();
                    result.put("title", "连接失败");
                    result.put("desc", e.getMessage() == null ? "测试异常" : e.getMessage());
                    result.put("suggestion", "");
                    result.put("code", "internal_error");
                    report.put("result", result);
                }
                writeJson(out, 200, report);
                return;
            }
            if ("/api/provider/discover".equals(path)) {
                JSONObject result;
                try {
                    ProviderClient.CallConfig cfg = ProviderClient.fromJson(body);
                    if ((cfg.baseURL == null || cfg.baseURL.trim().isEmpty())
                        && ProviderStore.appContext != null) {
                        ProviderStore.Config active = ProviderStore.active(ProviderStore.appContext, mode);
                        if (active != null && active.baseURL != null && !active.baseURL.isEmpty()) {
                            cfg.baseURL = active.baseURL;
                        }
                    }
                    result = ProviderClient.discover(cfg);
                } catch (Throwable e) {
                    result = new JSONObject();
                    result.put("ok", false);
                    result.put("error", new JSONObject().put("message",
                        e.getMessage() == null ? "模型发现失败" : e.getMessage()).put("code", "internal_error"));
                }
                writeJson(out, 200, result);
                return;
            }
            writeJson(out, 404, new JSONObject().put("ok", false).put("error",
                new JSONObject().put("message", "Not found").put("code", "not_found")));
            return;
        }
        writeText(out, 405, "Method Not Allowed");
    }

    private void handleChat(JSONObject body, OutputStream out) {
        try {
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 200 OK\r\n");
            head.append("Content-Type: text/event-stream; charset=utf-8\r\n");
            head.append("Cache-Control: no-cache, no-transform\r\n");
            head.append("X-Accel-Buffering: no\r\n");
            head.append("Access-Control-Allow-Origin: *\r\n");
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException e) {
            return;
        }
        final ProviderClient.CallHandle handle = new ProviderClient.CallHandle();
        ProviderEngine.EventSink sink = new ProviderEngine.EventSink() {
            @Override
            public void emit(JSONObject event) throws IOException {
                if (event == null) return;
                String frame = "data: " + event.toString() + "\n\n";
                out.write(frame.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        };
        try {
            ProviderEngine.chatStream(body, handle, sink, mode);
        } catch (Throwable e) {
            try {
                JSONObject ev = new JSONObject();
                ev.put("type", "error");
                ev.put("error", new JSONObject().put("message",
                    e.getMessage() == null ? "请求失败" : e.getMessage()).put("code", "internal_error"));
                ev.put("suggestion", "");
                ev.put("durationMs", 0);
                sink.emit(ev);
            } catch (Throwable ignored) {
            }
        } finally {
            handle.detach(handle.call);
        }
        try {
            out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Throwable ignored) {
        }
    }

    private void writeSseError(OutputStream out, String code, String message) {
        try {
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 200 OK\r\n");
            head.append("Content-Type: text/event-stream; charset=utf-8\r\n");
            head.append("Cache-Control: no-cache\r\nConnection: close\r\n\r\n");
            out.write(head.toString().getBytes(StandardCharsets.UTF_8));
            JSONObject ev = new JSONObject();
            ev.put("type", "error");
            ev.put("error", new JSONObject().put("code", code).put("message",
                message == null ? "请求失败" : message));
            ev.put("suggestion", "");
            ev.put("durationMs", 0);
            out.write(("data: " + ev + "\n\n").getBytes(StandardCharsets.UTF_8));
            out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ static assets

    private void serveIndex(OutputStream out, boolean headOnly) throws IOException {
        String html = readAssetText("provider/index.html");
        JSONObject saved = ProviderStore.loadState(context, mode);
        JSONObject legacy = saved == null ? ProviderStore.legacyAi(context, mode) : null;
        String stateJson = saved == null ? "null" : escapeScriptJson(saved.toString());
        String legacyJson = legacy == null ? "null" : escapeScriptJson(legacy.toString());
        String theme = "\"light\"";
        html = html.replace("/*__APP_STATE__*/null", stateJson);
        html = html.replace("/*__LEGACY_AI__*/null", legacyJson);
        html = html.replace("/*__APP_THEME__*/\"light\"", theme);
        html = html.replace("/*__APP_MODE__*/\"llm\"", "\"" + mode + "\"");
        byte[] body = html.getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 200 OK\r\n");
        head.append("Content-Type: text/html; charset=utf-8\r\n");
        head.append("Content-Length: ").append(body.length).append("\r\n");
        head.append("Cache-Control: no-store\r\n");
        head.append("X-Content-Type-Options: nosniff\r\n");
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        if (!headOnly) out.write(body);
        out.flush();
    }

    private void serveAsset(OutputStream out, String assetName, String contentType, boolean headOnly) throws IOException {
        byte[] body = readAssetBytes(assetName);
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 200 OK\r\n");
        head.append("Content-Type: ").append(contentType).append("\r\n");
        head.append("Content-Length: ").append(body.length).append("\r\n");
        head.append("Cache-Control: no-store\r\n");
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        if (!headOnly) out.write(body);
        out.flush();
    }

    private byte[] readAssetBytes(String name) throws IOException {
        InputStream in = assets.open(name);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) >= 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private String readAssetText(String name) throws IOException {
        return new String(readAssetBytes(name), StandardCharsets.UTF_8);
    }

    private static String escapeScriptJson(String json) {
        return json.replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
    }

    // ------------------------------------------------------------ http helpers

    private static JSONObject parseBody(byte[] body) throws Exception {
        if (body == null || body.length == 0) return new JSONObject();
        String text = new String(body, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) return new JSONObject();
        return new JSONObject(text);
    }

    private static void writeJson(OutputStream out, int status, JSONObject json) throws IOException {
        byte[] body = (json == null ? "{}" : json.toString()).getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 ").append(status).append(' ').append(statusText(status)).append("\r\n");
        head.append("Content-Type: application/json; charset=utf-8\r\n");
        head.append("Content-Length: ").append(body.length).append("\r\n");
        head.append("Cache-Control: no-store\r\n");
        head.append("Access-Control-Allow-Origin: *\r\n");
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private static void writeRedirect(OutputStream out, String location) throws IOException {
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 302 Found\r\n");
        head.append("Location: ").append(location).append("\r\n");
        head.append("Content-Length: 0\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static void writeText(OutputStream out, int status, String text) throws IOException {
        byte[] body = text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 ").append(status).append(' ').append(statusText(status)).append("\r\n");
        head.append("Content-Type: text/plain; charset=utf-8\r\n");
        head.append("Content-Length: ").append(body.length).append("\r\n");
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        if (body.length > 0) out.write(body);
        out.flush();
    }

    private static String statusText(int status) {
        if (status == 200) return "OK";
        if (status == 204) return "No Content";
        if (status == 302) return "Found";
        if (status == 400) return "Bad Request";
        if (status == 404) return "Not Found";
        if (status == 405) return "Method Not Allowed";
        if (status == 413) return "Payload Too Large";
        if (status == 500) return "Internal Server Error";
        return "OK";
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int prev = -1;
        int b;
        boolean any = false;
        while ((b = in.read()) >= 0) {
            any = true;
            if (b == '\n') break;
            if (b == '\r') {
                prev = b;
                continue;
            }
            buf.write(b);
            prev = b;
        }
        if (!any && b < 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    private static byte[] readFully(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int off = 0;
        while (off < length) {
            int n = in.read(data, off, length - off);
            if (n < 0) break;
            off += n;
        }
        if (off == length) return data;
        byte[] shorter = new byte[off];
        System.arraycopy(data, 0, shorter, 0, off);
        return shorter;
    }

    private static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readLine(in);
            if (sizeLine == null) break;
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
            sizeLine = sizeLine.trim();
            if (sizeLine.isEmpty()) continue;
            int size;
            try {
                size = Integer.parseInt(sizeLine, 16);
            } catch (Throwable ignored) {
                break;
            }
            if (size <= 0) {
                readLine(in);
                break;
            }
            if (bos.size() + size > MAX_BODY) throw new IOException("请求体过大");
            byte[] chunk = readFully(in, size);
            bos.write(chunk);
            readLine(in);
        }
        return bos.toByteArray();
    }
}
