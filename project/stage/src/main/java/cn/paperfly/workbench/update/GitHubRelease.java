package cn.paperfly.workbench.update;

import java.net.URI;
import org.json.JSONObject;

/** Stable Android releases published by the project's public GitHub repository. */
final class GitHubRelease {
    private static final String REPOSITORY = "businiaoyo/paperfly-stage";
    static final String PAGE = "https://github.com/" + REPOSITORY + "/releases/latest";
    static final URI LATEST = URI.create("https://api.github.com/repos/" + REPOSITORY + "/releases/latest");
    private GitHubRelease() {}

    static UpdateRelease parse(String body, String installedVersion) throws Exception {
        JSONObject release = new JSONObject(body);
        if (release.getBoolean("draft") || release.getBoolean("prerelease")) return null;
        String version = PublicRelease.newerVersion(release, installedVersion);
        if (version == null) return null;
        UpdateSource source = UpdateSource.GITHUB;
        JSONObject apk = PublicRelease.apk(release.getJSONArray("assets"), source, version);
        UpdateRelease.require("uploaded".equals(apk.optString("state")), "GitHub 安装包尚未上传");
        String digest = apk.getString("digest");
        UpdateRelease.require(digest.startsWith("sha256:"), "GitHub 安装包缺少 SHA-256 校验值");
        return UpdateRelease.fromPublic(source, version, release.optString("body", ""), source.downloadUrl(version),
                UpdateRelease.integer(apk, "size"), digest.substring(7));
    }

    static URI downloadRedirect(String location) {
        UpdateRelease.require(location != null, "GitHub 下载重定向缺少地址");
        URI target;
        try {
            target = URI.create(location);
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("GitHub 下载跳转地址无效");
        }
        UpdateRelease.require("https".equals(target.getScheme())
                && "release-assets.githubusercontent.com".equals(target.getHost())
                && (target.getPort() == -1 || target.getPort() == 443)
                && target.getUserInfo() == null && target.getFragment() == null
                && target.getRawPath().startsWith("/github-production-release-asset/")
                && target.normalize().equals(target), "GitHub 下载跳转目标无效");
        return target;
    }
}
