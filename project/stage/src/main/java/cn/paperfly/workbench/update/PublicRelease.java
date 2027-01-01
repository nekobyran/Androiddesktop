package cn.paperfly.workbench.update;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** Both public repositories use the same stable tag and universal APK naming contract. */
final class PublicRelease {
    private static final Pattern VERSION = Pattern.compile(
            "(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})");

    private PublicRelease() {}

    static String newerVersion(JSONObject release, String installed) throws Exception {
        String tag = release.getString("tag_name");
        UpdateRelease.require(tag.startsWith("v"), "发布标签不是正式版本");
        String version = tag.substring(1);
        return compareVersions(version, installed) > 0 ? version : null;
    }

    static int compareVersions(String a, String b) {
        Matcher first = VERSION.matcher(a), second = VERSION.matcher(b);
        UpdateRelease.require(first.matches() && second.matches(), "版本号不符合正式版格式");
        for (int i = 1; i <= 3; i++) {
            int result = Integer.compare(Integer.parseInt(first.group(i)), Integer.parseInt(second.group(i)));
            if (result != 0) return result;
        }
        return 0;
    }

    static JSONObject apk(JSONArray assets, UpdateSource source, String version) throws Exception {
        String filename = UpdateSource.filename(version);
        JSONObject found = null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            if (!filename.equals(asset.optString("name"))) continue;
            UpdateRelease.require(found == null, "发布包含重复安装包");
            found = asset;
        }
        UpdateRelease.require(found != null, "发布缺少 Android 安装包");
        UpdateRelease.require(source.downloadUrl(version).toString().equals(found.getString("browser_download_url")),
                "安装包地址无效");
        return found;
    }
}
