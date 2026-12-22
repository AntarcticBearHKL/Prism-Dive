package com.cream.launcher;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The tools shown in the Agent's tool directory. Keep names in sync with AgentToolbox. */
public final class AgentToolCatalog {
    public static final class Tool {
        public final String name;
        public final String title;
        public final String description;
        public final String params;

        Tool(String name, String title, String description, String params) {
            this.name = name;
            this.title = title;
            this.description = description;
            this.params = params;
        }
    }

    public static final class Group {
        public final String title;
        public final List<Tool> tools;

        Group(String title, List<Tool> tools) {
            this.title = title;
            this.tools = tools;
        }
    }

    private AgentToolCatalog() {
    }

    private static Tool tool(String name, String title, String description, String params) {
        return new Tool(name, title, description, params);
    }

    public static List<Group> groups() {
        List<Group> groups = new ArrayList<>();

        groups.add(new Group("APPS", Arrays.asList(
                tool("open", "Open app / link",
                        "Open a package, app name or URI.",
                        "target, type, fresh"),
                tool("list_apps", "List apps",
                        "List installed apps; filter by name or package.",
                        "query"),
                tool("app_manage", "Install / uninstall",
                        "Install an APK or open the system uninstall dialog.",
                        "action, package, path"),
                tool("permission_manage", "App permissions",
                        "List requested and granted permissions (read-only).",
                        "action, package")
        )));

        groups.add(new Group("SCREEN", Arrays.asList(
                tool("observe_screen", "Observe screen",
                        "Compact accessibility tree with element ids; call before tapping.",
                        "max_nodes"),
                tool("capture_screenshot", "Screenshot",
                        "Save the screen as a PNG and keep it attached for the rest of the turn.",
                        ""),
                tool("wait_for_text", "Wait for text",
                        "Wait until text appears and return its element id.",
                        "text, timeout_ms"),
                tool("open_accessibility_settings", "Accessibility setup",
                        "Open the system accessibility settings page.",
                        "")
        )));

        groups.add(new Group("UI", Arrays.asList(
                tool("tap_element", "Tap element",
                        "Tap an element by its eid; preferred over coordinates.",
                        "eid"),
                tool("long_press_element", "Long press element",
                        "Long-press an element by eid.",
                        "eid"),
                tool("type_text", "Type text",
                        "Replace text of an editable element; optional submit.",
                        "eid, text, submit"),
                tool("scroll", "Scroll",
                        "Scroll/swipe a direction, optionally inside an element.",
                        "direction, eid"),
                tool("press_key", "Press key",
                        "Back, home, recents or notifications.",
                        "key"),
                tool("tap_point", "Tap point",
                        "Tap 0-1000 coordinates; fallback only.",
                        "x, y"),
                tool("swipe_point", "Swipe point",
                        "Swipe between 0-1000 points; fallback only.",
                        "start_x, start_y, end_x, end_y, duration_ms")
        )));

        groups.add(new Group("DEVICE", Arrays.asList(
                tool("device_status", "Device status",
                        "Battery, storage, network, screen, volume, DND, lock, media, alarms.",
                        ""),
                tool("weather_now", "Weather now",
                        "Current temperature, feels-like, condition, humidity, wind, sunrise and sunset.",
                        ""),
                tool("weather_forecast", "Weather forecast",
                        "Hourly weather for the next hours, including rain and temperature changes.",
                        "hours"),
                tool("app_usage", "App usage",
                        "Screen time, unlocks and top apps for today or this week; needs Usage Access.",
                        "range, top"),
                tool("usage_history", "Usage history",
                        "Daily screen-on time, unlocks and per-app usage from the local database.",
                        "day, days, top"),
                tool("get_location", "Location",
                        "Read the last known coordinates and address.",
                        "address"),
                tool("location_history", "Location history",
                        "Recorded movement points and distance for a recent time window.",
                        "hours, limit"),
                tool("clipboard", "Clipboard",
                        "Read or write the clipboard.",
                        "action, text"),
                tool("play_glyph_sequence", "Glyph sequence",
                        "Play a one-shot Glyph sequence; turns off automatically.",
                        "frames, step_ms")
        )));

        groups.add(new Group("SYSTEM", Arrays.asList(
                tool("set_volume", "Volume",
                        "Set media, ring or alarm volume, or the ringer mode.",
                        "percent, ringer, stream"),
                tool("set_brightness", "Brightness",
                        "Set system screen brightness.",
                        "percent"),
                tool("set_network", "Network",
                        "Wi-Fi, mobile data, airplane mode, VPN.",
                        "kind, enabled"),
                tool("set_dnd", "Do not disturb",
                        "Turn DND on or off.",
                        "enabled"),
                tool("set_flashlight", "Flashlight",
                        "Toggle the camera flashlight.",
                        "enabled"),
                tool("media_control", "Media control",
                        "Play, pause, next, previous, stop or status.",
                        "action"),
                tool("set_alarm", "Set alarm",
                        "Set an alarm in the Clock app.",
                        "hour, minute, label, days"),
                tool("cancel_alarm", "Cancel alarm",
                        "Cancel the next alarm, a time, a label or all alarms.",
                        "mode, hour, minute, label, is_pm"),
                tool("set_timer", "Timer",
                        "Set a countdown in the Clock app.",
                        "seconds, label"),
                tool("set_wallpaper", "Wallpaper",
                        "Set the system wallpaper from a URI or color.",
                        "uri, color"),
                tool("lock_screen", "Lock screen",
                        "Lock the screen immediately via screen control.",
                        "")
        )));

        groups.add(new Group("NETWORK", Arrays.asList(
                tool("web_search", "Web search",
                        "Search DuckDuckGo with automatic Bing fallback; returns titles, URLs and snippets.",
                        "query, limit"),
                tool("fetch_webpage", "Fetch webpage",
                        "Fetch the main page text and truncate it.",
                        "url, max_length")
        )));

        groups.add(new Group("FILES", Arrays.asList(
                tool("workspace", "Prism Dive workspace",
                        "App-private files/workspace with full create/read/write/append/mkdir/delete/move/copy access, no prompts.",
                        "action, path, query, content, from, to, recursive"),
                tool("list_files", "List files",
                        "List a directory, search files or view downloads.",
                        "path, query"),
                tool("read_file", "Read file",
                        "Read a text file.",
                        "path"),
                tool("write_file", "Write file",
                        "Create, overwrite or append text.",
                        "path, content, mode"),
                tool("transfer_files", "Move / copy",
                        "Move, copy or rename files.",
                        "paths, to, mode"),
                tool("delete_files", "Delete files",
                        "Delete files or move them to trash.",
                        "paths, trash")
        )));

        groups.add(new Group("COMMS", Arrays.asList(
                tool("search_contacts", "Search contacts",
                        "Find contact phone numbers by name.",
                        "query, limit"),
                tool("send_sms", "Send SMS",
                        "Send an SMS to a number.",
                        "to, body"),
                tool("call", "Call",
                        "Call a number or contact.",
                        "to"),
                tool("search_messages", "Search messages",
                        "Read or search inbox and sent SMS.",
                        "query, box"),
                tool("calendar_events", "Calendar",
                        "Read events in a time range.",
                        "from, to, query"),
                tool("calendar_edit", "Edit calendar",
                        "Create, update or delete events.",
                        "action, event_id, title, start, end")
        )));

        groups.add(new Group("NOTIFY", Arrays.asList(
                tool("list_notifications", "Notifications",
                        "List current notifications, including reply actions.",
                        "filter"),
                tool("notification_history", "Notification history",
                        "Search all archived notifications by app, title, body or package.",
                        "query, package, hours, limit"),
                tool("notification_action", "Notification action",
                        "Reply, dismiss or run a notification action.",
                        "key, action, text"),
                tool("send_notification", "Send notification",
                        "Post a local notification.",
                        "title, body")
        )));

        groups.add(new Group("LIFE", Arrays.asList(
                tool("todo", "To-do list",
                        "Local to-do: list, add, toggle or remove items.",
                        "action, id, text"),
                tool("reminder", "Reminders",
                        "Create, list or cancel internal reminders, separate from system alarms.",
                        "action, id, title, body, at"),
                tool("local_calendar", "Local calendar",
                        "Local events with daily/weekly/monthly/yearly repeats; China holidays are built in.",
                        "action, id, date, time, title, note, repeat, until, from, to"),
                tool("diary", "Diary",
                        "Local diary with Markdown bodies and photo attachments.",
                        "action, id, date, title, body"),
                tool("ledger", "Money",
                        "Double-entry local ledger; plain-language assets, liabilities, income, expenses and reports.",
                        "action, id, date, amount, type, account, to_account, category, note, month"),
                tool("local_contacts", "Contacts",
                        "Local contacts: list, search, add, update or remove people kept inside Prism Dive.",
                        "action, id, query, name, phone, email, company, note, limit")
        )));

        groups.add(new Group("PHOTOS", Arrays.asList(
                tool("photos", "Photo library",
                        "Index all local photos with capture time, album, dimensions and saved AI analysis; detect and analyze new photos.",
                        "action, id, name, query, bucket, from, to, limit, offset, include_skipped, retry_errors")
        )));

        groups.add(new Group("MEMORY", Arrays.asList(
                tool("memory_search", "Search memory",
                        "Search durable memories; there is no list-all.",
                        "query, top_k"),
                tool("memory_add", "Remember",
                        "Add a durable fact, preference, plan, person or event.",
                        "content, type, scope, source"),
                tool("memory_delete", "Forget",
                        "Delete one memory by id from memory_search.",
                        "id")
        )));

        groups.add(new Group("SURFACE", Arrays.asList(
                tool("reply", "Reply",
                        "Show a reply to the user. The only visible answer channel.",
                        "text, title"),
                tool("ask_question", "Ask question",
                        "Blocking question card with choices; the turn pauses for an answer.",
                        "question, context, options, allow_text, recommendation"),
                tool("request_confirmation", "Confirm action",
                        "Blocking approval card for destructive or expensive actions.",
                        "action, target, consequences, confirm_label, cancel_label"),
                tool("collect_form", "Collect form",
                        "Blocking 2-4 field form; opens a full page.",
                        "title, description, fields, submit_label"),
                tool("present_report", "Markdown report",
                        "Full-screen Markdown report; 0-3 agent buttons plus fixed Reply/Archive.",
                        "markdown, title, actions, html, html_height"),
                tool("show_checklist", "Checklist",
                        "Non-blocking interactive checklist.",
                        "title, note, items"),
                tool("show_progress", "Progress",
                        "Non-blocking live progress surface; update with update_surface.",
                        "title, steps, percent, note"),
                tool("show_timeline", "Timeline",
                        "Non-blocking time-based plan.",
                        "title, items"),
                tool("show_comparison", "Compare options",
                        "Non-blocking comparison of 2-3 options.",
                        "title, options, recommendation"),
                tool("show_alert", "Alert",
                        "Non-blocking important alert.",
                        "title, cause, severity, action_label"),
                tool("present_artifact", "Artifact",
                        "Non-blocking text/code/document preview.",
                        "title, summary, kind, content"),
                tool("present_html", "HTML page",
                        "Non-blocking sandboxed HTML answer for custom layouts, charts or visual pages; inline or from workspace file.",
                        "title, summary, html, path, height, scope"),
                tool("update_surface", "Update surface",
                        "Update progress, title or note of a surface.",
                        "surface_id, percent, title, note, status"),
                tool("dismiss_surface", "Dismiss surface",
                        "Remove a surface that is no longer relevant.",
                        "surface_id, reason")
        )));

        groups.add(new Group("ADVANCED", Arrays.asList(
                tool("set_setting", "Settings",
                        "Read or write system, secure or global settings.",
                        "namespace, key, value"),
                tool("run_shell", "Shell",
                        "Run a shell command as the app; no root.",
                        "command, timeout_ms")
        )));

        return groups;
    }

    public static int totalTools() {
        int total = 0;
        for (Group group : groups()) total += group.tools.size();
        return total;
    }
}
