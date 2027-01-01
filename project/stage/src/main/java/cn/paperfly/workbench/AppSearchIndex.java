package cn.paperfly.workbench;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Pure Java search index builder and matcher for app names, pinyin, initials, and common aliases.
 * Keeps CJK/ASCII boundaries, punctuation, polyphones, and nicknames consistent without Android deps.
 */
final class AppSearchIndex {
    private static final Map<String, String> PACKAGE_ALIASES = new HashMap<>();
    private static final String[][] PHRASE_PINYIN = {
            {"音乐", "yinyue yy"},
            {"银行", "yinhang yh"},
            {"出行", "chuxing cx"},
            {"单车", "danche dc"},
            {"重庆", "chongqing cq"},
            {"收藏", "shoucang sc"},
            {"空调", "kongtiao kt"},
            {"校园", "xiaoyuan xy"},
            {"帧率", "zhenlv zl"},
            {"省电", "shengdian sd"},
            {"账单", "zhangdan zd"},
            {"解压", "jieya jy"},
            {"快传", "kuaichuan kc"},
            {"传输", "chuanshu cs"},
    };

    static {
        // Launcher aliases and fallback package labels need not contain the Chinese name.
        String bilibili = "哔哩哔哩 b站 bzhan bilibili blbl";
        PACKAGE_ALIASES.put("tv.danmaku.bili", bilibili);
        PACKAGE_ALIASES.put("tv.danmaku.bilibilihd", bilibili + " b站hd 哔哩哔哩hd");
        PACKAGE_ALIASES.put("com.bilibili.app.in", bilibili);
        PACKAGE_ALIASES.put("com.tencent.mm", "wechat wx");
        PACKAGE_ALIASES.put("com.eg.android.AlipayGphone", "zfb alipay");
        PACKAGE_ALIASES.put("com.xunmeng.pinduoduo", "pdd");
        PACKAGE_ALIASES.put("com.xingin.xhs", "xhs rednote");
        PACKAGE_ALIASES.put("com.ss.android.ugc.aweme", "dy douyin tiktok");
        PACKAGE_ALIASES.put("com.sina.weibo", "wb");
        PACKAGE_ALIASES.put("com.miHoYo.hkrpg", "星铁 崩铁 xingtie bengtie hsr");
        PACKAGE_ALIASES.put("com.miHoYo.Yuanshen", "ys genshin");
        PACKAGE_ALIASES.put("com.tencent.tmgp.sgame", "王者 农药 wzry");
        PACKAGE_ALIASES.put("com.tencent.tmgp.pubgmhd", "吃鸡 hpjy");
        PACKAGE_ALIASES.put("com.tencent.tmgp.dfm", "三角洲 sjz");
        PACKAGE_ALIASES.put("com.tencent.jkchess", "金铲铲 jcc");
        PACKAGE_ALIASES.put("com.tencent.lolm", "lol 英雄联盟 yxlm");
        PACKAGE_ALIASES.put("com.autonavi.minimap", "高德 gaode amap");
        PACKAGE_ALIASES.put("com.baidu.BaiduMap", "百度地图 bddt");
        PACKAGE_ALIASES.put("com.netease.cloudmusic", "云音乐 wyy");
        PACKAGE_ALIASES.put("com.tencent.qqmusic", "qq音乐 qqyy qqmusic");
        PACKAGE_ALIASES.put("com.tencent.qqmusicpad", "qq音乐 qqyy qqmusic");
        PACKAGE_ALIASES.put("com.coolapk.market", "酷安 kuan");
        PACKAGE_ALIASES.put("com.quark.browser", "夸克 kuake");
        PACKAGE_ALIASES.put("com.zhihu.android", "知乎 zhihu");
        PACKAGE_ALIASES.put("com.qiyi.video", "爱奇艺 aqy iqiyi");
        PACKAGE_ALIASES.put("com.qiyi.video.pad", "爱奇艺 aqy iqiyi");
        PACKAGE_ALIASES.put("com.tencent.qqlive", "腾讯视频 txsp");
        PACKAGE_ALIASES.put("com.youku.phone", "优酷 yk");
        PACKAGE_ALIASES.put("com.taobao.taobao", "淘宝 tb");
        PACKAGE_ALIASES.put("com.jingdong.app.mall", "京东 jd");
        PACKAGE_ALIASES.put("cn.wps.moffice_eng", "wps");
        PACKAGE_ALIASES.put("com.oplus.wpslauncher", "wps");
        PACKAGE_ALIASES.put("com.hihonor.wpslauncher", "wps");
        PACKAGE_ALIASES.put("com.dragon.read", "番茄小说 fqxs");
        PACKAGE_ALIASES.put("com.phoenix.read", "红果短剧 hgdj");
        PACKAGE_ALIASES.put("com.larus.nova", "豆包 db");
        PACKAGE_ALIASES.put("com.lemon.lv", "剪映 jy");
        PACKAGE_ALIASES.put("com.lemon.lvpro", "剪映 jy");
    }

    private AppSearchIndex() {}

    /**
     * Inserts spaces at CJK/ASCII boundaries before Han-Latin transliteration so mixed names
     * like "QQ音乐HD" or "哔哩哔哩HD" keep separate tokens ("QQ 音乐 HD").
     */
    static String prepareForTransliteration(String name) {
        if (name == null || name.isEmpty()) return "";
        StringBuilder out = new StringBuilder(name.length() + 4);
        int prevKind = 0; // 0=other, 1=han, 2=latin/digit
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            int kind = isHan(c) ? 1 : (isAsciiAlphaNum(c) ? 2 : 0);
            if (prevKind != 0 && kind != 0 && prevKind != kind) out.append(' ');
            out.append(c);
            prevKind = kind;
        }
        return out.toString();
    }

    static String buildSearchKey(String name, String packageName, String nameKey) {
        String safeName = name == null ? "" : name;
        String safePkg = packageName == null ? "" : packageName;
        String safeKey = nameKey == null ? "" : nameKey;

        StringBuilder initials = new StringBuilder();
        StringBuilder mixedInitials = new StringBuilder();
        StringBuilder token = new StringBuilder();
        for (int i = 0; i <= safeKey.length(); i++) {
            char c = i < safeKey.length() ? safeKey.charAt(i) : ' ';
            if (Character.isLetterOrDigit(c)) {
                token.append(c);
            } else if (token.length() > 0) {
                initials.append(token.charAt(0));
                if (isShortAsciiAcronym(safeName, token)) mixedInitials.append(token);
                else mixedInitials.append(token.charAt(0));
                token.setLength(0);
            }
        }

        StringBuilder out = new StringBuilder(safeName.length() * 4 + safePkg.length() + 32);
        appendToken(out, safeName);
        appendToken(out, compact(safeName));
        appendToken(out, safePkg);
        appendToken(out, safeKey);
        appendToken(out, compact(safeKey));
        appendToken(out, initials.toString());
        if (mixedInitials.length() > 0 && !mixedInitials.toString().equals(initials.toString())) {
            appendToken(out, mixedInitials.toString());
        }
        for (String[] pair : PHRASE_PINYIN) {
            if (safeName.contains(pair[0])) appendToken(out, pair[1]);
        }
        String alias = PACKAGE_ALIASES.get(safePkg);
        if (alias != null) appendToken(out, alias);
        return out.toString().toLowerCase(Locale.ROOT);
    }

    static boolean matches(String searchKey, String rawQuery) {
        if (rawQuery == null) return true;
        String query = rawQuery.trim().toLowerCase(Locale.ROOT);
        if (query.isEmpty()) return true;
        if (searchKey == null || searchKey.isEmpty()) return false;
        if (searchKey.contains(query)) return true;
        String compactQuery = compact(query);
        return !compactQuery.isEmpty() && searchKey.contains(compactQuery);
    }

    static String compact(String value) {
        if (value == null || value.isEmpty()) return "";
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isLetterOrDigit(c)) out.append(c);
        }
        return out.toString();
    }

    private static boolean isShortAsciiAcronym(String originalName, StringBuilder upperToken) {
        int len = upperToken.length();
        if (len < 2 || len > 4) return false;
        for (int i = 0; i < len; i++) {
            char c = upperToken.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9'))) return false;
        }
        // Only preserve the whole token when it actually appears as ASCII in the app's name
        // (e.g. "QQ", "HD", "AI", "OPPO", "WPS"), not for pinyin syllables like "BI" or "LI".
        return originalName.toUpperCase(Locale.ROOT).contains(upperToken.toString());
    }

    private static void appendToken(StringBuilder target, String value) {
        if (value == null || value.isEmpty()) return;
        if (target.length() > 0) target.append(' ');
        target.append(value);
    }

    private static boolean isHan(char c) {
        return Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN;
    }

    private static boolean isAsciiAlphaNum(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
    }
}
