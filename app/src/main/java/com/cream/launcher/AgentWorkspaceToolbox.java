package com.cream.launcher;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Cream's private workspace. Everything lives under files/workspace inside
 * the app's own data directory, so the agent has full read/write/mkdir/delete/
 * move/copy permission here without touching system storage or asking for
 * external-storage permission. Paths are relative to the workspace root and
 * can never escape it.
 */
final class AgentWorkspaceToolbox {
    private static final String DIR_NAME = "workspace";
    private static final int MAX_LIST = 500;

    private AgentWorkspaceToolbox() {
    }

    static File root(Context activity) throws IOException {
        File dir = new File(activity.getApplicationContext().getFilesDir(), DIR_NAME);
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("无法创建棱跃工作区目录");
        }
        return dir.getCanonicalFile();
    }

    static String rootLabel() {
        return "files/" + DIR_NAME;
    }

    static File resolve(Context activity, String path) throws IOException {
        File root = root(activity);
        String value = path == null ? "" : path.trim();
        value = value.replace('\\', '/');
        if (value.isEmpty() || ".".equals(value) || "./".equals(value) || "/".equals(value)) {
            return root;
        }
        File file = value.startsWith("/") ? new File(value) : new File(root, value);
        String rootPath = root.getCanonicalPath();
        String filePath = file.getCanonicalPath();
        if (!filePath.equals(rootPath)
                && !filePath.startsWith(rootPath + File.separator)) {
            throw new SecurityException("路径超出棱跃工作区: " + path);
        }
        return file;
    }

    /** Read a UTF-8 text file from the workspace; used by HTML rendering too. */
    static String readText(Context activity, String path) throws IOException {
        File file = resolve(activity, path);
        if (!file.isFile()) throw new IOException("文件不存在: " + path);
        byte[] bytes = new byte[(int) file.length()];
        try (FileInputStream input = new FileInputStream(file)) {
            int offset = 0;
            while (offset < bytes.length) {
                int count = input.read(bytes, offset, bytes.length - offset);
                if (count < 0) break;
                offset += count;
            }
        }
        for (byte value : bytes) {
            if (value == 0) throw new IOException("二进制文件，不能按文本读取");
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    static AgentToolbox.Result run(Context activity, JSONObject args) {
        try {
            String action = AgentToolbox.str(args, "action", "list").trim().toLowerCase();
            switch (action) {
                case "list": return list(activity, args);
                case "read": return read(activity, args);
                case "write": return write(activity, args, false);
                case "append": return write(activity, args, true);
                case "mkdir": return mkdir(activity, args);
                case "delete": return delete(activity, args);
                case "move": return move(activity, args, false);
                case "copy": return move(activity, args, true);
                default:
                    return AgentToolbox.err("未知 workspace action: " + action);
            }
        } catch (Exception error) {
            String message = error.getMessage();
            return AgentToolbox.err(message == null || message.isEmpty()
                    ? error.getClass().getSimpleName() : message);
        }
    }

    private static AgentToolbox.Result list(Context activity, JSONObject args)
            throws Exception {
        File root = root(activity);
        String path = AgentToolbox.str(args, "path", "");
        String query = AgentToolbox.str(args, "query", "").toLowerCase();
        File dir = resolve(activity, path);
        if (!dir.exists()) return AgentToolbox.err("路径不存在: " + relative(root, dir));
        if (!dir.isDirectory()) return AgentToolbox.err("不是文件夹: " + relative(root, dir));
        File[] children = dir.listFiles();
        if (children == null) return AgentToolbox.err("无法读取目录");
        List<File> files = new ArrayList<>();
        for (File file : children) {
            if (file == null) continue;
            if (!query.isEmpty()
                    && !file.getName().toLowerCase().contains(query)) continue;
            files.add(file);
        }
        files.sort(Comparator
                .comparing((File file) -> !file.isDirectory())
                .thenComparing(file -> file.getName().toLowerCase()));
        JSONArray out = new JSONArray();
        for (int i = 0; i < files.size() && i < MAX_LIST; i++) {
            File file = files.get(i);
            out.put(new JSONObject()
                    .put("name", file.getName())
                    .put("path", relative(root, file))
                    .put("type", file.isDirectory() ? "dir" : "file")
                    .put("size", file.isDirectory() ? 0L : file.length())
                    .put("modified", file.lastModified()));
        }
        JSONObject data = new JSONObject()
                .put("workspace", rootLabel())
                .put("path", relative(root, dir))
                .put("total", files.size())
                .put("count", out.length())
                .put("entries", out);
        if (files.size() > out.length()) data.put("truncated", true);
        return AgentToolbox.ok(out.length() + " 项", data);
    }

    private static AgentToolbox.Result read(Context activity, JSONObject args)
            throws Exception {
        File root = root(activity);
        String path = AgentToolbox.str(args, "path", "");
        if (path.trim().isEmpty()) return AgentToolbox.err("path 不能为空");
        File file = resolve(activity, path);
        if (!file.isFile()) return AgentToolbox.err("文件不存在: " + relative(root, file));
        String text = readText(activity, path);
        return AgentToolbox.ok("读取 " + file.getName(),
                new JSONObject()
                        .put("workspace", rootLabel())
                        .put("path", relative(root, file))
                        .put("content", text)
                        .put("length", text.length()));
    }

    private static AgentToolbox.Result write(Context activity, JSONObject args,
                                             boolean append) throws Exception {
        File root = root(activity);
        String path = AgentToolbox.str(args, "path", "");
        if (path.trim().isEmpty()) return AgentToolbox.err("path 不能为空");
        String content = AgentToolbox.str(args, "content", "");
        File file = resolve(activity, path);
        if (file.equals(root)) return AgentToolbox.err("不能把工作区根目录当文件写入");
        if (file.isDirectory()) return AgentToolbox.err("目标是文件夹: " + relative(root, file));
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return AgentToolbox.err("无法创建目录: " + relative(root, parent));
        }
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        try (OutputStream output = new FileOutputStream(file, append)) {
            output.write(bytes);
        }
        return AgentToolbox.ok((append ? "已追加 " : "已写入 ") + relative(root, file),
                new JSONObject()
                        .put("workspace", rootLabel())
                        .put("path", relative(root, file))
                        .put("bytes", bytes.length)
                        .put("size", file.length()));
    }

    private static AgentToolbox.Result mkdir(Context activity, JSONObject args)
            throws Exception {
        File root = root(activity);
        String path = AgentToolbox.str(args, "path", "");
        if (path.trim().isEmpty()) return AgentToolbox.err("path 不能为空");
        File dir = resolve(activity, path);
        if (dir.exists() && !dir.isDirectory()) {
            return AgentToolbox.err("同名文件已存在: " + relative(root, dir));
        }
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) {
            return AgentToolbox.err("无法创建文件夹: " + relative(root, dir));
        }
        return AgentToolbox.ok("已创建文件夹 " + relative(root, dir),
                new JSONObject()
                        .put("workspace", rootLabel())
                        .put("path", relative(root, dir))
                        .put("type", "dir"));
    }

    private static AgentToolbox.Result delete(Context activity, JSONObject args)
            throws Exception {
        File root = root(activity);
        String path = AgentToolbox.str(args, "path", "");
        if (path.trim().isEmpty()) return AgentToolbox.err("path 不能为空");
        File file = resolve(activity, path);
        if (file.equals(root)) return AgentToolbox.err("不能删除工作区根目录");
        if (!file.exists()) return AgentToolbox.err("不存在: " + relative(root, file));
        boolean recursive = AgentToolbox.bool(args, "recursive", false);
        if (file.isDirectory() && !recursive) {
            String[] children = file.list();
            if (children != null && children.length > 0) {
                return AgentToolbox.err("文件夹非空；递归删除请传 recursive=true");
            }
        }
        deleteRecursive(file);
        return AgentToolbox.ok("已删除 " + relative(root, file),
                new JSONObject()
                        .put("workspace", rootLabel())
                        .put("path", relative(root, file))
                        .put("deleted", true));
    }

    private static AgentToolbox.Result move(Context activity, JSONObject args,
                                            boolean copy) throws Exception {
        File root = root(activity);
        String from = AgentToolbox.str(args, "from", "");
        if (from.trim().isEmpty()) from = AgentToolbox.str(args, "path", "");
        String to = AgentToolbox.str(args, "to", "");
        if (from.trim().isEmpty() || to.trim().isEmpty()) {
            return AgentToolbox.err("from/path 和 to 不能为空");
        }
        File source = resolve(activity, from);
        File target = resolve(activity, to);
        if (source.equals(root)) return AgentToolbox.err("不能移动或复制工作区根目录");
        if (!source.exists()) return AgentToolbox.err("源路径不存在: " + relative(root, source));
        if (target.exists()) return AgentToolbox.err("目标已存在: " + relative(root, target));
        String sourcePath = source.getCanonicalPath();
        String targetPath = target.getCanonicalPath();
        if (targetPath.startsWith(sourcePath + File.separator)) {
            return AgentToolbox.err("不能移动到自身子目录");
        }
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return AgentToolbox.err("无法创建目标目录: " + relative(root, parent));
        }
        if (copy) {
            copyRecursive(source, target);
        } else if (!source.renameTo(target)) {
            copyRecursive(source, target);
            deleteRecursive(source);
        }
        return AgentToolbox.ok((copy ? "已复制到 " : "已移动到 ") + relative(root, target),
                new JSONObject()
                        .put("workspace", rootLabel())
                        .put("from", relative(root, source))
                        .put("to", relative(root, target))
                        .put("mode", copy ? "copy" : "move"));
    }

    private static String relative(File root, File file) throws IOException {
        String rootPath = root.getCanonicalPath();
        String filePath = file.getCanonicalPath();
        if (filePath.equals(rootPath)) return "";
        if (filePath.startsWith(rootPath + File.separator)) {
            return filePath.substring(rootPath.length() + 1).replace(File.separatorChar, '/');
        }
        return filePath;
    }

    private static void copyRecursive(File source, File target) throws IOException {
        if (source.isDirectory()) {
            if (!target.exists() && !target.mkdirs()) {
                throw new IOException("无法创建目录");
            }
            File[] children = source.listFiles();
            if (children != null) {
                for (File child : children) {
                    copyRecursive(child, new File(target, child.getName()));
                }
            }
        } else {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("无法创建目录");
            }
            try (InputStream input = new FileInputStream(source);
                 OutputStream output = new FileOutputStream(target)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
            }
        }
    }

    private static void deleteRecursive(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursive(child);
            }
        }
        file.delete();
    }
}
