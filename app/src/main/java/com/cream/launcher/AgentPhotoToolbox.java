package com.cream.launcher;

import android.Manifest;
import android.app.Activity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Agent tools for the local photo index and its saved AI analysis. */
final class AgentPhotoToolbox {

    private AgentPhotoToolbox() {
    }

    static AgentToolbox.Result run(Activity activity, JSONObject args) {
        PhotoStore store = PhotoStore.get(activity);
        String action = AgentToolbox.str(args, "action", "list");
        switch (action) {
            case "permission": {
                if (PhotoLibrary.hasFullPermission(activity)) {
                    return AgentToolbox.ok("已经拥有全部照片读取权限",
                            AgentToolbox.safeJson("permission", true));
                }
                AgentToolbox.requestPermission(activity,
                        Manifest.permission.READ_MEDIA_IMAGES);
                return AgentToolbox.ok("已请求照片权限；请选择“允许所有照片”",
                        AgentToolbox.safeJson("permission", false, "requested", true));
            }
            case "sync": {
                PhotoLibrary.SyncResult result =
                        PhotoLibrary.get(activity).syncNow(true);
                if (!result.permission) {
                    return AgentToolbox.err("没有照片读取权限。请允许棱跃读取所有照片。");
                }
                return AgentToolbox.ok("照片库已同步：共 " + result.total
                                + " 张，新增 " + result.added
                                + "，缺失 " + result.missing
                                + (result.partial ? "（当前只授权了部分照片）" : ""),
                        syncJson(result));
            }
            case "stats": {
                if (!PhotoLibrary.hasAnyPermission(activity)) {
                    return AgentToolbox.err("没有照片读取权限。先调用 photos permission。");
                }
                return AgentToolbox.ok("照片库统计已读取",
                        statsJson(store.stats()));
            }
            case "get": {
                if (!PhotoLibrary.hasAnyPermission(activity)) {
                    return AgentToolbox.err("没有照片读取权限。先调用 photos permission。");
                }
                PhotoStore.Photo photo = null;
                long id = args.optLong("id", 0L);
                if (id > 0) {
                    photo = store.find(id);
                } else {
                    photo = store.findByName(AgentToolbox.str(args, "name", ""));
                }
                if (photo == null) return AgentToolbox.err("没有找到这张照片");
                return AgentToolbox.ok("照片信息已读取",
                        AgentToolbox.safeJson("item", photoJson(photo, true)));
            }
            case "analyze": {
                if (!PhotoLibrary.hasAnyPermission(activity)) {
                    return AgentToolbox.err("没有照片读取权限。先调用 photos permission。");
                }
                if (!PhotoAnalyzer.hasKey(activity)) {
                    return AgentToolbox.err("还没有配置 API Key，无法分析照片");
                }
                long id = args.optLong("id", 0L);
                if (id > 0) {
                    PhotoStore.Photo photo = PhotoAnalyzer.get(activity)
                            .analyzeNow(id, true);
                    if (photo == null) return AgentToolbox.err("没有找到这张照片");
                    if ("error".equals(photo.analysisState)) {
                        return AgentToolbox.err("分析失败："
                                + (photo.analysisError.isEmpty()
                                ? "模型没有返回结果" : photo.analysisError));
                    }
                    return AgentToolbox.ok("已分析：" + photo.name,
                            AgentToolbox.safeJson("item", photoJson(photo, true)));
                }
                boolean includeSkipped = AgentToolbox.bool(args,
                        "include_skipped", false);
                boolean retryErrors = AgentToolbox.bool(args,
                        "retry_errors", true);
                int limit = clamp(args.optInt("limit", 3), 20);
                int done = PhotoAnalyzer.get(activity).analyzeNow(limit,
                        includeSkipped, retryErrors);
                return AgentToolbox.ok("已分析 " + done + " 张照片；还有 "
                                + store.countState("new") + " 张未分析",
                        AgentToolbox.safeJson("analyzed", done,
                                "pending", store.countState("new")));
            }
            default: {
                if (!PhotoLibrary.hasAnyPermission(activity)) {
                    return AgentToolbox.err("没有照片读取权限。先调用 photos permission。");
                }
                long from;
                long to;
                try {
                    from = dayStart(AgentToolbox.str(args, "from", ""));
                    to = dayEnd(AgentToolbox.str(args, "to", ""));
                } catch (Exception error) {
                    return AgentToolbox.err("日期格式应为 YYYY-MM-DD");
                }
                int limit = clamp(args.optInt("limit",
                        "names".equals(action) ? 100 : 30), 500);
                int offset = Math.max(0, args.optInt("offset", 0));
                List<PhotoStore.Photo> photos = store.list(
                        AgentToolbox.str(args, "query", ""),
                        AgentToolbox.str(args, "bucket", ""),
                        from, to, limit, offset);
                JSONArray items = new JSONArray();
                for (PhotoStore.Photo photo : photos) {
                    items.put("names".equals(action)
                            ? nameJson(photo) : photoJson(photo, false));
                }
                String summary = "names".equals(action)
                        ? "读取 " + photos.size() + " 个照片文件名"
                        : "读取 " + photos.size() + " 张照片";
                return AgentToolbox.ok(summary, AgentToolbox.safeJson(
                        "count", photos.size(), "offset", offset,
                        "next_offset", offset + photos.size(),
                        "has_more", photos.size() >= limit,
                        "items", items));
            }
        }
    }

    private static JSONObject syncJson(PhotoLibrary.SyncResult result) {
        return AgentToolbox.safeJson(
                "permission", result.permission,
                "partial", result.partial,
                "total", result.total,
                "added", result.added,
                "existing", result.existing,
                "missing", result.missing,
                "error", result.error);
    }

    private static JSONObject statsJson(PhotoStore.Stats stats) {
        JSONObject json = AgentToolbox.safeJson(
                "total", stats.total,
                "analyzed", stats.analyzed,
                "pending", stats.pending,
                "skipped", stats.skipped,
                "missing", stats.missing,
                "earliest", time(stats.earliest),
                "latest", time(stats.latest));
        JSONArray buckets = new JSONArray();
        for (String bucket : stats.buckets) buckets.put(bucket);
        try {
            json.put("buckets", buckets);
        } catch (Exception ignored) {
        }
        return json;
    }

    private static JSONObject nameJson(PhotoStore.Photo photo) {
        return AgentToolbox.safeJson(
                "id", photo.mediaId,
                "name", photo.name,
                "date", time(photo.dateTaken),
                "bucket", photo.bucket,
                "state", photo.analysisState);
    }

    private static JSONObject photoJson(PhotoStore.Photo photo, boolean full) {
        JSONObject json = AgentToolbox.safeJson(
                "id", photo.mediaId,
                "name", photo.name,
                "date", time(photo.dateTaken),
                "date_ms", photo.dateTaken,
                "bucket", photo.bucket,
                "width", photo.width,
                "height", photo.height,
                "state", photo.analysisState,
                "summary", photo.analysis);
        try {
            JSONArray tags = new JSONArray();
            if (photo.tags != null && !photo.tags.trim().isEmpty()) {
                for (String tag : photo.tags.split(",")) {
                    String clean = tag.trim();
                    if (!clean.isEmpty()) tags.put(clean);
                }
            }
            json.put("tags", tags);
            if (full) {
                json.put("relative_path", photo.relativePath)
                        .put("mime", photo.mime)
                        .put("size", photo.size)
                        .put("date_added", time(photo.dateAdded))
                        .put("date_modified", time(photo.dateModified))
                        .put("date_source", photo.dateSource)
                        .put("analysis_at", time(photo.analysisAt))
                        .put("analysis_model", photo.analysisModel)
                        .put("analysis_error", photo.analysisError);
                if (photo.latitude != 0 || photo.longitude != 0) {
                    json.put("latitude", photo.latitude)
                            .put("longitude", photo.longitude);
                }
                JSONObject analysis = null;
                try {
                    analysis = new JSONObject(photo.analysisJson);
                } catch (Exception ignored) {
                }
                json.put("analysis_json", analysis == null
                        ? new JSONObject() : analysis);
            }
        } catch (Exception ignored) {
        }
        return json;
    }

    private static long dayStart(String value) throws Exception {
        if (value == null || value.trim().isEmpty()) return 0L;
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH);
        format.setLenient(false);
        return format.parse(value.trim()).getTime();
    }

    private static long dayEnd(String value) throws Exception {
        long start = dayStart(value);
        return start <= 0 ? 0L : start + 24L * 60L * 60L * 1000L - 1L;
    }

    private static String time(long millis) {
        if (millis <= 0) return "";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ENGLISH)
                .format(new Date(millis));
    }

    private static int clamp(int value, int max) {
        return Math.max(1, Math.min(max, value));
    }
}
