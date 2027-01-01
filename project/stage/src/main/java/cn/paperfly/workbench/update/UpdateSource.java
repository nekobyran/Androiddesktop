package cn.paperfly.workbench.update;

import java.io.IOException;
import java.net.URI;
import java.util.function.BooleanSupplier;

/** Session choices. Only AUTO may switch public hosts. NAS builds never enter this path. */
public enum UpdateSource {
    AUTO("自动"), GITEE("码云"), GITHUB("GitHub"), NAS("NAS");

    public final String label;
    UpdateSource(String label) { this.label = label; }

    public String page() {
        if (this == GITEE) return GiteeRelease.PAGE;
        if (this == GITHUB) return GitHubRelease.PAGE;
        throw new IllegalStateException();
    }

    URI downloadUrl(String version) {
        String base = page().substring(0, page().lastIndexOf('/'));
        return URI.create(base + "/download/v" + version + "/" + filename(version));
    }

    static String filename(String version) {
        return "OpenWorkbench-" + version + "-public-debug.apk";
    }

    public static final class Result {
        public final UpdateRelease release;
        public final UpdateSource checked;
        Result(UpdateRelease release, UpdateSource checked) {
            this.release = release;
            this.checked = checked;
        }
    }

    interface Lookup { UpdateRelease check(UpdateSource source) throws Exception; }
    interface Transfer { void download(UpdateSource source) throws Exception; }

    Result check(Lookup lookup, BooleanSupplier cancelled) throws Exception {
        if (this != AUTO) return new Result(lookup.check(this), this);
        UpdateRelease gitee;
        try {
            gitee = lookup.check(GITEE);
        } catch (Exception first) {
            if (cancelled.getAsBoolean()) throw first;
            try {
                return new Result(lookup.check(GITHUB), GITHUB);
            } catch (Exception second) {
                throw new IOException("码云和 GitHub 均无法完成检查，请稍后重试。", second);
            }
        }
        if (cancelled.getAsBoolean()) throw new IOException("更新操作已取消");
        UpdateRelease github;
        try {
            github = lookup.check(GITHUB);
        } catch (Exception second) {
            if (cancelled.getAsBoolean()) throw second;
            return new Result(gitee, GITEE);
        }
        if (gitee == null) return new Result(github, AUTO);
        if (github == null) return new Result(gitee, AUTO);
        int order = PublicRelease.compareVersions(gitee.version, github.version);
        UpdateRelease.require(order != 0 || (gitee.size == github.size && gitee.sha256.equals(github.sha256)),
                "两个更新源的安装包信息不一致，请稍后重新检查。");
        return new Result(order < 0 ? github : gitee, AUTO);
    }

    void download(UpdateRelease release, Transfer transfer, BooleanSupplier cancelled) throws Exception {
        UpdateSource first = release.source;
        UpdateRelease.require(this == first || (this == AUTO && (first == GITEE || first == GITHUB)),
                "更新源已变化，请重新检查");
        try {
            transfer.download(first);
        } catch (IOException failure) {
            if (this != AUTO || cancelled.getAsBoolean()) throw failure;
            transfer.download(first == GITEE ? GITHUB : GITEE);
        }
    }
}
