package com.cream.launcher;

import android.app.Activity;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** File tools. If "All files access" is not granted, the root is the app's external dir. */
final class AgentFileToolbox {
    private static final int MAX_READ = 200_000;
    private static final int MAX_LIST = 200;

    private AgentFileToolbox() {
    }

    static AgentToolbox.Result run(Activity activity, String name, JSONObject args) {
        try {
            switch (name) {
                case "list_files": return list(activity, args);
                case "read_file": return read(activity, args);
                case "write_file": return write(activity, args);
                case "transfer_files": return transfer(activity, args);
                case "delete_files": return delete(activity, args);
                default: return AgentToolbox.err("未知文件工具: " + name);
            }
        } catch (Exception error) {
            return AgentToolbox.err(error.getClass().getSimpleName() + ": " + message(error));
        }
    }

    private static AgentToolbox.Result list(Activity activity, JSONObject args) throws Exception {
        String path = AgentToolbox.str(args, "path", "");
        String query = AgentToolbox.str(args, "query", "").toLowerCase();
        File dir = path.isEmpty() ? root(activity) : resolve(activity, path);
        if (!dir.exists()) return AgentToolbox.err("路径不存在: " + dir.getAbsolutePath());
        if (!dir.isDirectory()) return AgentToolbox.err("不是目录: " + dir.getAbsolutePath());
        File[] files = dir.listFiles();
        if (files == null) return AgentToolbox.err("无法读取目录");
        List<File> list = new ArrayList<>();
        for (File file : files) {
            if (query.isEmpty() || file.getName().toLowerCase().contains(query)) list.add(file);
        }
        list.sort((a, b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        });
        JSONArray array = new JSONArray();
        for (int i = 0; i < Math.min(list.size(), MAX_LIST); i++) {
            File file = list.get(i);
            array.put(new JSONObject()
                    .put("name", file.getName())
                    .put("path", file.getAbsolutePath())
                    .put("dir", file.isDirectory())
                    .put("size", file.isDirectory() ? 0 : file.length())
                    .put("modified", file.lastModified()));
        }
        JSONObject data = new JSONObject()
                .put("path", dir.getAbsolutePath())
                .put("root", root(activity).getAbsolutePath())
                .put("all_files_access", Environment.isExternalStorageManager())
                .put("count", array.length())
                .put("files", array);
        if (!Environment.isExternalStorageManager()) {
            data.put("note", "未授予所有文件访问权限，当前只能访问应用目录");
        }
        return AgentToolbox.ok(array.length() + " 项", data);
    }

    private static AgentToolbox.Result read(Activity activity, JSONObject args) throws Exception {
        File file = resolve(activity, AgentToolbox.str(args, "path", ""));
        if (!file.isFile()) return AgentToolbox.err("文件不存在: " + file.getAbsolutePath());
        if (file.length() > MAX_READ) {
            return AgentToolbox.err("文件超过 " + (MAX_READ / 1000) + "KB，拒绝读取");
        }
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
            if (value == 0) return AgentToolbox.err("二进制文件，不能按文本读取");
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        return AgentToolbox.ok("读取 " + file.getName(),
                new JSONObject().put("path", file.getAbsolutePath())
                        .put("content", text)
                        .put("length", text.length()));
    }

    private static AgentToolbox.Result write(Activity activity, JSONObject args) throws Exception {
        File file = resolve(activity, AgentToolbox.str(args, "path", ""));
        String content = AgentToolbox.str(args, "content", "");
        String mode = AgentToolbox.str(args, "mode", "create");
        if ("create".equals(mode) && file.exists()) {
            return AgentToolbox.err("文件已存在；覆盖请用 overwrite");
        }
        if ("overwrite".equals(mode) && file.exists()) {
            if (!AgentToolbox.confirm(activity, "覆盖文件", "确定覆盖 " + file.getName() + " 吗？")) {
                return AgentToolbox.err("用户取消");
            }
        }
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return AgentToolbox.err("无法创建目录: " + parent.getAbsolutePath());
        }
        try (OutputStream output = new FileOutputStream(file, "append".equals(mode))) {
            output.write(content.getBytes(StandardCharsets.UTF_8));
        }
        return AgentToolbox.ok("已写入 " + file.getName(),
                new JSONObject().put("path", file.getAbsolutePath())
                        .put("bytes", content.getBytes(StandardCharsets.UTF_8).length));
    }

    private static AgentToolbox.Result transfer(Activity activity, JSONObject args) throws Exception {
        JSONArray paths = args.optJSONArray("paths");
        if (paths == null || paths.length() == 0) return AgentToolbox.err("paths 不能为空");
        String to = AgentToolbox.str(args, "to", "");
        if (to.isEmpty()) return AgentToolbox.err("to 不能为空");
        String mode = AgentToolbox.str(args, "mode", "move");
        if (!AgentToolbox.confirm(activity, "文件操作", "确定要 " + mode + " 这些文件吗？")) {
            return AgentToolbox.err("用户取消");
        }
        int done = 0;
        if ("rename".equals(mode)) {
            if (paths.length() != 1) return AgentToolbox.err("rename 只能处理一个文件");
            File source = resolve(activity, paths.getString(0));
            File target = resolve(activity, to);
            if (target.exists()) return AgentToolbox.err("目标已存在: " + target.getAbsolutePath());
            File parent = target.getParentFile();
            if (parent != null) parent.mkdirs();
            if (!source.renameTo(target)) {
                copyRecursive(source, target);
                deleteRecursive(source);
            }
            done = 1;
        } else {
            File dir = resolve(activity, to);
            if (!dir.exists() && !dir.mkdirs()) return AgentToolbox.err("无法创建目标目录");
            for (int i = 0; i < paths.length(); i++) {
                File source = resolve(activity, paths.getString(i));
                File target = new File(dir, source.getName());
                if (target.exists()) {
                    target = new File(dir, source.getName() + " (" + (i + 2) + ")");
                }
                if ("copy".equals(mode)) {
                    copyRecursive(source, target);
                } else {
                    if (!source.renameTo(target)) {
                        copyRecursive(source, target);
                        deleteRecursive(source);
                    }
                }
                done++;
            }
        }
        return AgentToolbox.ok("已处理 " + done + " 项",
                new JSONObject().put("count", done).put("mode", mode));
    }

    private static AgentToolbox.Result delete(Activity activity, JSONObject args) throws Exception {
        JSONArray paths = args.optJSONArray("paths");
        if (paths == null || paths.length() == 0) return AgentToolbox.err("paths 不能为空");
        boolean trash = AgentToolbox.bool(args, "trash", true);
        if (!AgentToolbox.confirm(activity, trash ? "移到回收站" : "永久删除",
                "确定要处理 " + paths.length() + " 项吗？")) {
            return AgentToolbox.err("用户取消");
        }
        File trashDir = new File(root(activity), ".trash/" + System.currentTimeMillis());
        int count = 0;
        for (int i = 0; i < paths.length(); i++) {
            File file = resolve(activity, paths.getString(i));
            if (!file.exists()) continue;
            if (trash) {
                if (!trashDir.exists() && !trashDir.mkdirs()) continue;
                File target = new File(trashDir, file.getName());
                if (!file.renameTo(target)) {
                    copyRecursive(file, target);
                    deleteRecursive(file);
                }
            } else {
                deleteRecursive(file);
            }
            count++;
        }
        return AgentToolbox.ok("已处理 " + count + " 项",
                new JSONObject().put("count", count).put("trash", trash));
    }

    private static File root(Activity activity) {
        if (Environment.isExternalStorageManager()) {
            return Environment.getExternalStorageDirectory();
        }
        File dir = activity.getExternalFilesDir(null);
        return dir == null ? activity.getFilesDir() : dir;
    }

    private static File resolve(Activity activity, String path) throws IOException {
        if (path == null || path.trim().isEmpty()) throw new IOException("路径不能为空");
        String value = path.trim();
        if (value.startsWith("/sdcard/")) value = value.substring("/sdcard/".length());
        else if (value.startsWith("/storage/emulated/0/")) {
            value = value.substring("/storage/emulated/0/".length());
        }
        File root = root(activity);
        File file = value.startsWith("/") ? new File(value) : new File(root, value);
        String rootPath = root.getCanonicalPath();
        String filePath = file.getCanonicalPath();
        if (!filePath.equals(rootPath) && !filePath.startsWith(rootPath + File.separator)) {
            throw new SecurityException("路径不在允许的存储根内: " + rootPath);
        }
        return file;
    }

    private static void copyRecursive(File source, File target) throws IOException {
        if (source.isDirectory()) {
            if (!target.exists() && !target.mkdirs()) throw new IOException("无法创建目录");
            File[] children = source.listFiles();
            if (children != null) {
                for (File child : children) copyRecursive(child, new File(target, child.getName()));
            }
        } else {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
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

    private static String message(Throwable error) {
        return error.getMessage() == null ? "" : error.getMessage();
    }
}
