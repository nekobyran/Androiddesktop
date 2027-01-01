package cn.paperfly.workbench.update;

/** A prompt is shown at most once per local calendar day, even across process restarts. */
final class ReminderPolicy {
    static boolean due(boolean enabled, String checked, String today) {
        return enabled && !today.equals(checked);
    }

    static boolean canPrompt(String confirmed,String shown,String today) {
        return today.equals(confirmed) && !today.equals(shown);
    }

    static String readableNotes(String notes) {
        return notes.replace("**","").replace("`","").replaceAll("(?m)^#{1,6} +","")
                .replaceAll("(?m)^- +","• ").trim();
    }

    static boolean available(boolean enabled, String installed, String version, String skipped) {
        if (!enabled || version.isEmpty() || version.equals(skipped)) return false;
        try { return PublicRelease.compareVersions(version, installed) > 0; }
        catch (IllegalArgumentException invalid) { return false; }
    }
}
