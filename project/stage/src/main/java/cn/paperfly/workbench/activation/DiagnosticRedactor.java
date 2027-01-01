package cn.paperfly.workbench.activation;

import java.util.ArrayList;
import java.util.List;

/**
 * Redacts sensitive material and bounds diagnostic text before persistence or export.
 * All scanners are strictly iterative, bounded, and linear-time (no regex backtracking or recursion).
 */
final class DiagnosticRedactor {
    static final String REDACTED = "[REDACTED]";
    static final int MAX_RAW_SCAN_CHARS = 16384;
    static final int MAX_SHELL_OUTPUT_CHARS = 240;
    static final int MAX_EXCEPTION_MESSAGE_CHARS = 360;
    static final int MAX_DETAIL_CHARS = 1200;
    static final int MAX_CAUSE_DEPTH = 8;

    private static final String PEM_BEGIN = "-----BEGIN ";
    private static final String PEM_END = "-----END ";
    private static final String PEM_DASHES = "-----";
    private static final int MAX_PEM_LABEL_CHARS = 64;
    private static final int MAX_KEY_LOOKBACK_CHARS = 80;
    private static final int PAIRING_CONTEXT_WINDOW_CHARS = 40;

    private static final String[] CHINESE_SENSITIVE_KEYS = {
            "配对码", "验证码", "授权码", "密码", "口令", "密钥", "私钥", "公钥", "令牌", "凭证", "证书"
    };

    private static final String[] CORE_SENSITIVE_WORDS = {
            "token", "secret", "password", "passwd", "passphrase", "pwd",
            "apikey", "credential", "credentials", "passcode", "otp", "pin",
            "certificate", "cert"
    };

    private static final String[] SPACE_QUALIFIERS = {
            "access", "refresh", "id", "auth", "session", "api", "csrf", "bearer",
            "adb", "oauth", "device", "pair", "pairing", "client", "shared", "app",
            "signing", "jwt", "master", "user", "service", "security"
    };

    private static final String[] KEY_QUALIFIERS = {
            "private", "public", "api", "auth", "signing", "session", "master",
            "encryption", "aes", "rsa", "tls", "ssh", "adb", "client", "shared",
            "secret", "pub", "priv"
    };

    private static final String[] CODE_QUALIFIERS = {
            "pair", "pairing", "pass", "pin", "verification", "auth", "otp"
    };

    private static final String[] SAFE_CODE_QUALIFIERS = {
            "exit", "error", "status", "result", "return", "http", "response"
    };

    private static final int KEY_NONE = 0;
    private static final int KEY_AUTH_HEADER = 1;
    private static final int KEY_SENSITIVE_EN = 2;
    private static final int KEY_SENSITIVE_CN = 3;
    private static final int KEY_GENERIC_CODE = 4;

    private DiagnosticRedactor() {}

    static String sanitizeShellOutput(String raw) {
        return redactSingleLine(raw, MAX_SHELL_OUTPUT_CHARS);
    }

    static String redactSingleLine(String raw, int maxBodyChars, String... explicitSecrets) {
        if (raw == null || raw.isEmpty()) return "";
        try {
            boolean truncatedInput = raw.length() > MAX_RAW_SCAN_CHARS;
            String normalized = normalizeText(raw, explicitSecrets);
            String redacted = redactMultiline(normalized, explicitSecrets);
            String collapsed = collapseAllWhitespace(redacted);
            if (collapsed.isEmpty()) return "";
            return truncateWithEllipsis(collapsed, maxBodyChars, truncatedInput);
        } catch (Throwable ignored) {
            return REDACTED;
        }
    }

    static String sanitizeDetail(String raw, String... explicitSecrets) {
        if (raw == null || raw.isEmpty()) return "";
        try {
            boolean truncatedInput = raw.length() > MAX_RAW_SCAN_CHARS;
            String normalized = normalizeText(raw, explicitSecrets);
            String redacted = redactMultiline(normalized, explicitSecrets);
            String cleaned = cleanMultiline(redacted);
            if (cleaned.isEmpty()) return "";
            return truncateWithEllipsis(cleaned, MAX_DETAIL_CHARS, truncatedInput);
        } catch (Throwable ignored) {
            return REDACTED;
        }
    }

    static String formatThrowableDetail(Throwable error, String... explicitSecrets) {
        if (error == null) return "";
        try {
            StringBuilder out = new StringBuilder();
            List<Throwable> visited = new ArrayList<>();
            boolean truncated = false;
            Throwable current = error;
            while (current != null) {
                if (visited.size() >= MAX_CAUSE_DEPTH) {
                    truncated = true;
                    break;
                }
                if (containsIdentity(visited, current)) break;
                visited.add(current);
                String type = safeTypeName(current);
                String rawMessage = safeMessage(current);
                String message = redactSingleLine(rawMessage, MAX_EXCEPTION_MESSAGE_CHARS, explicitSecrets);
                String line = message.isEmpty() ? type : type + ": " + message;
                if (out.length() > 0) {
                    if (out.length() + 1 >= MAX_DETAIL_CHARS) {
                        truncated = true;
                        break;
                    }
                    out.append('\n');
                }
                int remaining = MAX_DETAIL_CHARS - out.length();
                if (line.length() > remaining) {
                    out.append(truncateWithEllipsis(line, Math.max(0, remaining - 1), false));
                    return out.toString();
                }
                out.append(line);
                current = safeCause(current);
            }
            if (truncated && out.length() > 0 && out.charAt(out.length() - 1) != '…') {
                return truncateWithEllipsis(out.toString(), MAX_DETAIL_CHARS, true);
            }
            return out.toString();
        } catch (Throwable ignored) {
            return safeTypeName(error);
        }
    }

    private static String safeTypeName(Throwable error) {
        if (error == null) return "Throwable";
        try {
            String type = error.getClass().getSimpleName();
            return type.isEmpty() ? error.getClass().getName() : type;
        } catch (Throwable ignored) {
            return "Throwable";
        }
    }

    private static String safeMessage(Throwable error) {
        try {
            return error.getMessage();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static Throwable safeCause(Throwable error) {
        try {
            return error.getCause();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String normalizeText(String raw, String... explicitSecrets) {
        int limit = Math.min(raw.length(), MAX_RAW_SCAN_CHARS);
        if (raw.length() > MAX_RAW_SCAN_CHARS) {
            if (explicitSecrets != null) {
                for (String secret : explicitSecrets) {
                    if (secret == null || secret.length() < 4) continue;
                    int searchStart = Math.max(0, limit - secret.length() + 1);
                    int idx = raw.indexOf(secret, searchStart);
                    if (idx >= 0 && idx < limit && idx + secret.length() > limit) {
                        limit = idx;
                    }
                }
            }
            if (limit > 0 && limit < raw.length()
                    && !isRawWhitespace(raw.charAt(limit - 1))
                    && !isRawWhitespace(raw.charAt(limit))) {
                int wsSearchFloor = Math.max(0, limit - 256);
                for (int k = limit - 1; k >= wsSearchFloor; k--) {
                    if (isRawWhitespace(raw.charAt(k))) {
                        limit = k;
                        break;
                    }
                }
            }
        }
        StringBuilder out = new StringBuilder(limit);
        for (int i = 0; i < limit; i++) {
            char c = raw.charAt(i);
            if (c == '\u001b' && i + 1 < limit) {
                char next = raw.charAt(i + 1);
                if (next == '[') {
                    int j = i + 2;
                    while (j < limit) {
                        char seq = raw.charAt(j);
                        j++;
                        if (seq >= 0x40 && seq <= 0x7E) break;
                    }
                    i = j - 1;
                    continue;
                } else if (next == ']') {
                    int j = i + 2;
                    while (j < limit) {
                        char seq = raw.charAt(j);
                        if (seq == '\u0007') {
                            j++;
                            break;
                        }
                        if (seq == '\u001b' && j + 1 < limit && raw.charAt(j + 1) == '\\') {
                            j += 2;
                            break;
                        }
                        j++;
                    }
                    i = j - 1;
                    continue;
                }
            }
            if (c == '\r') {
                out.append('\n');
                if (i + 1 < limit && raw.charAt(i + 1) == '\n') i++;
            } else if (c == '\n' || c == '\t') {
                out.append(c);
            } else if (c >= 32 && c != 127) {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String redactMultiline(String text, String... explicitSecrets) {
        if (text.isEmpty()) return "";
        String result = redactExplicitSecrets(text, explicitSecrets);
        result = redactPemBlocks(result);
        result = redactUrlCredentials(result);
        result = redactSshPublicKeys(result);
        result = redactKeyValueAndHeaders(result);
        result = redactSpaceLabeledSecrets(result);
        result = redactPairingAndLoopbackCodes(result);
        result = redactJwtTokens(result);
        result = redactAdbPubKeysAndPaddedBase64(result);
        result = redactStructuredSecretTokens(result);
        result = redactHighEntropyTokens(result);
        return result;
    }

    private static String redactExplicitSecrets(String text, String... explicitSecrets) {
        if (explicitSecrets == null || explicitSecrets.length == 0) return text;
        String result = text;
        for (String secret : explicitSecrets) {
            if (secret == null || secret.length() < 4) continue;
            String normalized = normalizeText(secret);
            if (normalized.length() >= 4 && result.contains(normalized)) {
                result = result.replace(normalized, REDACTED);
            }
            if (!secret.equals(normalized) && result.contains(secret)) {
                result = result.replace(secret, REDACTED);
            }
        }
        return result;
    }

    private static String redactPemBlocks(String text) {
        String result = text;
        if (result.contains(PEM_BEGIN) && result.contains(PEM_END)) {
            result = redactCompletePemBlocks(result);
        }
        if (result.contains(PEM_BEGIN)) {
            result = redactUnclosedPem(result);
        }
        if (result.contains(PEM_END)) {
            result = redactOrphanPemEnd(result);
        }
        return result;
    }

    private static String redactCompletePemBlocks(String text) {
        int len = text.length();
        StringBuilder out = null;
        int copied = 0;
        int pos = 0;
        while (pos < len) {
            int beginIdx = text.indexOf(PEM_BEGIN, pos);
            if (beginIdx < 0) break;
            int beginEnd = matchPemMarkerEnd(text, beginIdx + PEM_BEGIN.length());
            if (beginEnd < 0) {
                pos = beginIdx + PEM_BEGIN.length();
                continue;
            }
            int endEnd = findNextPemEnd(text, beginEnd);
            if (endEnd < 0) break;
            if (out == null) out = new StringBuilder(len);
            out.append(text, copied, beginIdx).append(REDACTED);
            copied = endEnd;
            pos = endEnd;
        }
        if (out == null) return text;
        out.append(text, copied, len);
        return out.toString();
    }

    private static int findNextPemEnd(String text, int start) {
        int search = start;
        int len = text.length();
        while (search < len) {
            int endIdx = text.indexOf(PEM_END, search);
            if (endIdx < 0) return -1;
            int endEnd = matchPemMarkerEnd(text, endIdx + PEM_END.length());
            if (endEnd > 0) return endEnd;
            search = endIdx + PEM_END.length();
        }
        return -1;
    }

    private static int matchPemMarkerEnd(String text, int labelStart) {
        int maxSearch = Math.min(text.length(), labelStart + MAX_PEM_LABEL_CHARS);
        int dashIdx = text.indexOf(PEM_DASHES, labelStart);
        if (dashIdx <= labelStart || dashIdx > maxSearch) return -1;
        for (int i = labelStart; i < dashIdx; i++) {
            char c = text.charAt(i);
            boolean valid = (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == ' ' || c == '-';
            if (!valid) return -1;
        }
        return dashIdx + PEM_DASHES.length();
    }

    private static String redactUnclosedPem(String text) {
        String[] lines = text.split("\n", -1);
        StringBuilder out = new StringBuilder(text.length());
        boolean inPem = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int beginIdx = line.indexOf(PEM_BEGIN);
            if (beginIdx >= 0) {
                if (out.length() > 0) out.append('\n');
                out.append(line, 0, beginIdx).append(REDACTED);
                inPem = true;
                continue;
            }
            if (inPem) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || isPemHeaderLine(trimmed) || isPemBodyLine(trimmed)) {
                    continue;
                }
                inPem = false;
            }
            if (out.length() > 0) out.append('\n');
            out.append(line);
        }
        return out.toString();
    }

    private static String redactOrphanPemEnd(String text) {
        String[] lines = text.split("\n", -1);
        boolean[] drop = new boolean[lines.length];
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].contains(PEM_END)) continue;
            lines[i] = redactPemEndInLine(lines[i]);
            for (int j = i - 1; j >= 0 && !drop[j]; j--) {
                String trimmed = lines[j].trim();
                if (trimmed.isEmpty() || isPemHeaderLine(trimmed) || isPemBodyLine(trimmed)) {
                    drop[j] = true;
                } else {
                    break;
                }
            }
        }
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < lines.length; i++) {
            if (drop[i]) continue;
            if (out.length() > 0) out.append('\n');
            out.append(lines[i]);
        }
        return out.toString();
    }

    private static String redactPemEndInLine(String line) {
        int len = line.length();
        StringBuilder out = null;
        int copied = 0;
        int pos = 0;
        while (pos < len) {
            int endIdx = line.indexOf(PEM_END, pos);
            if (endIdx < 0) break;
            int endEnd = matchPemMarkerEnd(line, endIdx + PEM_END.length());
            if (endEnd < 0) {
                pos = endIdx + PEM_END.length();
                continue;
            }
            int replaceStart = endIdx;
            int wsStart = endIdx;
            while (wsStart > copied && isHorizontalSpace(line.charAt(wsStart - 1))) wsStart--;
            if (wsStart < endIdx) {
                int bodyEnd = wsStart;
                int eq = 0;
                while (bodyEnd > copied && eq < 2 && line.charAt(bodyEnd - 1) == '=') {
                    bodyEnd--;
                    eq++;
                }
                int bodyStart = bodyEnd;
                while (bodyStart > copied && isPemBodyChar(line.charAt(bodyStart - 1))) bodyStart--;
                if (bodyEnd - bodyStart >= 8) {
                    replaceStart = bodyStart;
                }
            }
            if (out == null) out = new StringBuilder(len);
            out.append(line, copied, replaceStart).append(REDACTED);
            copied = endEnd;
            pos = endEnd;
        }
        if (out == null) return line;
        out.append(line, copied, len);
        return out.toString();
    }

    private static boolean isPemHeaderLine(String trimmed) {
        int colon = trimmed.indexOf(':');
        if (colon <= 0) return false;
        for (int i = 0; i < colon; i++) {
            char c = trimmed.charAt(i);
            if (!isAsciiAlnum(c) && c != '-') return false;
        }
        return true;
    }

    private static boolean isPemBodyLine(String trimmed) {
        int end = trimmed.length();
        if (end == 0) return false;
        if (trimmed.charAt(end - 1) == '…') end--;
        int eq = 0;
        while (end > 0 && eq < 2 && trimmed.charAt(end - 1) == '=') {
            end--;
            eq++;
        }
        if (end == 0) return false;
        for (int i = 0; i < end; i++) {
            if (!isPemBodyChar(trimmed.charAt(i))) return false;
        }
        return true;
    }

    private static String redactUrlCredentials(String text) {
        int len = text.length();
        StringBuilder out = null;
        int copied = 0;
        int pos = 0;
        while (pos < len) {
            int idx = text.indexOf("://", pos);
            if (idx < 0) break;
            int schemeStart = idx;
            while (schemeStart > copied && isUrlSchemeChar(text.charAt(schemeStart - 1))) {
                schemeStart--;
            }
            int authorityStart = idx + 3;
            if (schemeStart < idx && isAsciiLetter(text.charAt(schemeStart))) {
                int scan = authorityStart;
                int firstColon = -1;
                while (scan < len) {
                    char c = text.charAt(scan);
                    if (isWhitespace(c) || c == '/' || c == '@') break;
                    if (c == ':' && firstColon < 0) firstColon = scan;
                    scan++;
                }
                if (scan < len && text.charAt(scan) == '@'
                        && firstColon > authorityStart && firstColon + 1 < scan) {
                    if (out == null) out = new StringBuilder(len);
                    out.append(text, copied, authorityStart).append(REDACTED);
                    copied = scan;
                }
                pos = Math.max(scan, authorityStart);
            } else {
                pos = authorityStart;
            }
        }
        if (out == null) return text;
        out.append(text, copied, len);
        return out.toString();
    }

    private static String redactSshPublicKeys(String text) {
        int len = text.length();
        StringBuilder out = null;
        int copied = 0;
        int i = 0;
        while (i < len) {
            if (!isAsciiLetter(text.charAt(i)) || (i > 0 && isWordChar(text.charAt(i - 1)))) {
                i++;
                continue;
            }
            int wordEnd = i;
            while (wordEnd < len && (isAsciiAlnum(text.charAt(wordEnd)) || text.charAt(wordEnd) == '-')) {
                wordEnd++;
            }
            if (isSshKeyType(text, i, wordEnd)) {
                int keyStart = skipWhitespace(text, wordEnd);
                if (keyStart > wordEnd && keyStart < len) {
                    int keyEnd = keyStart;
                    while (keyEnd < len && isBase64CharOrPad(text.charAt(keyEnd))) keyEnd++;
                    if (keyEnd - keyStart >= 16) {
                        int totalEnd = keyEnd;
                        int commentStart = skipHorizontalSpace(text, keyEnd);
                        if (commentStart > keyEnd && commentStart < len && !isWhitespace(text.charAt(commentStart))) {
                            int commentEnd = commentStart;
                            while (commentEnd < len && !isWhitespace(text.charAt(commentEnd))) commentEnd++;
                            totalEnd = commentEnd;
                        }
                        if (out == null) out = new StringBuilder(len);
                        out.append(text, copied, i).append(REDACTED);
                        copied = totalEnd;
                        i = totalEnd;
                        continue;
                    }
                }
            }
            i = wordEnd;
        }
        if (out == null) return text;
        out.append(text, copied, len);
        return out.toString();
    }

    private static boolean isSshKeyType(String text, int start, int end) {
        int length = end - start;
        if (length == 7 && regionEqualsIgnoreCase(text, start, "ssh-rsa")) return true;
        if (length == 7 && regionEqualsIgnoreCase(text, start, "ssh-dss")) return true;
        if (length == 11 && regionEqualsIgnoreCase(text, start, "ssh-ed25519")) return true;
        return length > 11 && regionEqualsIgnoreCase(text, start, "ecdsa-sha2-");
    }

    private static String redactKeyValueAndHeaders(String text) {
        int len = text.length();
        StringBuilder out = null;
        int copied = 0;
        int i = 0;
        while (i < len) {
            char c = text.charAt(i);
            if (c != ':' && c != '=' && c != '：') {
                i++;
                continue;
            }
            int kind = classifyPrecedingKey(text, i, copied);
            if (kind == KEY_NONE) {
                i++;
                continue;
            }
            if (kind == KEY_AUTH_HEADER) {
                int valStart = skipHorizontalSpace(text, i + 1);
                if (valStart < len && text.charAt(valStart) == '\n') {
                    int nextLineStart = skipHorizontalSpace(text, valStart + 1);
                    if (nextLineStart < len && text.charAt(nextLineStart) != '\n') {
                        valStart = nextLineStart;
                    }
                }
                if (valStart >= len || text.charAt(valStart) == '\n') {
                    i++;
                    continue;
                }
                if (text.startsWith(REDACTED, valStart)) {
                    i = valStart + REDACTED.length();
                    continue;
                }
                int valEnd = valStart;
                while (valEnd < len && text.charAt(valEnd) != '\n') valEnd++;
                String lineValue = text.substring(valStart, valEnd).trim();
                if (("bearer".equalsIgnoreCase(lineValue) || "basic".equalsIgnoreCase(lineValue))
                        && valEnd < len && text.charAt(valEnd) == '\n') {
                    int contStart = skipHorizontalSpace(text, valEnd + 1);
                    if (contStart < len && text.charAt(contStart) != '\n') {
                        int contEnd = contStart;
                        while (contEnd < len && text.charAt(contEnd) != '\n') contEnd++;
                        valEnd = contEnd;
                    }
                }
                if (out == null) out = new StringBuilder(len);
                out.append(text, copied, valStart).append(REDACTED);
                copied = valEnd;
                i = valEnd;
                continue;
            }
            if (kind == KEY_GENERIC_CODE) {
                int valStart = skipWhitespace(text, i + 1);
                if (valStart >= len) {
                    i++;
                    continue;
                }
                int digitStart = valStart;
                char quote = 0;
                char first = text.charAt(valStart);
                if (first == '"' || first == '\'') {
                    quote = first;
                    digitStart = valStart + 1;
                }
                if (hasExactSixDigits(text, digitStart)) {
                    int digitEnd = digitStart + 6;
                    if (out == null) out = new StringBuilder(len);
                    out.append(text, copied, digitStart).append(REDACTED);
                    copied = digitEnd;
                    i = (quote != 0 && digitEnd < len && text.charAt(digitEnd) == quote)
                            ? digitEnd + 1
                            : digitEnd;
                    continue;
                }
                i++;
                continue;
            }
            boolean chinese = (kind == KEY_SENSITIVE_CN);
            int valStart = skipWhitespace(text, i + 1);
            if (valStart >= len) {
                i++;
                continue;
            }
            if (text.startsWith(REDACTED, valStart)) {
                i = valStart + REDACTED.length();
                continue;
            }
            char first = text.charAt(valStart);
            if (first == '"' || first == '\'') {
                int valEnd = scanQuotedEnd(text, valStart, first);
                if (out == null) out = new StringBuilder(len);
                out.append(text, copied, valStart).append(first).append(REDACTED).append(first);
                copied = valEnd;
                i = valEnd;
                continue;
            }
            if (first == '\\' && valStart + 1 < len) {
                char escapedQuote = text.charAt(valStart + 1);
                if (escapedQuote == '"' || escapedQuote == '\'') {
                    int valEnd = scanEscapedQuotedEnd(text, valStart, escapedQuote);
                    if (out == null) out = new StringBuilder(len);
                    out.append(text, copied, valStart).append('\\').append(escapedQuote)
                            .append(REDACTED).append('\\').append(escapedQuote);
                    copied = valEnd;
                    i = valEnd;
                    continue;
                }
            }
            if (!isKvValueDelimiter(first, chinese)) {
                int valEnd = scanUnquotedValueEnd(text, valStart, chinese);
                if (out == null) out = new StringBuilder(len);
                out.append(text, copied, valStart).append(REDACTED);
                copied = valEnd;
                i = valEnd;
                continue;
            }
            i++;
        }
        if (out == null) return text;
        out.append(text, copied, len);
        return out.toString();
    }

    private static int classifyPrecedingKey(String text, int sepIdx, int floor) {
        int keyEnd = sepIdx;
        while (keyEnd > floor && isHorizontalSpace(text.charAt(keyEnd - 1))) keyEnd--;
        if (keyEnd <= floor) return KEY_NONE;

        int minPos = Math.max(floor, keyEnd - MAX_KEY_LOOKBACK_CHARS);
        if (endsWithChineseKey(text, keyEnd, minPos)) {
            return KEY_SENSITIVE_CN;
        }

        char lastChar = text.charAt(keyEnd - 1);
        if (lastChar == '"' || lastChar == '\'') {
            int openQuote = -1;
            for (int j = keyEnd - 2; j >= minPos; j--) {
                char ch = text.charAt(j);
                if (ch == '\n') break;
                if (ch == lastChar) {
                    openQuote = j;
                    break;
                }
            }
            if (openQuote < 0 || openQuote + 1 >= keyEnd - 1) return KEY_NONE;
            if (openQuote > 0 && isWordChar(text.charAt(openQuote - 1))) return KEY_NONE;
            int innerEnd = keyEnd - 1;
            if (innerEnd - 1 > openQuote && text.charAt(innerEnd - 1) == '\\') {
                innerEnd--;
            }
            String inner = text.substring(openQuote + 1, innerEnd).trim();
            if (endsWithChineseKey(inner, inner.length(), 0)) return KEY_SENSITIVE_CN;
            return classifyEnglishKeyPhrase(inner);
        }

        int wordStart = keyEnd;
        while (wordStart > minPos && isKeyTokenChar(text.charAt(wordStart - 1))) wordStart--;
        if (wordStart == keyEnd) return KEY_NONE;
        String lastWord = text.substring(wordStart, keyEnd);
        String prevWord = null;
        if (wordStart > minPos + 1 && text.charAt(wordStart - 1) == ' ') {
            int prevEnd = wordStart - 1;
            int prevStart = prevEnd;
            while (prevStart > minPos && isAsciiAlnum(text.charAt(prevStart - 1))) prevStart--;
            if (prevStart < prevEnd && (prevStart == 0 || !isWordChar(text.charAt(prevStart - 1)))) {
                prevWord = text.substring(prevStart, prevEnd);
            }
        }
        return classifyEnglishKeyWords(prevWord, lastWord);
    }

    private static int classifyEnglishKeyPhrase(String phrase) {
        if (phrase.isEmpty()) return KEY_NONE;
        int lastSpace = phrase.lastIndexOf(' ');
        if (lastSpace < 0) {
            return classifyEnglishKeyWords(null, phrase);
        }
        String lastWord = phrase.substring(lastSpace + 1);
        String before = phrase.substring(0, lastSpace).trim();
        int prevSpace = before.lastIndexOf(' ');
        String prevWord = prevSpace < 0 ? before : before.substring(prevSpace + 1);
        return classifyEnglishKeyWords(prevWord, lastWord);
    }

    private static int classifyEnglishKeyWords(String prevWord, String rawLastWord) {
        String last = toAsciiLower(stripLeadingHyphens(rawLastWord));
        if (last.isEmpty()) return KEY_NONE;
        if (isAuthHeaderName(last)) return KEY_AUTH_HEADER;
        String prev = prevWord == null ? null : toAsciiLower(prevWord);
        if (isSensitiveEnglishKey(prev, last)) return KEY_SENSITIVE_EN;
        if ("code".equals(last) && (prev == null || !inArray(SAFE_CODE_QUALIFIERS, prev))) {
            return KEY_GENERIC_CODE;
        }
        return KEY_NONE;
    }

    private static boolean isAuthHeaderName(String lower) {
        return "authorization".equals(lower)
                || "proxy-authorization".equals(lower)
                || "cookie".equals(lower)
                || "set-cookie".equals(lower);
    }

    private static boolean isSensitiveEnglishKey(String prevLower, String lastLower) {
        if (lastLower.isEmpty()) return false;
        int sepIdx = lastIndexOfKeySep(lastLower);
        if (sepIdx >= 0) {
            String tail = lastLower.substring(sepIdx + 1);
            if (tail.isEmpty()) return false;
            if (inArray(CORE_SENSITIVE_WORDS, tail) || "key".equals(tail)) return true;
            String beforeSep = lastLower.substring(0, sepIdx);
            int prevSep = lastIndexOfKeySep(beforeSep);
            String segBefore = prevSep >= 0 ? beforeSep.substring(prevSep + 1) : beforeSep;
            if ("code".equals(tail)) return inArray(CODE_QUALIFIERS, segBefore);
            if ("id".equals(tail)) return "session".equals(segBefore);
            return false;
        }

        if (inArray(CORE_SENSITIVE_WORDS, lastLower) || "key".equals(lastLower) || "sessionid".equals(lastLower)) {
            return true;
        }
        if ("code".equals(lastLower)) {
            return prevLower != null && inArray(CODE_QUALIFIERS, prevLower);
        }
        if ("id".equals(lastLower)) {
            return "session".equals(prevLower);
        }
        if (lastLower.endsWith("key")) {
            String prefix = lastLower.substring(0, lastLower.length() - 3);
            if (inArray(KEY_QUALIFIERS, prefix)) return true;
        }
        if (lastLower.endsWith("code")) {
            String prefix = lastLower.substring(0, lastLower.length() - 4);
            if (inArray(CODE_QUALIFIERS, prefix)) return true;
        }
        for (String core : CORE_SENSITIVE_WORDS) {
            if (lastLower.length() > core.length() && lastLower.endsWith(core)) {
                String prefix = lastLower.substring(0, lastLower.length() - core.length());
                if (inArray(SPACE_QUALIFIERS, prefix)) return true;
            }
        }
        return false;
    }

    private static boolean isLabeledSpaceSecretWord(String lower) {
        if ("passcode".equals(lower) || "pin".equals(lower) || "otp".equals(lower)) return true;
        int sepIdx = lastIndexOfKeySep(lower);
        if (sepIdx >= 0) {
            String tail = lower.substring(sepIdx + 1);
            if (!"code".equals(tail)) return false;
            String beforeSep = lower.substring(0, sepIdx);
            int prevSep = lastIndexOfKeySep(beforeSep);
            String segBefore = prevSep >= 0 ? beforeSep.substring(prevSep + 1) : beforeSep;
            return inArray(CODE_QUALIFIERS, segBefore);
        }
        if (lower.endsWith("code")) {
            String prefix = lower.substring(0, lower.length() - 4);
            return inArray(CODE_QUALIFIERS, prefix);
        }
        return false;
    }

    private static boolean endsWithChineseKey(String text, int end, int minPos) {
        int effectiveEnd = end;
        if (effectiveEnd > minPos) {
            char close = text.charAt(effectiveEnd - 1);
            if (close == '"' || close == '\'' || close == '”' || close == '」') {
                effectiveEnd--;
            }
        }
        for (String key : CHINESE_SENSITIVE_KEYS) {
            int start = effectiveEnd - key.length();
            if (start >= minPos && text.regionMatches(start, key, 0, key.length())) {
                return true;
            }
        }
        return false;
    }

    private static String redactSpaceLabeledSecrets(String text) {
        int len = text.length();
        StringBuilder out = null;
        int copied = 0;
        int i = 0;
        String prevWordLower = null;
        int prevWordLine = 0;
        int currentLine = 0;

        while (i < len) {
            char c = text.charAt(i);
            if (c == '\n') {
                currentLine++;
                i++;
                continue;
            }

            // CLI flags: --token value, --password "value", --api-key\nvalue
            if (c == '-' && i + 2 < len && text.charAt(i + 1) == '-'
                    && (i == 0 || isFlagBoundary(text.charAt(i - 1)))) {
                int flagEnd = i + 2;
                while (flagEnd < len && (isAsciiAlnum(text.charAt(flagEnd)) || text.charAt(flagEnd) == '-')) {
                    flagEnd++;
                }
                if (flagEnd > i + 2 && flagEnd < len && isWhitespace(text.charAt(flagEnd))) {
                    String flagName = toAsciiLower(text.substring(i + 2, flagEnd));
                    if (isSensitiveEnglishKey(null, flagName)) {
                        int valStart = skipWhitespace(text, flagEnd);
                        if (valStart < len) {
                            if (text.startsWith(REDACTED, valStart)) {
                                currentLine += countNewlines(text, i, valStart + REDACTED.length());
                                i = valStart + REDACTED.length();
                                prevWordLower = null;
                                continue;
                            }
                            char first = text.charAt(valStart);
                            if (first == '"' || first == '\'') {
                                int valEnd = scanQuotedEnd(text, valStart, first);
                                if (out == null) out = new StringBuilder(len);
                                out.append(text, copied, valStart).append(first).append(REDACTED).append(first);
                                currentLine += countNewlines(text, i, valEnd);
                                copied = valEnd;
                                i = valEnd;
                                prevWordLower = null;
                                continue;
                            } else if (!isKvValueDelimiter(first, false)) {
                                int valEnd = scanUnquotedValueEnd(text, valStart, false);
                                if (out == null) out = new StringBuilder(len);
                                out.append(text, copied, valStart).append(REDACTED);
                                currentLine += countNewlines(text, i, valEnd);
                                copied = valEnd;
                                i = valEnd;
                                prevWordLower = null;
                                continue;
                            }
                        }
                    }
                }
                i = flagEnd;
                prevWordLower = null;
                continue;
            }

            // Chinese space-separated labels: 配对码 445566, 密码 "line1\nline2", 密钥\nabc123
            if (c >= 0x4E00) {
                int labelLen = matchChineseKeyPrefix(text, i);
                if (labelLen > 0) {
                    int labelEnd = i + labelLen;
                    int valStart = skipWhitespace(text, labelEnd);
                    if (valStart > labelEnd && valStart < len) {
                        if (text.startsWith(REDACTED, valStart)) {
                            currentLine += countNewlines(text, i, valStart + REDACTED.length());
                            i = valStart + REDACTED.length();
                            prevWordLower = null;
                            continue;
                        }
                        char first = text.charAt(valStart);
                        if (first == '"' || first == '\'') {
                            int valEnd = scanQuotedEnd(text, valStart, first);
                            if (out == null) out = new StringBuilder(len);
                            out.append(text, copied, valStart).append(first).append(REDACTED).append(first);
                            currentLine += countNewlines(text, i, valEnd);
                            copied = valEnd;
                            i = valEnd;
                            prevWordLower = null;
                            continue;
                        }
                        int valEnd = valStart;
                        while (valEnd < len && isBearerTokenChar(text.charAt(valEnd))) valEnd++;
                        if (valEnd - valStart >= 4) {
                            if (out == null) out = new StringBuilder(len);
                            out.append(text, copied, valStart).append(REDACTED);
                            currentLine += countNewlines(text, i, valEnd);
                            copied = valEnd;
                            i = valEnd;
                            prevWordLower = null;
                            continue;
                        }
                    }
                    i = labelEnd;
                    prevWordLower = null;
                    continue;
                }
                i++;
                prevWordLower = null;
                continue;
            }

            // English space-separated keywords: Bearer, Basic, pairing code, passcode, pin, otp, code <6-digits>
            if (isAsciiLetter(c) && (i == 0 || !isWordChar(text.charAt(i - 1)))) {
                int wordEnd = i;
                while (wordEnd < len && isKeyTokenChar(text.charAt(wordEnd))) wordEnd++;
                String wordLower = toAsciiLower(text.substring(i, wordEnd));

                if ("bearer".equals(wordLower)) {
                    int valStart = skipWhitespace(text, wordEnd);
                    if (valStart > wordEnd && valStart < len) {
                        if (text.startsWith(REDACTED, valStart)) {
                            currentLine += countNewlines(text, i, valStart + REDACTED.length());
                            i = valStart + REDACTED.length();
                            prevWordLower = null;
                            continue;
                        }
                        char first = text.charAt(valStart);
                        if (first == '"' || first == '\'') {
                            int valEnd = scanQuotedEnd(text, valStart, first);
                            if (out == null) out = new StringBuilder(len);
                            out.append(text, copied, valStart).append(first).append(REDACTED).append(first);
                            currentLine += countNewlines(text, i, valEnd);
                            copied = valEnd;
                            i = valEnd;
                            prevWordLower = null;
                            continue;
                        }
                        int valEnd = valStart;
                        while (valEnd < len && isBearerTokenChar(text.charAt(valEnd))) valEnd++;
                        if (valEnd - valStart >= 6) {
                            if (out == null) out = new StringBuilder(len);
                            out.append(text, copied, valStart).append(REDACTED);
                            currentLine += countNewlines(text, i, valEnd);
                            copied = valEnd;
                            i = valEnd;
                            prevWordLower = null;
                            continue;
                        }
                    }
                } else if ("basic".equals(wordLower)) {
                    int valStart = skipWhitespace(text, wordEnd);
                    if (valStart > wordEnd && valStart < len && !text.startsWith(REDACTED, valStart)) {
                        int valEnd = valStart;
                        while (valEnd < len && isBase64CharOrPad(text.charAt(valEnd))) valEnd++;
                        if (valEnd - valStart >= 8
                                && (valEnd == len || !isWordChar(text.charAt(valEnd)))
                                && looksLikeBasicCredential(text, valStart, valEnd)) {
                            if (out == null) out = new StringBuilder(len);
                            out.append(text, copied, valStart).append(REDACTED);
                            currentLine += countNewlines(text, i, valEnd);
                            copied = valEnd;
                            i = valEnd;
                            prevWordLower = null;
                            continue;
                        }
                    }
                } else {
                    int labelEnd = -1;
                    boolean genericCode = false;
                    if (inArray(CODE_QUALIFIERS, wordLower)) {
                        int nextStart = skipHorizontalSpace(text, wordEnd);
                        if (nextStart > wordEnd && nextStart + 4 <= len
                                && regionEqualsIgnoreCase(text, nextStart, "code")
                                && (nextStart + 4 == len || !isWordChar(text.charAt(nextStart + 4)))) {
                            labelEnd = nextStart + 4;
                        }
                    }
                    if (labelEnd < 0 && isLabeledSpaceSecretWord(wordLower)) {
                        labelEnd = wordEnd;
                    } else if (labelEnd < 0 && "code".equals(wordLower)) {
                        boolean safePrev = prevWordLower != null && prevWordLine == currentLine
                                && inArray(SAFE_CODE_QUALIFIERS, prevWordLower);
                        if (!safePrev) {
                            labelEnd = wordEnd;
                            genericCode = true;
                        }
                    }

                    if (labelEnd > 0) {
                        int valStart = skipWhitespace(text, labelEnd);
                        if (valStart > labelEnd && valStart < len) {
                            if (text.startsWith(REDACTED, valStart)) {
                                currentLine += countNewlines(text, i, valStart + REDACTED.length());
                                i = valStart + REDACTED.length();
                                prevWordLower = null;
                                continue;
                            }
                            char first = text.charAt(valStart);
                            if (genericCode) {
                                int digitStart = (first == '"' || first == '\'') ? valStart + 1 : valStart;
                                if (hasExactSixDigits(text, digitStart)) {
                                    int digitEnd = digitStart + 6;
                                    if (out == null) out = new StringBuilder(len);
                                    out.append(text, copied, digitStart).append(REDACTED);
                                    int nextPos = ((first == '"' || first == '\'') && digitEnd < len
                                            && text.charAt(digitEnd) == first) ? digitEnd + 1 : digitEnd;
                                    currentLine += countNewlines(text, i, nextPos);
                                    copied = digitEnd;
                                    i = nextPos;
                                    prevWordLower = null;
                                    continue;
                                }
                            } else if (first == '"' || first == '\'') {
                                int valEnd = scanQuotedEnd(text, valStart, first);
                                if (out == null) out = new StringBuilder(len);
                                out.append(text, copied, valStart).append(first).append(REDACTED).append(first);
                                currentLine += countNewlines(text, i, valEnd);
                                copied = valEnd;
                                i = valEnd;
                                prevWordLower = null;
                                continue;
                            } else if (isAsciiDigit(first)) {
                                int digitEnd = valStart;
                                while (digitEnd < len && isAsciiDigit(text.charAt(digitEnd))) digitEnd++;
                                int digits = digitEnd - valStart;
                                if (digits >= 4 && digits <= 10
                                        && (digitEnd == len || !isWordChar(text.charAt(digitEnd)))) {
                                    if (out == null) out = new StringBuilder(len);
                                    out.append(text, copied, valStart).append(REDACTED);
                                    currentLine += countNewlines(text, i, digitEnd);
                                    copied = digitEnd;
                                    i = digitEnd;
                                    prevWordLower = null;
                                    continue;
                                }
                            }
                        }
                    }
                }

                prevWordLower = wordLower;
                prevWordLine = currentLine;
                i = wordEnd;
                continue;
            }

            if (!isHorizontalSpace(c)) {
                prevWordLower = null;
            }
            i++;
        }

        if (out == null) return text;
        out.append(text, copied, len);
        return out.toString();
    }

    private static int matchChineseKeyPrefix(String text, int start) {
        for (String key : CHINESE_SENSITIVE_KEYS) {
            if (text.regionMatches(start, key, 0, key.length())) {
                return key.length();
            }
        }
        return 0;
    }

    private static boolean looksLikeBasicCredential(String text, int start, int end) {
        boolean hasUpper = false;
        boolean hasLower = false;
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if ((c >= '0' && c <= '9') || c == '+' || c == '/' || c == '=') return true;
            if (c >= 'A' && c <= 'Z') hasUpper = true;
            else if (c >= 'a' && c <= 'z') hasLower = true;
            if (hasUpper && hasLower) return true;
        }
        return false;
    }

    private static String redactPairingAndLoopbackCodes(String text) {
        String result = redactLoopbackPortCodes(text);
        return redactPairingContextCodes(result);
    }

    private static String redactLoopbackPortCodes(String text) {
        int len = text.length();
        StringBuilder out = null;
        int copied = 0;
        int pos = 0;
        while (pos < len) {
            int idx = text.indexOf("127.0.0.1:", pos);
            if (idx < 0) break;
            int portStart = idx + 10;
            int portEnd = portStart;
            while (portEnd < len && portEnd - portStart < 5 && isAsciiDigit(text.charAt(portEnd))) {
                portEnd++;
            }
            if (portEnd > portStart && (portEnd == len || !isAsciiDigit(text.charAt(portEnd)))) {
                int codeStart = skipWhitespace(text, portEnd);
                if (codeStart > portEnd && hasExactSixDigits(text, codeStart)) {
                    int codeEnd = codeStart + 6;
                    if (out == null) out = new StringBuilder(len);
                    out.append(text, copied, codeStart).append(REDACTED);
                    copied = codeEnd;
                    pos = codeEnd;
                    continue;
                }
            }
            pos = portStart;
        }
        if (out == null) return text;
        out.append(text, copied, len);
        return out.toString();
    }

    private static String redactPairingContextCodes(String text) {
        int len = text.length();
        StringBuilder out = null;
        int copied = 0;
        int i = 0;
        while (i < len) {
            int triggerEnd = matchPairingTrigger(text, i);
            if (triggerEnd < 0) {
                i++;
                continue;
            }
            int limit = Math.min(len, triggerEnd + PAIRING_CONTEXT_WINDOW_CHARS);
            int scan = triggerEnd;
            while (scan < limit) {
                if (matchPairingTrigger(text, scan) > 0) break;
                if (isAsciiDigit(text.charAt(scan))) {
                    int digitStart = scan;
                    while (scan < len && isAsciiDigit(text.charAt(scan))) scan++;
                    if (scan - digitStart == 6 && !hasSafeNumericPrefix(text, digitStart)) {
                        if (out == null) out = new StringBuilder(len);
                        out.append(text, copied, digitStart).append(REDACTED);
                        copied = scan;
                    }
                } else {
                    scan++;
                }
            }
            i = Math.max(triggerEnd, copied);
        }
        if (out == null) return text;
        out.append(text, copied, len);
        return out.toString();
    }

    private static int matchPairingTrigger(String text, int pos) {
        int len = text.length();
        if (pos + 2 <= len && text.charAt(pos) == '配' && text.charAt(pos + 1) == '对') {
            return pos + 2;
        }
        if (pos > 0 && isWordChar(text.charAt(pos - 1))) return -1;
        if (pos + 7 <= len && regionEqualsIgnoreCase(text, pos, "pairing")
                && (pos + 7 == len || !isWordChar(text.charAt(pos + 7)))) {
            return pos + 7;
        }
        if (pos + 4 <= len && regionEqualsIgnoreCase(text, pos, "pair")
                && (pos + 4 == len || !isWordChar(text.charAt(pos + 4)))) {
            return pos + 4;
        }
        return -1;
    }

    private static boolean hasSafeNumericPrefix(String text, int digitStart) {
        if (digitStart > 0 && text.charAt(digitStart - 1) == ':') return true;
        return endsWithIgnoreCase(text, digitStart, "uid=")
                || endsWithIgnoreCase(text, digitStart, "gid=")
                || endsWithIgnoreCase(text, digitStart, "pid=")
                || endsWithIgnoreCase(text, digitStart, "user=")
                || endsWithIgnoreCase(text, digitStart, "user ")
                || endsWithIgnoreCase(text, digitStart, "port=")
                || endsWithIgnoreCase(text, digitStart, "port ");
    }

    private static String redactJwtTokens(String text) {
        int len = text.length();
        StringBuilder out = null;
        int copied = 0;
        int pos = 0;
        while (pos < len) {
            int start = text.indexOf("eyJ", pos);
            if (start < 0) break;
            if (start > 0 && isWordChar(text.charAt(start - 1))) {
                pos = start + 3;
                continue;
            }
            int p1End = start + 3;
            while (p1End < len && isBase64UrlChar(text.charAt(p1End))) p1End++;
            if (p1End - (start + 3) >= 4 && p1End < len && text.charAt(p1End) == '.') {
                int p2Start = p1End + 1;
                int p2End = p2Start;
                while (p2End < len && isBase64UrlChar(text.charAt(p2End))) p2End++;
                if (p2End - p2Start >= 4) {
                    int totalEnd = p2End;
                    if (totalEnd < len && text.charAt(totalEnd) == '.') {
                        totalEnd++;
                        while (totalEnd < len && isBase64UrlChar(text.charAt(totalEnd))) totalEnd++;
                    }
                    if (out == null) out = new StringBuilder(len);
                    out.append(text, copied, start).append(REDACTED);
                    copied = totalEnd;
                    pos = totalEnd;
                    continue;
                }
            }
            pos = Math.max(p1End, start + 3);
        }
        if (out == null) return text;
        out.append(text, copied, len);
        return out.toString();
    }

    private static String redactAdbPubKeysAndPaddedBase64(String text) {
        int len = text.length();
        StringBuilder out = null;
        int copied = 0;
        int i = 0;
        while (i < len) {
            if (!isBase64BodyChar(text.charAt(i))) {
                i++;
                continue;
            }
            int start = i;
            while (i < len && isBase64BodyChar(text.charAt(i))) i++;
            int bodyEnd = i;
            int eqStart = bodyEnd;
            while (i < len && text.charAt(i) == '=') i++;
            int end = i;
            int eqCount = end - eqStart;
            int bodyLen = bodyEnd - start;

            boolean isAdbKey = bodyLen >= 20
                    && eqCount <= 2
                    && (start == 0 || !isWordChar(text.charAt(start - 1)))
                    && text.startsWith("QAAA", start);
            boolean isPaddedB64 = !isAdbKey
                    && bodyLen >= 24
                    && eqCount >= 1 && eqCount <= 2
                    && (start == 0 || !isBase64LeftBoundary(text.charAt(start - 1)))
                    && (end == len || !isBase64RightBoundary(text.charAt(end)));

            if (isAdbKey || isPaddedB64) {
                if (out == null) out = new StringBuilder(len);
                out.append(text, copied, start).append(REDACTED);
                copied = end;
            }
        }
        if (out == null) return text;
        out.append(text, copied, len);
        return out.toString();
    }

    private static String redactStructuredSecretTokens(String text) {
        int len = text.length();
        StringBuilder out = null;
        int copied = 0;
        int i = 0;
        while (i < len) {
            if (!isIdentifierTokenChar(text.charAt(i))) {
                i++;
                continue;
            }
            int start = i;
            while (i < len && isIdentifierTokenChar(text.charAt(i))) i++;
            int end = i;
            if (isPrefixedApiKey(text, start, end)
                    || isUuid(text, start, end)
                    || isLongHex(text, start, end)
                    || isAdbPeerService(text, start, end)) {
                if (out == null) out = new StringBuilder(len);
                out.append(text, copied, start).append(REDACTED);
                copied = end;
            }
        }
        if (out == null) return text;
        out.append(text, copied, len);
        return out.toString();
    }

    private static boolean isPrefixedApiKey(String text, int start, int end) {
        int length = end - start;
        if (length < 15) return false;
        if (text.startsWith("sk-", start) && length >= 15) return true;
        if (length >= 20 && (text.startsWith("ghp_", start) || text.startsWith("gho_", start))) {
            return allAlnum(text, start + 4, end);
        }
        if (length >= 27 && text.startsWith("github_pat_", start)) {
            return allAlnumOrUnderscore(text, start + 11, end);
        }
        if (length >= 20 && text.startsWith("AIza", start)) return true;
        if (length == 20 && text.startsWith("AKIA", start)) {
            return allUpperAlnum(text, start + 4, end);
        }
        if (length >= 17 && text.startsWith("xox", start) && text.charAt(start + 4) == '-') {
            char kind = text.charAt(start + 3);
            if (kind == 'b' || kind == 'a' || kind == 'p' || kind == 'r' || kind == 's') {
                return allAlnumOrHyphen(text, start + 5, end);
            }
        }
        return false;
    }

    private static boolean isUuid(String text, int start, int end) {
        if (end - start != 36) return false;
        for (int i = 0; i < 36; i++) {
            char c = text.charAt(start + i);
            if (i == 8 || i == 13 || i == 18 || i == 23) {
                if (c != '-') return false;
            } else if (!isHexDigit(c)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isLongHex(String text, int start, int end) {
        if (end - start < 32) return false;
        for (int i = start; i < end; i++) {
            if (!isHexDigit(text.charAt(i))) return false;
        }
        return true;
    }

    private static boolean isAdbPeerService(String text, int start, int end) {
        if (end - start < 13 || !text.startsWith("adb-", start)) return false;
        int secondDash = -1;
        for (int i = start + 4; i < end; i++) {
            char c = text.charAt(i);
            if (c == '-') {
                if (secondDash >= 0) return false;
                secondDash = i;
            } else if (!isAsciiAlnum(c)) {
                return false;
            }
        }
        return secondDash >= start + 8 && end - (secondDash + 1) >= 4;
    }

    private static String redactHighEntropyTokens(String text) {
        int len = text.length();
        StringBuilder out = null;
        int copied = 0;
        int i = 0;
        while (i < len) {
            if (!isHighEntropyBodyChar(text.charAt(i))) {
                i++;
                continue;
            }
            int start = i;
            while (i < len && isHighEntropyBodyChar(text.charAt(i))) i++;
            int eq = 0;
            while (i < len && eq < 2 && text.charAt(i) == '=') {
                i++;
                eq++;
            }
            int end = i;
            if (end - start < 32) continue;
            if (start > 0 && isPathOrIdentifierBoundary(text.charAt(start - 1))) continue;
            if (end < len && isPathOrIdentifierBoundary(text.charAt(end))) continue;
            if (looksLikeOpaqueSecret(text, start, end)) {
                if (out == null) out = new StringBuilder(len);
                out.append(text, copied, start).append(REDACTED);
                copied = end;
            }
        }
        if (out == null) return text;
        out.append(text, copied, len);
        return out.toString();
    }

    /**
     * Iteratively scans a quoted string starting at openQuoteIdx (supporting escapes and newlines).
     * If unclosed (e.g. truncated multiline secret), consumes to end of buffer to fail closed.
     */
    private static int scanQuotedEnd(String text, int openQuoteIdx, char quote) {
        int len = text.length();
        int j = openQuoteIdx + 1;
        while (j < len) {
            char c = text.charAt(j);
            if (c == '\\' && j + 1 < len) {
                j += 2;
                continue;
            }
            if (c == quote) {
                return j + 1;
            }
            j++;
        }
        return len;
    }

    private static int scanEscapedQuotedEnd(String text, int openEscapeIdx, char quote) {
        int len = text.length();
        int j = openEscapeIdx + 2;
        while (j < len) {
            char c = text.charAt(j);
            if (c == '\\' && j + 1 < len) {
                char next = text.charAt(j + 1);
                if (next == quote) {
                    return j + 2;
                }
                j += 2;
                continue;
            }
            if (c == quote) {
                return j + 1;
            }
            j++;
        }
        return len;
    }

    private static int scanUnquotedValueEnd(String text, int start, boolean chinese) {
        int len = text.length();
        int j = start;
        while (j < len && !isWhitespace(text.charAt(j)) && !isKvValueDelimiter(text.charAt(j), chinese)) {
            j++;
        }
        return j;
    }

    private static boolean isKvValueDelimiter(char c, boolean chinese) {
        if (c == ',' || c == ';' || c == ')' || c == '}' || c == ']' || c == '&' || c == '"' || c == '\'') {
            return true;
        }
        return chinese && (c == '，' || c == '。' || c == '；' || c == '）');
    }

    private static boolean hasExactSixDigits(String text, int start) {
        int len = text.length();
        if (start + 6 > len) return false;
        if (start > 0 && isAsciiDigit(text.charAt(start - 1))) return false;
        for (int i = 0; i < 6; i++) {
            if (!isAsciiDigit(text.charAt(start + i))) return false;
        }
        return start + 6 == len || !isAsciiDigit(text.charAt(start + 6));
    }

    private static int skipHorizontalSpace(String text, int pos) {
        int len = text.length();
        while (pos < len && isHorizontalSpace(text.charAt(pos))) pos++;
        return pos;
    }

    private static int skipWhitespace(String text, int pos) {
        int len = text.length();
        while (pos < len && isWhitespace(text.charAt(pos))) pos++;
        return pos;
    }

    private static int countNewlines(String text, int start, int end) {
        int count = 0;
        for (int i = start; i < end; i++) {
            if (text.charAt(i) == '\n') count++;
        }
        return count;
    }

    private static boolean isHorizontalSpace(char c) {
        return c == ' ' || c == '\t';
    }

    private static boolean isWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n';
    }

    private static boolean isRawWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isAsciiAlnum(char c) {
        return isAsciiLetter(c) || isAsciiDigit(c);
    }

    private static boolean isWordChar(char c) {
        return isAsciiAlnum(c) || c == '_';
    }

    private static boolean isKeyTokenChar(char c) {
        return isAsciiAlnum(c) || c == '_' || c == '-';
    }

    private static boolean isIdentifierTokenChar(char c) {
        return isAsciiAlnum(c) || c == '_' || c == '-';
    }

    private static boolean isHighEntropyBodyChar(char c) {
        return isAsciiAlnum(c) || c == '+' || c == '_' || c == '-';
    }

    private static boolean isPemBodyChar(char c) {
        return isAsciiAlnum(c) || c == '+' || c == '/' || c == '_' || c == '-';
    }

    private static boolean isBase64BodyChar(char c) {
        return isAsciiAlnum(c) || c == '+' || c == '/';
    }

    private static boolean isBase64CharOrPad(char c) {
        return isBase64BodyChar(c) || c == '=';
    }

    private static boolean isBase64UrlChar(char c) {
        return isAsciiAlnum(c) || c == '_' || c == '-';
    }

    private static boolean isBearerTokenChar(char c) {
        return isAsciiAlnum(c) || c == '.' || c == '_' || c == '~' || c == '+' || c == '/' || c == '=' || c == '-';
    }

    private static boolean isUrlSchemeChar(char c) {
        return isAsciiAlnum(c) || c == '+' || c == '.' || c == '-';
    }

    private static boolean isBase64LeftBoundary(char c) {
        return isAsciiAlnum(c) || c == '_' || c == '/' || c == '.' || c == '-';
    }

    private static boolean isBase64RightBoundary(char c) {
        return isAsciiAlnum(c) || c == '_' || c == '/' || c == '=';
    }

    private static boolean isFlagBoundary(char c) {
        return isWhitespace(c) || c == '(' || c == '[' || c == '{' || c == ',' || c == ';' || c == '"' || c == '\'';
    }

    private static boolean isHexDigit(char c) {
        return isAsciiDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isPathOrIdentifierBoundary(char c) {
        return c == '/' || c == '.' || c == '~';
    }

    private static boolean allAlnum(String text, int start, int end) {
        for (int i = start; i < end; i++) {
            if (!isAsciiAlnum(text.charAt(i))) return false;
        }
        return true;
    }

    private static boolean allAlnumOrUnderscore(String text, int start, int end) {
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (!isAsciiAlnum(c) && c != '_') return false;
        }
        return true;
    }

    private static boolean allAlnumOrHyphen(String text, int start, int end) {
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (!isAsciiAlnum(c) && c != '-') return false;
        }
        return true;
    }

    private static boolean allUpperAlnum(String text, int start, int end) {
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (!isAsciiDigit(c) && !(c >= 'A' && c <= 'Z')) return false;
        }
        return true;
    }

    private static String stripLeadingHyphens(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) == '-') i++;
        return i == 0 ? s : s.substring(i);
    }

    private static int lastIndexOfKeySep(String s) {
        int u = s.lastIndexOf('_');
        int d = s.lastIndexOf('-');
        return Math.max(u, d);
    }

    private static String toAsciiLower(String s) {
        int len = s.length();
        StringBuilder out = null;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                if (out == null) {
                    out = new StringBuilder(len);
                    out.append(s, 0, i);
                }
                out.append((char) (c + 32));
            } else if (out != null) {
                out.append(c);
            }
        }
        return out == null ? s : out.toString();
    }

    private static boolean regionEqualsIgnoreCase(String text, int offset, String target) {
        int tlen = target.length();
        if (offset + tlen > text.length()) return false;
        for (int i = 0; i < tlen; i++) {
            char a = text.charAt(offset + i);
            char b = target.charAt(i);
            if (a >= 'A' && a <= 'Z') a = (char) (a + 32);
            if (b >= 'A' && b <= 'Z') b = (char) (b + 32);
            if (a != b) return false;
        }
        return true;
    }

    private static boolean endsWithIgnoreCase(String text, int end, String suffix) {
        int slen = suffix.length();
        return end >= slen && regionEqualsIgnoreCase(text, end - slen, suffix);
    }

    private static boolean inArray(String[] array, String value) {
        for (String item : array) {
            if (item.equals(value)) return true;
        }
        return false;
    }

    private static boolean looksLikeOpaqueSecret(String text, int start, int end) {
        boolean hasUpper = false;
        boolean hasLower = false;
        boolean hasDigit = false;
        boolean hasSymbol = false;
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (c >= 'A' && c <= 'Z') hasUpper = true;
            else if (c >= 'a' && c <= 'z') hasLower = true;
            else if (c >= '0' && c <= '9') hasDigit = true;
            else hasSymbol = true;
        }
        if (!hasDigit) return false;
        return (hasUpper && hasLower) || ((hasUpper || hasLower) && hasSymbol);
    }

    private static String collapseAllWhitespace(String text) {
        StringBuilder out = new StringBuilder(text.length());
        boolean pendingSpace = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\t' || c == ' ') {
                if (out.length() > 0) pendingSpace = true;
            } else {
                if (pendingSpace) {
                    out.append(' ');
                    pendingSpace = false;
                }
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String cleanMultiline(String text) {
        String[] lines = text.split("\n", -1);
        StringBuilder out = new StringBuilder(text.length());
        for (String line : lines) {
            String cleaned = collapseAllWhitespace(line);
            if (cleaned.isEmpty()) continue;
            if (out.length() > 0) out.append('\n');
            out.append(cleaned);
        }
        return out.toString();
    }

    private static String truncateWithEllipsis(String text, int maxBodyChars, boolean forceEllipsis) {
        if (maxBodyChars <= 0) return forceEllipsis ? "…" : "";
        if (text.length() <= maxBodyChars) {
            if (!forceEllipsis || text.endsWith("…")) return text;
            return text + "…";
        }
        int cut = maxBodyChars;
        if (cut > 0 && Character.isHighSurrogate(text.charAt(cut - 1))) {
            cut--;
        }
        int tokenStart = text.lastIndexOf(REDACTED, cut - 1);
        if (tokenStart >= 0 && tokenStart + REDACTED.length() > cut) {
            cut = tokenStart;
            while (cut > 0 && (text.charAt(cut - 1) == ' ' || text.charAt(cut - 1) == '\n')) {
                cut--;
            }
        }
        return text.substring(0, cut) + "…";
    }

    private static boolean containsIdentity(List<Throwable> list, Throwable target) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == target) return true;
        }
        return false;
    }
}
