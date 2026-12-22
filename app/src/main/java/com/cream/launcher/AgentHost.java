package com.cream.launcher;

import java.util.List;

/** Desktop actions the Agent is allowed to perform. */
public interface AgentHost {
    List<AppEntry> searchApps(String query, int limit);

    boolean openAppByPackage(String packageName);

    boolean playGlyphSequence(List<GlyphController.Step> steps);

    int appCount();

    void openToolsDirectory();

    /** Open a surface as a full-screen page above the launcher and agent pages. */
    void openSurfaceFull(AgentSurface surface);

    /** Open an embedded HTML block in its own full-screen HTML viewer. */
    void openHtmlFull(String title, String html);
}
