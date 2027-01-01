package io.github.androiddesktop

/** Bundled resources exposed by the trusted workbench origin. */
internal object HegimiPageResources {
    val ASSET_WHITELIST = listOf(
        "index.html", "hegimi-wallpaper.jpg", "agent.css", "agent.js", "agent-motion.js",
        "agent-profiles.js", "agent-profiles.css", "agent-workspace.js", "agent-workspace.css",
        "agent-settings.js", "agent-settings.css", "agent-clipboard.js",
        "official-model-provider.js", "official-model-provider.css", "official-workbench.js", "official-goals.js",
        "official-agents.js", "official-thread-actions.js", "official-reply-tools.js", "official-thread-actions.css",
        "official-chat-layout.js", "official-chat-layout.css", "official-projects.js", "official-add.js", "official-skills.js", "official-library.css", "official-composer-actions.css", "official-layout-metrics.js",
        "official-actions.js", "official-actions.css", "official-preferences.js", "official-preferences.css",
        "official-model-controls.js", "official-voice.js", "official-permissions.js",
        "official-commands.js", "official-session-tools.js", "official-replies.js", "official-replies.css",
        "plugin-frame.html", "plugin-frame.js",
    ).associate { "/agent/$it" to "neko-agent/$it" } + mapOf(
        "/agent/app-window.js" to "app-window.js",
        "/agent/app-window.css" to "app-window.css",
        "/agent/InterVariable.ttf" to "dms/InterVariable.ttf",
        "/agent/dms/InterVariable.ttf" to "dms/InterVariable.ttf",
    )
    val MIME_TYPES = mapOf(
        "html" to "text/html",
        "css" to "text/css",
        "js" to "application/javascript",
        "ttf" to "font/ttf",
        "jpg" to "image/jpeg",
    )
}
