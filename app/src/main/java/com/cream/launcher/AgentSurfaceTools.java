package com.cream.launcher;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.UUID;

/**
 * Presentation tools. These are the only way the model is allowed to put a
 * structured interaction on the home stage or in a thread.
 */
public final class AgentSurfaceTools {
    public static final String ASK_QUESTION = "ask_question";
    public static final String REQUEST_CONFIRMATION = "request_confirmation";
    public static final String COLLECT_FORM = "collect_form";
    public static final String PRESENT_REPORT = "present_report";
    public static final String SHOW_CHECKLIST = "show_checklist";
    public static final String SHOW_PROGRESS = "show_progress";
    public static final String SHOW_TIMELINE = "show_timeline";
    public static final String SHOW_COMPARISON = "show_comparison";
    public static final String SHOW_ALERT = "show_alert";
    public static final String PRESENT_ARTIFACT = "present_artifact";
    public static final String PRESENT_HTML = "present_html";
    public static final String REPLY = "reply";
    public static final String UPDATE_SURFACE = "update_surface";
    public static final String DISMISS_SURFACE = "dismiss_surface";

    private AgentSurfaceTools() {
    }

    public static boolean isSurfaceTool(String name) {
        switch (name) {
            case ASK_QUESTION:
            case REQUEST_CONFIRMATION:
            case COLLECT_FORM:
            case PRESENT_REPORT:
            case SHOW_CHECKLIST:
            case SHOW_PROGRESS:
            case SHOW_TIMELINE:
            case SHOW_COMPARISON:
            case SHOW_ALERT:
            case PRESENT_ARTIFACT:
            case PRESENT_HTML:
            case REPLY:
            case UPDATE_SURFACE:
            case DISMISS_SURFACE:
                return true;
            default:
                return false;
        }
    }

    public static boolean isBlocking(String name) {
        return ASK_QUESTION.equals(name)
                || REQUEST_CONFIRMATION.equals(name)
                || COLLECT_FORM.equals(name);
    }

    public static final class BuildResult {
        public AgentSurface surface;
        public String error;
    }

    /**
     * Creates a surface from a tool call. Blocking surfaces are created in the
     * waiting state; non-blocking surfaces are active immediately.
     */
    public static BuildResult create(Context activity, String name, JSONObject args,
                                     String conversationId, String callId) {
        BuildResult result = new BuildResult();
        try {
            AgentSurface surface = new AgentSurface();
            surface.conversationId = conversationId == null ? "" : conversationId;
            surface.callId = callId == null ? "" : callId;
            surface.scope = AgentSurface.SCOPE_HOME;
            surface.blocking = isBlocking(name);
            surface.status = surface.blocking
                    ? AgentSurface.STATUS_WAITING : AgentSurface.STATUS_ACTIVE;
            surface.priority = surface.blocking ? 5 : 1;

            switch (name) {
                case ASK_QUESTION:
                    buildQuestion(surface, args);
                    break;
                case REQUEST_CONFIRMATION:
                    buildConfirmation(surface, args);
                    break;
                case COLLECT_FORM:
                    buildForm(surface, args);
                    break;
                case PRESENT_REPORT:
                    buildReport(surface, args);
                    break;
                case SHOW_CHECKLIST:
                    buildChecklist(surface, args);
                    break;
                case SHOW_PROGRESS:
                    buildProgress(surface, args);
                    break;
                case SHOW_TIMELINE:
                    buildTimeline(surface, args);
                    break;
                case SHOW_COMPARISON:
                    buildComparison(surface, args);
                    break;
                case SHOW_ALERT:
                    buildAlert(surface, args);
                    break;
                case PRESENT_ARTIFACT:
                    buildArtifact(surface, args);
                    break;
                case PRESENT_HTML:
                    buildHtml(activity, surface, args);
                    break;
                case REPLY:
                    buildReply(surface, args);
                    break;
                default:
                    result.error = "未知 surface 工具: " + name;
                    return result;
            }

            // Blocking surfaces always live on the home stage so they can be
            // answered without opening the conversation. Reports are answers:
            // they always belong on the home stage too; chat-only replies use
            // the reply tool instead.
            if (surface.blocking || PRESENT_REPORT.equals(name)) {
                surface.scope = AgentSurface.SCOPE_HOME;
            } else if ("thread".equalsIgnoreCase(args.optString("scope", ""))) {
                surface.scope = AgentSurface.SCOPE_THREAD;
            }
            result.surface = surface;
            return result;
        } catch (Exception error) {
            result.error = error.getMessage() == null
                    ? error.getClass().getSimpleName() : error.getMessage();
            return result;
        }
    }

    private static void buildQuestion(AgentSurface surface, JSONObject args) throws Exception {
        String question = args.optString("question", "").trim();
        if (question.isEmpty()) throw new IllegalArgumentException("question 不能为空");
        JSONArray options = options(args.optJSONArray("options"));
        boolean allowText = args.optBoolean("allow_text", false);
        if (options.length() == 0 && !allowText) {
            throw new IllegalArgumentException("options 不能为空（或设置 allow_text=true）");
        }
        surface.type = AgentSurface.TYPE_QUESTION;
        surface.title = clip(args.optString("title", "Question"), 80);
        surface.subtitle = args.optString("context", "").trim();
        surface.payload.put("prompt", question);
        surface.payload.put("options", options);
        surface.payload.put("allow_text", allowText);
        surface.payload.put("recommendation", args.optString("recommendation", "").trim());
    }

    private static void buildConfirmation(AgentSurface surface, JSONObject args) throws Exception {
        String action = args.optString("action", "").trim();
        if (action.isEmpty()) throw new IllegalArgumentException("action 不能为空");
        surface.type = AgentSurface.TYPE_CONFIRMATION;
        surface.title = clip(args.optString("title", "Confirm"), 80);
        surface.payload.put("action", action);
        surface.payload.put("target", args.optString("target", "").trim());
        surface.payload.put("consequences", strings(args.optJSONArray("consequences"), 6));
        surface.payload.put("confirm_label",
                clip(args.optString("confirm_label", "CONFIRM").toUpperCase(), 24));
        surface.payload.put("cancel_label",
                clip(args.optString("cancel_label", "CANCEL").toUpperCase(), 24));
        surface.payload.put("destructive", args.optBoolean("destructive", false));
    }

    private static void buildForm(AgentSurface surface, JSONObject args) throws Exception {
        JSONArray fields = fields(args.optJSONArray("fields"));
        if (fields.length() == 0) throw new IllegalArgumentException("fields 不能为空");
        surface.type = AgentSurface.TYPE_FORM;
        surface.title = clip(args.optString("title", "Form"), 80);
        surface.subtitle = args.optString("description", "").trim();
        surface.payload.put("fields", fields);
        surface.payload.put("submit_label",
                clip(args.optString("submit_label", "SUBMIT").toUpperCase(), 24));
    }

    private static void buildReport(AgentSurface surface, JSONObject args) throws Exception {
        surface.type = AgentSurface.TYPE_REPORT;
        String markdown = args.optString("markdown", "").trim();
        String title = args.optString("title", "").trim();
        if (title.isEmpty() && !markdown.isEmpty()) title = reportHeading(markdown);
        if (title.isEmpty()) title = "Report";
        surface.title = clip(title, 100);
        if (!markdown.isEmpty()) {
            surface.payload.put("markdown", markdown);
            String plain = ReportMarkdown.plainText(markdown);
            if (!plain.isEmpty()) {
                surface.subtitle = RichText.excerpt(plain, 220);
            }
        }
        surface.payload.put("summary", clip(args.optString("summary", ""), 400));
        surface.payload.put("bullets", strings(args.optJSONArray("bullets"), 8));
        surface.payload.put("metrics", metrics(args.optJSONArray("metrics")));
        surface.payload.put("sections", sections(args.optJSONArray("sections")));
        String html = args.optString("html", "").trim();
        if (!html.isEmpty()) {
            surface.payload.put("html", html);
            if (args.has("html_height")) {
                surface.payload.put("html_height",
                        clampInt(args.optInt("html_height", 240), 100, 900));
            }
        }
        surface.payload.put("actions", ReportActions.reportButtons(
                args.optJSONArray("actions")));
    }

    private static String reportHeading(String markdown) {
        String[] lines = markdown.split("\n", -1);
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("# ")) {
                String heading = trimmed.substring(2).trim();
                if (!heading.isEmpty()) return heading;
            }
        }
        return "";
    }

    private static void buildHtml(Context activity, AgentSurface surface, JSONObject args)
            throws Exception {
        String html = args.optString("html", "").trim();
        String path = args.optString("path", "").trim();
        if (html.isEmpty() && !path.isEmpty()) {
            html = AgentWorkspaceToolbox.readText(activity, path).trim();
        }
        if (html.isEmpty()) {
            throw new IllegalArgumentException("html 或工作区 HTML 文件 path 不能为空");
        }
        surface.type = AgentSurface.TYPE_HTML;
        String title = args.optString("title", "").trim();
        if (title.isEmpty()) {
            title = path.isEmpty() ? "HTML" : new java.io.File(path).getName();
        }
        surface.title = clip(title, 100);
        surface.subtitle = clip(args.optString("summary",
                args.optString("description", "")), 300);
        surface.payload.put("html", html);
        if (args.has("height")) {
            surface.payload.put("height",
                    clampInt(args.optInt("height", 320), 120, 720));
        }
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static void buildReply(AgentSurface surface, JSONObject args) throws Exception {
        String text = args.optString("text", "").trim();
        if (text.isEmpty()) throw new IllegalArgumentException("text 不能为空");
        surface.type = AgentSurface.TYPE_REPLY;
        surface.title = clip(args.optString("title", ""), 80);
        surface.payload.put("text", text);
    }

    private static void buildChecklist(AgentSurface surface, JSONObject args) throws Exception {
        JSONArray items = checklistItems(args.optJSONArray("items"));
        if (items.length() == 0) throw new IllegalArgumentException("items 不能为空");
        surface.type = AgentSurface.TYPE_CHECKLIST;
        surface.title = clip(args.optString("title", "Checklist"), 100);
        surface.subtitle = clip(args.optString("note", ""), 300);
        surface.payload.put("items", items);
        surface.payload.put("note", clip(args.optString("note", ""), 300));
    }

    private static void buildProgress(AgentSurface surface, JSONObject args) throws Exception {
        surface.type = AgentSurface.TYPE_PROGRESS;
        surface.title = clip(args.optString("title", "Working"), 100);
        surface.subtitle = clip(args.optString("note", ""), 300);
        JSONArray steps = steps(args.optJSONArray("steps"));
        int percent = Math.max(0, Math.min(100, args.optInt("percent", -1)));
        if (percent < 0) {
            int done = 0;
            for (int i = 0; i < steps.length(); i++) {
                if ("done".equals(steps.optJSONObject(i).optString("status"))) done++;
            }
            percent = steps.length() == 0 ? 0 : Math.round(done * 100f / steps.length());
        }
        surface.payload.put("steps", steps);
        surface.payload.put("percent", percent);
        surface.payload.put("note", clip(args.optString("note", ""), 300));
    }

    private static void buildTimeline(AgentSurface surface, JSONObject args) throws Exception {
        JSONArray items = timeline(args.optJSONArray("items"));
        if (items.length() == 0) throw new IllegalArgumentException("items 不能为空");
        surface.type = AgentSurface.TYPE_TIMELINE;
        surface.title = clip(args.optString("title", "Timeline"), 100);
        surface.subtitle = clip(args.optString("note", ""), 300);
        surface.payload.put("items", items);
    }

    private static void buildComparison(AgentSurface surface, JSONObject args) throws Exception {
        JSONArray options = compareOptions(args.optJSONArray("options"));
        if (options.length() < 2) throw new IllegalArgumentException("options 至少需要两个");
        surface.type = AgentSurface.TYPE_COMPARISON;
        surface.title = clip(args.optString("title", "Compare"), 100);
        surface.payload.put("options", options);
        surface.payload.put("recommendation", args.optString("recommendation", "").trim());
    }

    private static void buildAlert(AgentSurface surface, JSONObject args) throws Exception {
        surface.type = AgentSurface.TYPE_ALERT;
        surface.title = clip(args.optString("title", "Attention"), 100);
        surface.payload.put("severity",
                oneOf(args.optString("severity", "info"), "info", "warning", "error"));
        surface.payload.put("cause", args.optString("cause", "").trim());
        surface.payload.put("action_label",
                clip(args.optString("action_label", "OPEN").toUpperCase(), 24));
    }

    private static void buildArtifact(AgentSurface surface, JSONObject args) throws Exception {
        surface.type = AgentSurface.TYPE_ARTIFACT;
        surface.title = clip(args.optString("title", "Artifact"), 100);
        surface.payload.put("kind",
                oneOf(args.optString("kind", "text"), "text", "markdown", "code"));
        surface.payload.put("summary", clip(args.optString("summary", ""), 400));
        surface.payload.put("content", args.optString("content", ""));
    }

    private static JSONArray options(JSONArray raw) throws Exception {
        JSONArray out = new JSONArray();
        if (raw == null) return out;
        for (int i = 0; i < raw.length() && out.length() < 6; i++) {
            Object value = raw.opt(i);
            JSONObject option = new JSONObject();
            if (value instanceof JSONObject) {
                JSONObject source = (JSONObject) value;
                option.put("id", source.optString("id", "opt_" + i));
                option.put("label", clip(source.optString("label",
                        source.optString("title", "Option " + (i + 1))), 120));
                option.put("description", source.optString("description", ""));
            } else {
                String label = clip(String.valueOf(value), 120);
                option.put("id", "opt_" + i);
                option.put("label", label);
                option.put("description", "");
            }
            out.put(option);
        }
        return out;
    }

    private static JSONArray fields(JSONArray raw) throws Exception {
        JSONArray out = new JSONArray();
        if (raw == null) return out;
        for (int i = 0; i < raw.length() && out.length() < 6; i++) {
            Object value = raw.opt(i);
            JSONObject field = new JSONObject();
            if (value instanceof JSONObject) {
                JSONObject source = (JSONObject) value;
                String label = clip(source.optString("label", ""), 80);
                if (label.isEmpty()) continue;
                field.put("id", source.optString("id",
                        "field_" + i));
                field.put("label", label);
                field.put("type", oneOf(source.optString("type", "text"),
                        "text", "number", "date"));
                field.put("placeholder", clip(source.optString("placeholder", ""), 120));
                field.put("required", source.optBoolean("required", false));
            } else {
                String label = clip(String.valueOf(value), 80);
                if (label.isEmpty()) continue;
                field.put("id", "field_" + i);
                field.put("label", label);
                field.put("type", "text");
                field.put("placeholder", "");
                field.put("required", false);
            }
            out.put(field);
        }
        return out;
    }

    private static JSONArray checklistItems(JSONArray raw) throws Exception {
        JSONArray out = new JSONArray();
        if (raw == null) return out;
        for (int i = 0; i < raw.length() && out.length() < 20; i++) {
            Object value = raw.opt(i);
            JSONObject item = new JSONObject();
            if (value instanceof JSONObject) {
                JSONObject source = (JSONObject) value;
                item.put("id", source.optString("id", "item_" + i));
                item.put("text", source.optString("text",
                        source.optString("label", "")));
                item.put("done", source.optBoolean("done", false));
            } else {
                item.put("id", "item_" + i);
                item.put("text", String.valueOf(value));
                item.put("done", false);
            }
            if (!item.optString("text").isEmpty()) out.put(item);
        }
        return out;
    }

    private static JSONArray steps(JSONArray raw) throws Exception {
        JSONArray out = new JSONArray();
        if (raw == null) return out;
        for (int i = 0; i < raw.length() && out.length() < 12; i++) {
            Object value = raw.opt(i);
            JSONObject step = new JSONObject();
            if (value instanceof JSONObject) {
                JSONObject source = (JSONObject) value;
                step.put("label", clip(source.optString("label",
                        source.optString("text", "")), 160));
                step.put("status", oneOf(source.optString("status", "todo"),
                        "done", "current", "todo", "blocked"));
            } else {
                step.put("label", clip(String.valueOf(value), 160));
                step.put("status", "todo");
            }
            if (!step.optString("label").isEmpty()) out.put(step);
        }
        return out;
    }

    private static JSONArray timeline(JSONArray raw) throws Exception {
        JSONArray out = new JSONArray();
        if (raw == null) return out;
        for (int i = 0; i < raw.length() && out.length() < 12; i++) {
            Object value = raw.opt(i);
            if (!(value instanceof JSONObject)) continue;
            JSONObject source = (JSONObject) value;
            JSONObject item = new JSONObject();
            item.put("time", clip(source.optString("time", ""), 24));
            item.put("title", clip(source.optString("title", ""), 120));
            item.put("detail", source.optString("detail", ""));
            if (!item.optString("title").isEmpty()) out.put(item);
        }
        return out;
    }

    private static JSONArray compareOptions(JSONArray raw) throws Exception {
        JSONArray out = new JSONArray();
        if (raw == null) return out;
        for (int i = 0; i < raw.length() && out.length() < 4; i++) {
            Object value = raw.opt(i);
            if (!(value instanceof JSONObject)) continue;
            JSONObject source = (JSONObject) value;
            JSONObject option = new JSONObject();
            option.put("title", clip(source.optString("title", ""), 100));
            option.put("details", strings(source.optJSONArray("details"), 5));
            option.put("recommended", source.optBoolean("recommended", false));
            if (!option.optString("title").isEmpty()) out.put(option);
        }
        return out;
    }

    private static JSONArray metrics(JSONArray raw) throws Exception {
        JSONArray out = new JSONArray();
        if (raw == null) return out;
        for (int i = 0; i < raw.length() && out.length() < 4; i++) {
            JSONObject source = raw.optJSONObject(i);
            if (source == null) continue;
            JSONObject metric = new JSONObject();
            metric.put("label", clip(source.optString("label", ""), 40));
            metric.put("value", clip(source.optString("value", ""), 40));
            metric.put("delta", clip(source.optString("delta", ""), 24));
            if (!metric.optString("label").isEmpty()) out.put(metric);
        }
        return out;
    }

    private static JSONArray sections(JSONArray raw) throws Exception {
        JSONArray out = new JSONArray();
        if (raw == null) return out;
        for (int i = 0; i < raw.length() && out.length() < 8; i++) {
            JSONObject source = raw.optJSONObject(i);
            if (source == null) continue;
            JSONObject section = new JSONObject();
            section.put("heading", clip(source.optString("heading", ""), 80));
            section.put("text", source.optString("text", ""));
            if (!section.optString("heading").isEmpty()
                    || !section.optString("text").isEmpty()) out.put(section);
        }
        return out;
    }

    private static JSONArray strings(JSONArray raw, int limit) {
        JSONArray out = new JSONArray();
        if (raw == null) return out;
        for (int i = 0; i < raw.length() && out.length() < limit; i++) {
            String value = String.valueOf(raw.opt(i));
            if (!value.trim().isEmpty()) out.put(value);
        }
        return out;
    }

    private static String oneOf(String value, String... allowed) {
        for (String item : allowed) {
            if (item.equals(value)) return value;
        }
        return allowed[0];
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        String clean = value.trim();
        return clean.length() <= max ? clean : clean.substring(0, max) + "…";
    }

    // ------------------------------------------------------------------
    // Model-facing definitions

    public static JSONArray definitions() {
        JSONArray tools = new JSONArray();
        try {
            tools.put(tool(REPLY,
                    "Show a reply to the user. This is the ONLY way the user can see an answer: ordinary assistant text is invisible. Use it for every chat reply, explanation, result, or follow-up, then end with 完事.",
                    new String[]{"text"}, new JSONObject()
                            .put("text", p("string", "The reply the user will read"))
                            .put("title", p("string", "Optional short heading"))));
            tools.put(tool(ASK_QUESTION,
                    "Ask the user a question with choices. This is a blocking surface: the turn pauses until the user answers, then their answer becomes the tool result. Use it instead of asking in plain text.",
                    new String[]{"question"}, new JSONObject()
                            .put("question", p("string", "The question to display"))
                            .put("context", p("string", "Optional context above the options"))
                            .put("options", aObject("2-4 choices; each can have label and description"))
                            .put("allow_text", p("boolean", "Also allow a free-text answer"))
                            .put("recommendation", p("string", "Optional suggested choice"))
                            .put("title", p("string", "Short card title"))));
            tools.put(tool(REQUEST_CONFIRMATION,
                    "Ask the user to approve an action before doing it. Blocking surface. Use for destructive, expensive, or irreversible actions.",
                    new String[]{"action"}, new JSONObject()
                            .put("action", p("string", "What will happen"))
                            .put("target", p("string", "The target of the action"))
                            .put("consequences", aString("What changes if confirmed"))
                            .put("confirm_label", p("string", "Confirm button label"))
                            .put("cancel_label", p("string", "Cancel button label"))
                            .put("destructive", p("boolean", "Mark as destructive"))
                            .put("title", p("string", "Short card title"))));
            tools.put(tool(COLLECT_FORM,
                    "Collect 2-4 structured fields from the user. Blocking surface; usually opens a full form page. Use only when needed.",
                    new String[]{"title", "fields"}, new JSONObject()
                            .put("title", p("string", "Form title"))
                            .put("description", p("string", "Short description"))
                            .put("fields", new JSONObject()
                                    .put("type", "array")
                                    .put("description", "Fields: id, label, type=text|number|date, placeholder, required")
                                    .put("items", new JSONObject()
                                            .put("type", "object")
                                            .put("properties", new JSONObject()
                                                    .put("id", p("string", "Field id"))
                                                    .put("label", p("string", "Label"))
                                                    .put("type", e("Input type", "text", "number", "date"))
                                                    .put("placeholder", p("string", "Hint"))
                                                    .put("required", p("boolean", "Required")))))
                            .put("submit_label", p("string", "Submit label"))));
            tools.put(tool(PRESENT_REPORT,
                    "Show a report on the dedicated full-screen report page. The report "
                            + "body is 100% Markdown in the `markdown` field (no JSON/HTML "
                            + "structure). Supported Markdown: headings, paragraphs, lists, "
                            + "task lists, tables, blockquotes, code blocks, rules and links. "
                            + "The bottom always has fixed Reply and Archive buttons; do NOT "
                            + "add archive, dismiss, defer/snooze, close or reply buttons. "
                            + "You may add 0-3 custom buttons above them either as Markdown "
                            + "action links `[label](cream://action/<function>?params)` inside "
                            + "`markdown` (preferred) or in `actions`. All buttons are peer-level "
                            + "and render vertically at the bottom; labels should be short "
                            + "(2-6 Chinese characters).",
                    new String[]{"markdown"}, new JSONObject()
                            .put("title", p("string",
                                    "Optional short report title; if omitted the first # heading is used"))
                            .put("markdown", p("string",
                                    "Report body, 100% Markdown. Put the main title in a # heading. "
                                            + "Optional custom buttons are Markdown links: "
                                            + "[文案](cream://action/<function>?key=value&...). "
                                            + "Functions: open_app(package), open_url(url), copy(text), "
                                            + "reference, open_calendar(at), open_tasks, open_today, "
                                            + "todo(text), reminder(title,at), memory(text), want(text). "
                                            + "Max 3 custom buttons; never include archive/dismiss/defer/reply/none."))
                            .put("actions", new JSONObject()
                                    .put("type", "array")
                                    .put("description", "Optional legacy/structured 0-3 custom buttons; "
                                            + "same allowed functions as Markdown action links. "
                                            + "Archive/dismiss/defer/reply are fixed by the report screen.")
                                    .put("items", new JSONObject()
                                            .put("type", "object")
                                            .put("properties", new JSONObject()
                                                    .put("label", p("string", "Short label, max 16 chars"))
                                                    .put("function", e("Action",
                                                            ReportActions.OPEN_APP,
                                                            ReportActions.OPEN_URL,
                                                            ReportActions.COPY,
                                                            ReportActions.REFERENCE,
                                                            ReportActions.OPEN_CALENDAR,
                                                            ReportActions.OPEN_TASKS,
                                                            ReportActions.OPEN_TODAY,
                                                            ReportActions.TODO,
                                                            ReportActions.REMINDER,
                                                            ReportActions.MEMORY,
                                                            ReportActions.WANT))
                                                    .put("args", new JSONObject()
                                                            .put("type", "object")
                                                            .put("description", "open_app: package; "
                                                                    + "open_url: url; copy: text; "
                                                                    + "todo: text; reminder: title, at; "
                                                                    + "memory: text; want: text")))))
                            .put("html", p("string",
                                    "Optional legacy self-contained HTML block inserted below the "
                                            + "Markdown; prefer present_html for visual pages."))
                            .put("html_height", p("integer",
                                    "Optional HTML block height in dp (100-900)"))));
            tools.put(tool(SHOW_CHECKLIST,
                    "Show an interactive checklist. Non-blocking; the user can tick items later. Use for multi-step plans, packing, or routines.",
                    new String[]{"title", "items"}, new JSONObject()
                            .put("title", p("string", "Checklist title"))
                            .put("note", p("string", "Short note"))
                            .put("items", aString("Checklist items"))));
            tools.put(tool(SHOW_PROGRESS,
                    "Show a live progress surface. Non-blocking. Call update_surface with the same surface_id to move it forward.",
                    new String[]{"title"}, new JSONObject()
                            .put("title", p("string", "Progress title"))
                            .put("steps", new JSONObject()
                                    .put("type", "array")
                                    .put("description", "Steps: label, status=done|current|todo|blocked")
                                    .put("items", new JSONObject()
                                            .put("type", "object")
                                            .put("properties", new JSONObject()
                                                    .put("label", p("string", "Label"))
                                                    .put("status", e("Status", "done", "current", "todo", "blocked")))))
                            .put("percent", p("integer", "0-100; omit to compute from steps"))
                            .put("note", p("string", "Short note"))));
            tools.put(tool(SHOW_TIMELINE,
                    "Show a timeline of time-based items. Non-blocking. Use for agendas, travel plans, or a day plan.",
                    new String[]{"title", "items"}, new JSONObject()
                            .put("title", p("string", "Timeline title"))
                            .put("items", new JSONObject()
                                    .put("type", "array")
                                    .put("description", "Items: time, title, detail")
                                    .put("items", new JSONObject()
                                            .put("type", "object")
                                            .put("properties", new JSONObject()
                                                    .put("time", p("string", "HH:mm or label"))
                                                    .put("title", p("string", "Title"))
                                                    .put("detail", p("string", "Detail")))))));
            tools.put(tool(SHOW_COMPARISON,
                    "Show a comparison of 2-3 options. Non-blocking. If the user must choose, follow with ask_question.",
                    new String[]{"title", "options"}, new JSONObject()
                            .put("title", p("string", "Comparison title"))
                            .put("recommendation", p("string", "Recommended option or summary"))
                            .put("options", new JSONObject()
                                    .put("type", "array")
                                    .put("description", "Options: title, details[]")
                                    .put("items", new JSONObject()
                                            .put("type", "object")
                                            .put("properties", new JSONObject()
                                                    .put("title", p("string", "Option title"))
                                                    .put("details", aString("Details")))))));
            tools.put(tool(SHOW_ALERT,
                    "Show a short alert for something important. Non-blocking. Use for exceptions that need attention, not for ordinary reports.",
                    new String[]{"title"}, new JSONObject()
                            .put("title", p("string", "Alert title"))
                            .put("cause", p("string", "Why it matters"))
                            .put("severity", e("Severity", "info", "warning", "error"))
                            .put("action_label", p("string", "Action label"))));
            tools.put(tool(PRESENT_ARTIFACT,
                    "Show a text artifact (draft, note, code, document). Non-blocking. The full page shows the content; the home card is a preview.",
                    new String[]{"title", "content"}, new JSONObject()
                            .put("title", p("string", "Artifact title"))
                            .put("summary", p("string", "Short summary"))
                            .put("kind", e("Content kind", "text", "markdown", "code"))
                            .put("content", p("string", "Full content"))));
            tools.put(tool(PRESENT_HTML,
                    "Show a self-contained HTML page/card as the answer instead of a plain "
                            + "reply or report. Use for custom layouts, styled cards, charts, "
                            + "dashboards or visual pages. HTML runs in a sandboxed WebView: "
                            + "inline CSS/SVG/JS and data URLs work; external network, file "
                            + "and content access are blocked. Respond with HTML inline or "
                            + "point path to a workspace HTML file. Non-blocking; default home, "
                            + "set scope=thread for conversation-only.",
                    new String[]{"title"}, new JSONObject()
                            .put("title", p("string", "HTML title"))
                            .put("summary", p("string", "Optional short description"))
                            .put("html", p("string", "Self-contained HTML document or fragment"))
                            .put("path", p("string", "Optional workspace file path containing HTML; used when html is empty"))
                            .put("height", p("integer", "Preview height in dp 120-720, default 320"))
                            .put("scope", e("Where to show", "home", "thread"))));
            tools.put(tool(UPDATE_SURFACE,
                    "Update an existing non-blocking surface. Use the surface_id returned by the creation tool. Can update percent, status, title, or note.",
                    new String[]{"surface_id"}, new JSONObject()
                            .put("surface_id", p("string", "Surface id"))
                            .put("percent", p("integer", "New progress 0-100"))
                            .put("title", p("string", "New title"))
                            .put("note", p("string", "New subtitle/note"))
                            .put("status", p("string", "Optional status label"))));
            tools.put(tool(DISMISS_SURFACE,
                    "Dismiss a surface that is no longer relevant.",
                    new String[]{"surface_id"}, new JSONObject()
                            .put("surface_id", p("string", "Surface id"))
                            .put("reason", p("string", "Why it is being dismissed"))));
        } catch (Exception ignored) {
        }
        return tools;
    }

    private static JSONObject tool(String name, String description, String[] required,
                                   JSONObject properties) throws Exception {
        JSONObject function = new JSONObject();
        function.put("name", name);
        function.put("description", description);
        JSONObject params = new JSONObject();
        params.put("type", "object");
        params.put("properties", properties);
        JSONArray requiredArray = new JSONArray();
        for (String item : required) requiredArray.put(item);
        if (requiredArray.length() > 0) params.put("required", requiredArray);
        function.put("parameters", params);
        JSONObject tool = new JSONObject();
        tool.put("type", "function");
        tool.put("function", function);
        return tool;
    }

    private static JSONObject p(String type, String description) throws Exception {
        return new JSONObject().put("type", type).put("description", description);
    }

    private static JSONObject e(String description, String... values) throws Exception {
        JSONArray items = new JSONArray();
        for (String value : values) items.put(value);
        return new JSONObject().put("type", "string")
                .put("description", description).put("enum", items);
    }

    private static JSONObject aString(String description) throws Exception {
        return new JSONObject().put("type", "array").put("description", description)
                .put("items", new JSONObject().put("type", "string"));
    }

    private static JSONObject aObject(String description) throws Exception {
        return new JSONObject().put("type", "array").put("description", description)
                .put("items", new JSONObject().put("type", "object")
                        .put("properties", new JSONObject()
                                .put("label", p("string", "Option label"))
                                .put("description", p("string", "Option detail"))));
    }
}
