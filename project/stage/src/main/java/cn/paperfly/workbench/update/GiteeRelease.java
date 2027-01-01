package cn.paperfly.workbench.update;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** The public mirror writes the digest as the last paragraph of each release. */
final class GiteeRelease {
    private static final String PROJECT = "/judydragon/paperfly-stage";
    private static final String API = "https://gitee.com/api/v5/repos" + PROJECT + "/releases/";
    static final String PAGE = "https://gitee.com" + PROJECT + "/releases/latest";
    static final URI LATEST = URI.create(API + "latest");
    private static final Pattern FOOTER = Pattern.compile(
            "(?:^|\\n)(?:\\*\\*)?APK SHA-256(?:\\*\\*)?[ \\t]*\\n`([0-9a-fA-F]{64})`\\s*\\z");
    private GiteeRelease() {}

    interface Attachments { String read(URI url) throws Exception; }

    static UpdateRelease parse(String body, String installed, Attachments fetch) throws Exception {
        JSONObject release = new JSONObject(body);
        UpdateRelease.require(!release.getBoolean("prerelease") && !release.optBoolean("draft", false),
                "码云正式版尚未同步完成");
        String version = PublicRelease.newerVersion(release, installed);
        if (version == null) return null;
        UpdateSource source = UpdateSource.GITEE;
        PublicRelease.apk(release.getJSONArray("assets"), source, version);
        String notes = release.getString("body").replace("\r\n", "\n");
        Matcher footer = FOOTER.matcher(notes);
        UpdateRelease.require(footer.find(), "码云安装包缺少 SHA-256 校验值");
        long id = UpdateRelease.integer(release, "id");
        UpdateRelease.require(id > 0, "码云发行版编号无效");
        JSONArray files = new JSONArray(fetch.read(URI.create(API + id + "/attach_files")));
        JSONObject apk = PublicRelease.apk(files, source, version);
        return UpdateRelease.fromPublic(source, version, notes.substring(0, footer.start()).trim(),
                source.downloadUrl(version), UpdateRelease.integer(apk, "size"), footer.group(1));
    }

    static URI downloadRedirect(String location, String version, int hop) {
        UpdateRelease.require(location != null, "码云下载缺少跳转地址");
        URI target;
        try {
            target = URI.create(location);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("码云下载跳转地址无效");
        }
        String filename = UpdateSource.filename(version);
        String path = target.getRawPath();
        boolean safe = "https".equals(target.getScheme()) && target.getRawUserInfo() == null
                && target.getRawFragment() == null && (target.getPort() == -1 || target.getPort() == 443)
                && path != null && target.normalize().equals(target);
        boolean attachment = hop == 0 && "gitee.com".equals(target.getHost()) && target.getRawQuery() == null
                && path.matches(PROJECT + "/attach_files/[0-9]+/download/" + Pattern.quote(filename));
        boolean cdn = (hop == 0 || hop == 1) && "foruda.gitee.com".equals(target.getHost())
                && path.matches("/attach_file/[0-9]+/" + Pattern.quote(filename.toLowerCase(Locale.ROOT)));
        UpdateRelease.require(safe && (attachment || cdn), "码云下载跳转目标无效");
        return target;
    }
}
