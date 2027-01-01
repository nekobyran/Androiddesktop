package cn.paperfly.workbench.update;

import java.io.IOException;
import java.net.URI;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** The daily check may get both public manifests in one request. Manual checks always go direct. */
final class DailyRelease {
    private DailyRelease() {}

    interface Mirror { String read(URI uri) throws Exception; }

    static UpdateSource.Result check(String origin, String installed, Mirror mirror,
                                     UpdateSource.Lookup direct, BooleanSupplier cancelled) throws Exception {
        JSONObject data = null;
        if (!origin.isEmpty() && !cancelled.getAsBoolean()) {
            try {
                data = new JSONObject(mirror.read(URI.create(origin + "/v1/latest")));
            } catch (Exception unavailable) {
                // Public sources remain available without the mirror.
            }
        }
        JSONObject manifests = data;
        return UpdateSource.AUTO.check(source -> {
            if (cancelled.getAsBoolean()) throw new IOException("更新操作已取消");
            if (manifests != null) {
                try {
                    if (source == UpdateSource.GITHUB) {
                        JSONObject github = manifests.getJSONObject("github");
                        UpdateRelease.require(!github.getBoolean("draft") && !github.getBoolean("prerelease"),
                                "需要 GitHub 正式版");
                        return GitHubRelease.parse(github.toString(), installed);
                    }
                    JSONObject gitee = manifests.getJSONObject("gitee");
                    return GiteeRelease.parse(gitee.getJSONObject("release").toString(), installed,
                            ignored -> gitee.getJSONArray("files").toString());
                } catch (Exception invalid) {
                    // Retry only the missing or malformed side. AUTO still checks for conflicts.
                }
            }
            return direct.check(source);
        }, cancelled);
    }
}
