package cn.paperfly.workbench;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.TimeZone;

/**
 * Pure-Java parser and decision state machine for recovering cancelled or failed phone IME
 * show requests when an external-display app uses fallback display-0 keyboard routing.
 */
final class PhoneImeRecovery {
    private static final String HOST_PACKAGE = BuildConfig.APPLICATION_ID;
    // A cancelled editor token can still be followed by a system CONTROLS_CHANGED
    // show during the first few frames. Do not take focus while that show settles.
    static final long PROBE_DELAY_MS = 500L;
    static final long HIDE_PROBE_DELAY_MS = 220L;
    static final long FINAL_PROBE_MS = 800L;
    static final long EXPIRES_MS = 1000L;

    // A search click can still be opening a new editor when the first layout arrives.
    // No signal yet is different from a completed SHOW or an explicit dismissal.
    static boolean mayRecheck(Snapshot snapshot, long elapsed, long wall, long now, long wallNow) {
        if (snapshot == null || now < elapsed || now - elapsed >= EXPIRES_MS)
            return false;
        if (snapshot.activeEntries.isEmpty()) {
            if (snapshot.activeHide) return false;
        } else {
            for (Entry e : snapshot.activeEntries) {
                if (e.kind == Kind.HIDE && withinTapWindow(e, elapsed, wall, now, wallNow))
                    return false;
            }
        }
        for (Entry e : snapshot.entries) {
            if (!withinTapWindow(e, elapsed, wall, now, wallNow)) continue;
            if ((e.kind == Kind.SHOW && e.status == Status.SUCCESS)
                    || (e.kind == Kind.HIDE && (e.origin == Origin.CLIENT || e.origin == Origin.IME)))
                return false;
        }
        return true;
    }

    static final int MAX_BYTES = 512 * 1024;
    static final int MAX_LINE_BYTES = 4096;
    private static final long ELAPSED_POST_SLACK_MS = 200L;
    private static final long WALL_POST_SLACK_MS = 500L;

    enum Kind { SHOW, HIDE, OTHER }
    enum Status { CANCEL, FAIL, TIMEOUT, SUCCESS, RUN, OTHER }
    enum Origin { CLIENT, SERVER, IME, OTHER }

    private PhoneImeRecovery() {}

    static boolean supported(int sdk) {
        return sdk >= 34;
    }

    /** Computes remaining wait before probing a pending tap so an earlier probe never fires it early. */
    static long probeRemainingDelayMs(long tapUptimeMs, long nowUptimeMs, long delayMs) {
        long target = tapUptimeMs + Math.max(0L, delayMs);
        return Math.max(0L, target - nowUptimeMs);
    }

    /** Keeps a pending tap's probe schedule from being pushed back by a slower multi-window recheck. */
    static long effectiveProbeDelayMs(long tapUptimeMs, long nowUptimeMs,
                                      long tapDelayMs, long fallbackDelayMs) {
        return Math.min(Math.max(0L, fallbackDelayMs),
                probeRemainingDelayMs(tapUptimeMs, nowUptimeMs, tapDelayMs));
    }

    static final class Entry {
        final int id;
        final Kind kind;
        final Status status;
        final Origin origin;
        final String tagPkg;
        final String reason;
        final int userId;
        final int displayId;
        final long elapsedMs;
        final long wallMs;
        final boolean hostSuccess;

        Entry(int id, Kind kind, Status status, Origin origin, String tagPkg, String reason,
              int userId, int displayId, long elapsedMs, long wallMs, boolean hostSuccess) {
            this.id = id;
            this.kind = kind;
            this.status = status;
            this.origin = origin;
            this.tagPkg = tagPkg;
            this.reason = reason;
            this.userId = userId;
            this.displayId = displayId;
            this.elapsedMs = elapsedMs;
            this.wallMs = wallMs;
            this.hostSuccess = hostSuccess;
        }
    }

    static final class Snapshot {
        final boolean clientMatched;
        final boolean activeShow;
        final boolean activeHide;
        final int maxSeenId;
        final List<Entry> entries;
        final List<Entry> activeEntries;

        Snapshot(boolean clientMatched, boolean activeShow, boolean activeHide,
                 int maxSeenId, List<Entry> entries) {
            this(clientMatched, activeShow, activeHide, maxSeenId, entries, java.util.Collections.emptyList());
        }

        Snapshot(boolean clientMatched, boolean activeShow, boolean activeHide,
                 int maxSeenId, List<Entry> entries, List<Entry> activeEntries) {
            this.clientMatched = clientMatched;
            this.activeShow = activeShow;
            this.activeHide = activeHide;
            this.maxSeenId = maxSeenId;
            this.entries = entries;
            this.activeEntries = activeEntries != null ? activeEntries : java.util.Collections.emptyList();
        }
    }

    /** Per-window monotonic watermark so the same failed show never triggers recovery twice. */
    static final class TrackerState {
        private int lastHandledId = -1;
        private int lastHandledHideId = -1;

        void reset() {
            lastHandledId = -1;
            lastHandledHideId = -1;
        }

        boolean observe(Snapshot snapshot, long tapElapsedMs, long tapWallMs,
                        long nowElapsedMs, long nowWallMs) {
            if (snapshot == null || !snapshot.clientMatched) {
                return false;
            }
            if (snapshot.activeEntries.isEmpty() && (snapshot.activeShow || snapshot.activeHide)) {
                return false;
            }
            if (snapshot.maxSeenId >= 0 && snapshot.maxSeenId < lastHandledId) {
                lastHandledId = -1;
            }
            Entry bestShow = null;
            for (int i = 0; i < snapshot.entries.size(); i++) {
                Entry entry = snapshot.entries.get(i);
                if (entry.hostSuccess) continue;
                if (entry.kind != Kind.SHOW) continue;
                if (entry.status != Status.CANCEL && entry.status != Status.FAIL
                        && entry.status != Status.TIMEOUT) continue;
                if (!isRecoverableShowReason(entry.reason)) continue;
                if (entry.id <= lastHandledId) continue;
                if (!withinTapWindow(entry, tapElapsedMs, tapWallMs, nowElapsedMs, nowWallMs)) continue;
                if (bestShow == null || entry.id > bestShow.id) bestShow = entry;
            }
            if (bestShow == null) return false;

            for (int i = 0; i < snapshot.activeEntries.size(); i++) {
                Entry active = snapshot.activeEntries.get(i);
                if (active.kind == Kind.SHOW
                        && (isAfter(active, bestShow)
                        || withinTapWindow(active, tapElapsedMs, tapWallMs, nowElapsedMs, nowWallMs))) {
                    return false;
                }
                if (active.kind == Kind.HIDE
                        && (isAfter(active, bestShow)
                        || withinTapWindow(active, tapElapsedMs, tapWallMs, nowElapsedMs, nowWallMs))) {
                    lastHandledId = Math.max(lastHandledId, bestShow.id);
                    return false;
                }
            }

            for (int i = 0; i < snapshot.entries.size(); i++) {
                Entry other = snapshot.entries.get(i);
                if (other == bestShow || !isAfter(other, bestShow)) continue;
                if (other.kind == Kind.SHOW && other.status == Status.SUCCESS) {
                    lastHandledId = Math.max(lastHandledId, bestShow.id);
                    return false;
                }
                if (other.kind == Kind.HIDE && (other.origin == Origin.CLIENT || other.origin == Origin.IME)) {
                    lastHandledId = Math.max(lastHandledId, bestShow.id);
                    return false;
                }
            }

            lastHandledId = Math.max(lastHandledId, bestShow.id);
            return true;
        }

        boolean observeHide(Snapshot snapshot, long tapElapsedMs, long tapWallMs,
                            long nowElapsedMs, long nowWallMs) {
            if (snapshot == null || !snapshot.clientMatched) return false;
            if (snapshot.maxSeenId >= 0 && snapshot.maxSeenId < lastHandledHideId) {
                lastHandledHideId = -1;
            }
            Entry bestHide = null;
            bestHide = pickHideCandidate(bestHide, snapshot.activeEntries, true,
                    tapElapsedMs, tapWallMs, nowElapsedMs, nowWallMs);
            bestHide = pickHideCandidate(bestHide, snapshot.entries, false,
                    tapElapsedMs, tapWallMs, nowElapsedMs, nowWallMs);
            if (bestHide == null) return false;

            if (hasShowAfter(snapshot.activeEntries, bestHide) || hasShowAfter(snapshot.entries, bestHide)) {
                lastHandledHideId = Math.max(lastHandledHideId, bestHide.id);
                return false;
            }
            lastHandledHideId = Math.max(lastHandledHideId, bestHide.id);
            return true;
        }

        private Entry pickHideCandidate(Entry best, List<Entry> list, boolean active,
                                        long tapElapsedMs, long tapWallMs,
                                        long nowElapsedMs, long nowWallMs) {
            for (int i = 0; i < list.size(); i++) {
                Entry entry = list.get(i);
                if (entry.hostSuccess || entry.kind != Kind.HIDE) continue;
                if (active) {
                    if (entry.status != Status.RUN) continue;
                } else if (entry.status != Status.CANCEL && entry.status != Status.FAIL
                        && entry.status != Status.TIMEOUT) {
                    continue;
                }
                if (!isRecoverableClientHide(entry)) continue;
                if (entry.id <= lastHandledHideId) continue;
                if (!withinTapWindow(entry, tapElapsedMs, tapWallMs, nowElapsedMs, nowWallMs)) continue;
                if (best == null || entry.id > best.id) best = entry;
            }
            return best;
        }

        private static boolean isRecoverableClientHide(Entry entry) {
            if (entry.origin == Origin.CLIENT) return true;
            return "HIDE_CLOSE_CURRENT_SESSION".equals(entry.reason);
        }

        private static boolean hasShowAfter(List<Entry> list, Entry reference) {
            for (int i = 0; i < list.size(); i++) {
                Entry other = list.get(i);
                if (other == reference || !isAfter(other, reference)) continue;
                if (other.kind == Kind.SHOW) return true;
            }
            return false;
        }
    }

    static boolean isRecoverableShowReason(String reason) {
        if (reason == null || reason.isEmpty()) return false;
        switch (reason) {
            case "SHOW_SOFT_INPUT":
            case "SHOW_SOFT_INPUT_BY_INSETS_API":
            case "SHOW_SOFT_INPUT_LEGACY_DIRECT":
            case "SHOW_SOFT_INPUT_IME_TOGGLE_SOFT_INPUT":
            case "SHOW_AUTO_EDITOR_FORWARD_NAV":
            case "SHOW_STATE_VISIBLE_FORWARD_NAV":
            case "SHOW_STATE_ALWAYS_VISIBLE":
            case "ATTACH_NEW_INPUT":
                return true;
            default:
                return false;
        }
    }

    private static boolean withinTapWindow(Entry entry, long tapElapsedMs, long tapWallMs,
                                           long nowElapsedMs, long nowWallMs) {
        if (entry.elapsedMs >= 0 && tapElapsedMs > 0 && nowElapsedMs >= tapElapsedMs) {
            return entry.elapsedMs >= tapElapsedMs
                    && entry.elapsedMs <= nowElapsedMs + ELAPSED_POST_SLACK_MS;
        }
        if (entry.wallMs >= 0 && tapWallMs > 0 && nowWallMs >= tapWallMs) {
            return entry.wallMs >= tapWallMs
                    && entry.wallMs <= nowWallMs + WALL_POST_SLACK_MS;
        }
        return false;
    }

    private static boolean isAfter(Entry candidate, Entry reference) {
        if (candidate.id > reference.id) return true;
        if (candidate.elapsedMs >= 0 && reference.elapsedMs >= 0
                && candidate.elapsedMs > reference.elapsedMs) return true;
        return candidate.wallMs >= 0 && reference.wallMs >= 0 && candidate.wallMs > reference.wallMs;
    }

    /** Bounded UTF-8 byte-chunk decoder feeding lines into {@link Parser} without whole-dump buffering. */
    static final class StreamDecoder {
        private final Parser parser;
        private final byte[] lineBuf;
        private final int maxBytes;
        private int lineLen;
        private boolean lineOverflow;
        private int totalBytes;
        private boolean exceededMaxBytes;

        StreamDecoder(int targetDisplay, int targetUser, String targetPkg, TimeZone timeZone) {
            this(targetDisplay, targetUser, targetPkg, timeZone, MAX_BYTES, MAX_LINE_BYTES);
        }

        StreamDecoder(int targetDisplay, int targetUser, String targetPkg, TimeZone timeZone,
                      int maxBytes, int maxLineBytes) {
            this.parser = new Parser(targetDisplay, targetUser, targetPkg, timeZone);
            this.maxBytes = Math.max(1, maxBytes);
            this.lineBuf = new byte[Math.max(16, maxLineBytes)];
        }

        /** Feeds a chunk of raw UTF-8 bytes. Returns false if total size exceeds the cap. */
        boolean feed(byte[] chunk, int length) {
            if (exceededMaxBytes) return false;
            if (chunk == null || length <= 0) return true;
            if (length > chunk.length) length = chunk.length;
            if (totalBytes + length > maxBytes) {
                exceededMaxBytes = true;
                return false;
            }
            totalBytes += length;
            for (int i = 0; i < length; i++) {
                byte b = chunk[i];
                if (b == '\n') {
                    emitLine();
                } else if (!lineOverflow) {
                    if (lineLen < lineBuf.length) {
                        lineBuf[lineLen++] = b;
                    } else {
                        lineOverflow = true;
                    }
                }
            }
            return true;
        }

        Snapshot finish() {
            if (exceededMaxBytes || totalBytes <= 0) return null;
            if (lineOverflow) {
                parser.onTruncatedLine();
            } else if (lineLen > 0) {
                emitLine();
            }
            return parser.build();
        }

        private void emitLine() {
            if (lineOverflow) {
                parser.onTruncatedLine();
            } else if (lineLen > 0) {
                int len = lineBuf[lineLen - 1] == '\r' ? lineLen - 1 : lineLen;
                if (len > 0) parser.acceptLine(new String(lineBuf, 0, len, StandardCharsets.UTF_8));
            }
            lineLen = 0;
            lineOverflow = false;
        }
    }

    /** Streaming parser for {@code dumpsys input_method --dump-priority CRITICAL}. */
    static final class Parser {
        private static final int SECTION_NONE = 0;
        private static final int SECTION_TRACKER = 1;
        private static final int SECTION_USER = 2;

        private final int targetDisplay;
        private final int targetUser;
        private final String targetPkg;
        private final GregorianCalendar calendar;
        private final List<Entry> entries = new ArrayList<>();
        private final List<Entry> activeEntries = new ArrayList<>();

        private int section = SECTION_NONE;
        private boolean inActiveEntries;
        private boolean inCompletedEntries;
        private int maxSeenId = -1;
        private boolean activeShow;
        private boolean activeHide;

        // Current UserId=... block state
        private int userCurDisplayId = -1;
        private boolean userCurClientMatches;
        private boolean clientMatched;

        // In-progress tracker entry fields
        private boolean hasEntry;
        private boolean curCorrupted;
        private int curId;
        private Kind curKind;
        private Status curStatus;
        private Origin curOrigin;
        private String curTagPkg;
        private String curReason;
        private int curUserId;
        private int curDisplayId;
        private long curElapsedMs;
        private long curWallMs;

        Parser(int targetDisplay, int targetUser, String targetPkg, TimeZone timeZone) {
            this.targetDisplay = targetDisplay;
            this.targetUser = targetUser;
            this.targetPkg = targetPkg == null ? "" : targetPkg;
            this.calendar = new GregorianCalendar(timeZone != null ? timeZone : TimeZone.getDefault());
            this.calendar.setLenient(false);
        }

        /** Conservatively invalidates any in-progress tracker entry if a line was truncated. */
        void onTruncatedLine() {
            if (section == SECTION_TRACKER && (inActiveEntries || inCompletedEntries)) {
                curCorrupted = true;
            }
        }

        void acceptLine(String line) {
            if (line == null || line.isEmpty() || targetDisplay <= 0 || targetUser < 0 || targetPkg.isEmpty()) {
                return;
            }
            int indent = leadingSpaces(line);
            if (indent >= line.length()) return;
            String trimmed = line.substring(indent);

            if (indent <= 2) {
                flushEntry();
                finishUserSection();
                if ("mImeTrackerService#History:".equals(trimmed)) {
                    section = SECTION_TRACKER;
                    inActiveEntries = false;
                    inCompletedEntries = false;
                    return;
                }
                if (trimmed.startsWith("UserId=")) {
                    section = SECTION_USER;
                    userCurDisplayId = -1;
                    userCurClientMatches = false;
                    return;
                }
                section = SECTION_NONE;
                return;
            }

            if (section == SECTION_TRACKER) {
                parseTrackerLine(trimmed);
            } else if (section == SECTION_USER) {
                parseUserLine(trimmed);
            }
        }

        Snapshot build() {
            flushEntry();
            finishUserSection();
            return new Snapshot(clientMatched, activeShow, activeHide, maxSeenId, entries, activeEntries);
        }

        private void parseTrackerLine(String trimmed) {
            if (trimmed.startsWith("mActiveEntries:") || trimmed.startsWith("mLiveEntries:")) {
                flushEntry();
                inActiveEntries = true;
                inCompletedEntries = false;
                return;
            }
            if (trimmed.startsWith("mCompletedEntries:") || trimmed.startsWith("mEntries:")) {
                flushEntry();
                inActiveEntries = false;
                inCompletedEntries = true;
                return;
            }
            if (!inActiveEntries && !inCompletedEntries) return;
            if (trimmed.charAt(0) == '#') {
                flushEntry();
                parseEntryHeader(trimmed);
                return;
            }
            if (!hasEntry || curCorrupted) return;
            if (trimmed.startsWith("startTime=")) {
                parseStartTime(trimmed);
            } else if (trimmed.startsWith("reason=")) {
                parseReason(trimmed);
            } else if (trimmed.startsWith("userId=")) {
                parseUserAndDisplay(trimmed);
            }
        }

        private void parseEntryHeader(String line) {
            // Example: "#67738 TYPE_SHOW - STATUS_CANCEL - com.tencent.mm:3eabdeba (2ms):"
            int firstSpace = line.indexOf(' ', 1);
            if (firstSpace <= 1) return;
            int id = parseIntRange(line, 1, firstSpace);
            if (id < 0) return;

            int sep1 = line.indexOf(" - ", firstSpace + 1);
            if (sep1 < 0) return;
            String typeToken = line.substring(firstSpace + 1, sep1);

            int sep2 = line.indexOf(" - ", sep1 + 3);
            if (sep2 < 0) return;
            String statusToken = line.substring(sep1 + 3, sep2);

            int tagStart = sep2 + 3;
            int colon = line.indexOf(':', tagStart);
            int spaceAfterTag = line.indexOf(' ', tagStart);
            int tagEnd;
            if (colon >= 0 && (spaceAfterTag < 0 || colon < spaceAfterTag)) {
                tagEnd = colon;
            } else if (spaceAfterTag >= 0) {
                tagEnd = spaceAfterTag;
            } else {
                tagEnd = line.length();
            }
            if (tagEnd <= tagStart) return;

            curId = id;
            curKind = parseKind(typeToken);
            curStatus = parseStatus(statusToken);
            curOrigin = Origin.OTHER;
            curTagPkg = line.substring(tagStart, tagEnd);
            curReason = "";
            curUserId = -1;
            curDisplayId = -1;
            curElapsedMs = -1L;
            curWallMs = -1L;
            curCorrupted = false;
            hasEntry = true;
            if (inCompletedEntries && id > maxSeenId) {
                maxSeenId = id;
            }
        }

        private void parseStartTime(String line) {
            // Example API 37: "startTime=2026-12-30 23:17:41.221 (timestamp=512381891) ORIGIN_CLIENT"
            // Example API 36: "startTime=2026-12-30 23:17:06.085 ORIGIN_SERVER"
            int valueStart = "startTime=".length();
            curWallMs = parseWallTimestamp(line, valueStart);
            int tsIdx = line.indexOf("(timestamp=", valueStart);
            if (tsIdx >= 0) {
                int numStart = tsIdx + "(timestamp=".length();
                int numEnd = line.indexOf(')', numStart);
                if (numEnd > numStart) {
                    curElapsedMs = parseLongRange(line, numStart, numEnd);
                }
            }
            int originIdx = line.lastIndexOf("ORIGIN_");
            if (originIdx >= valueStart) {
                int originEnd = line.indexOf(' ', originIdx);
                String token = originEnd > originIdx ? line.substring(originIdx, originEnd) : line.substring(originIdx);
                curOrigin = parseOrigin(token);
            }
        }

        private void parseReason(String line) {
            int start = "reason=".length();
            int end = line.indexOf(' ', start);
            curReason = end > start ? line.substring(start, end) : line.substring(start);
        }

        private void parseUserAndDisplay(String line) {
            // Example: "userId=0 displayId=407"
            int uStart = "userId=".length();
            int uEnd = line.indexOf(' ', uStart);
            if (uEnd > uStart) {
                curUserId = parseSignedIntRange(line, uStart, uEnd, -1);
                int dIdx = line.indexOf("displayId=", uEnd + 1);
                if (dIdx >= 0) {
                    int dStart = dIdx + "displayId=".length();
                    int dEnd = line.indexOf(' ', dStart);
                    curDisplayId = parseSignedIntRange(line, dStart, dEnd > dStart ? dEnd : line.length(), -1);
                }
            } else {
                curUserId = parseSignedIntRange(line, uStart, line.length(), -1);
            }
        }

        private void flushEntry() {
            if (!hasEntry) {
                curCorrupted = false;
                return;
            }
            boolean corrupted = curCorrupted;
            hasEntry = false;
            curCorrupted = false;
            if (corrupted) return;

            boolean matchesTarget = targetPkg.equals(curTagPkg)
                    && (curDisplayId < 0 || curDisplayId == targetDisplay)
                    && (curUserId < 0 || curUserId == targetUser);
            boolean matchesHostOnPhone = HOST_PACKAGE.equals(curTagPkg)
                    && (curDisplayId < 0 || curDisplayId == 0);
            boolean matchesImeHide = curKind == Kind.HIDE && curOrigin == Origin.IME
                    && (curDisplayId < 0 || curDisplayId == 0 || curDisplayId == targetDisplay)
                    && (curUserId < 0 || curUserId == targetUser || curUserId == 0);

            if (inActiveEntries) {
                if (curKind == Kind.SHOW && (matchesTarget || matchesHostOnPhone)) {
                    activeShow = true;
                    activeEntries.add(new Entry(curId, curKind, curStatus, curOrigin, curTagPkg, curReason,
                            curUserId, curDisplayId, curElapsedMs, curWallMs, matchesHostOnPhone));
                } else if (curKind == Kind.HIDE && ((matchesTarget
                        && (curOrigin == Origin.CLIENT || "HIDE_CLOSE_CURRENT_SESSION".equals(curReason)))
                        || matchesImeHide)) {
                    activeHide = true;
                    activeEntries.add(new Entry(curId, curKind, curStatus, curOrigin, curTagPkg, curReason,
                            curUserId, curDisplayId, curElapsedMs, curWallMs, false));
                }
                return;
            }

            if (inCompletedEntries) {
                if (matchesTarget) {
                    entries.add(new Entry(curId, curKind, curStatus, curOrigin, curTagPkg, curReason,
                            curUserId, curDisplayId, curElapsedMs, curWallMs, false));
                } else if (matchesHostOnPhone && curKind == Kind.SHOW && curStatus == Status.SUCCESS) {
                    entries.add(new Entry(curId, curKind, curStatus, curOrigin, curTagPkg, curReason,
                            curUserId, curDisplayId, curElapsedMs, curWallMs, true));
                } else if (matchesImeHide) {
                    entries.add(new Entry(curId, curKind, curStatus, curOrigin, curTagPkg, curReason,
                            curUserId, curDisplayId, curElapsedMs, curWallMs, false));
                }
            }
        }

        private void parseUserLine(String trimmed) {
            if (trimmed.startsWith("mCurDisplayId=")) {
                userCurDisplayId = parseSignedIntRange(trimmed, "mCurDisplayId=".length(), trimmed.length(), -1);
            } else if (trimmed.startsWith("mCurClient=")) {
                userCurClientMatches = matchesClient(trimmed, targetDisplay, targetUser);
            }
        }

        private void finishUserSection() {
            if (section == SECTION_USER && userCurClientMatches
                    && (userCurDisplayId == 0 || userCurDisplayId == -1)) {
                clientMatched = true;
            }
        }

        private long parseWallTimestamp(String line, int start) {
            // Format: "YYYY-MM-DD HH:MM:SS.SSS" (23 chars)
            if (start + 23 > line.length()) return -1L;
            if (line.charAt(start + 4) != '-' || line.charAt(start + 7) != '-'
                    || line.charAt(start + 10) != ' ' || line.charAt(start + 13) != ':'
                    || line.charAt(start + 16) != ':' || line.charAt(start + 19) != '.') {
                return -1L;
            }
            int year = parseIntRange(line, start, start + 4);
            int month = parseIntRange(line, start + 5, start + 7);
            int day = parseIntRange(line, start + 8, start + 10);
            int hour = parseIntRange(line, start + 11, start + 13);
            int minute = parseIntRange(line, start + 14, start + 16);
            int second = parseIntRange(line, start + 17, start + 19);
            int millis = parseIntRange(line, start + 20, start + 23);
            if (year < 2000 || month < 1 || month > 12 || day < 1 || day > 31
                    || hour > 23 || minute > 59 || second > 59 || millis > 999) {
                return -1L;
            }
            try {
                calendar.clear();
                calendar.set(year, month - 1, day, hour, minute, second);
                calendar.set(Calendar.MILLISECOND, millis);
                return calendar.getTimeInMillis();
            } catch (IllegalArgumentException invalid) {
                return -1L;
            }
        }
    }

    static boolean matchesClient(String line, int display, int user) {
        if (line == null || display <= 0 || user < 0) return false;
        String suffix = " mSelfReportedDisplayId=" + display + "}";
        if (!line.endsWith(suffix)) return false;
        int uidStart = line.indexOf(" mUid=");
        if (uidStart < 0) return false;
        int valueStart = uidStart + 6;
        int valueEnd = line.indexOf(' ', valueStart);
        if (valueEnd <= valueStart) return false;
        int uid = parseIntRange(line, valueStart, valueEnd);
        return uid >= 0 && uid / 100000 == user;
    }

    private static Kind parseKind(String token) {
        if ("TYPE_SHOW".equals(token)) return Kind.SHOW;
        if ("TYPE_HIDE".equals(token)) return Kind.HIDE;
        return Kind.OTHER;
    }

    private static Status parseStatus(String token) {
        switch (token) {
            case "STATUS_CANCEL": return Status.CANCEL;
            case "STATUS_FAIL": return Status.FAIL;
            case "STATUS_TIMEOUT": return Status.TIMEOUT;
            case "STATUS_SUCCESS": return Status.SUCCESS;
            case "STATUS_RUN": return Status.RUN;
            default: return Status.OTHER;
        }
    }

    private static Origin parseOrigin(String token) {
        switch (token) {
            case "ORIGIN_CLIENT": return Origin.CLIENT;
            case "ORIGIN_SERVER": return Origin.SERVER;
            case "ORIGIN_IME": return Origin.IME;
            default: return Origin.OTHER;
        }
    }

    private static int leadingSpaces(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) == ' ') i++;
        return i;
    }

    private static int parseIntRange(String s, int start, int end) {
        if (start >= end || end > s.length()) return -1;
        long value = 0;
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return -1;
            value = value * 10 + (c - '0');
            if (value > Integer.MAX_VALUE) return -1;
        }
        return (int) value;
    }

    private static int parseSignedIntRange(String s, int start, int end, int fallback) {
        if (start >= end || end > s.length()) return fallback;
        boolean negative = s.charAt(start) == '-';
        int pos = negative ? start + 1 : start;
        if (pos >= end) return fallback;
        long value = 0;
        for (int i = pos; i < end; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return fallback;
            value = value * 10 + (c - '0');
            if (value > Integer.MAX_VALUE) return fallback;
        }
        return negative ? (int) -value : (int) value;
    }

    private static long parseLongRange(String s, int start, int end) {
        if (start >= end || end > s.length()) return -1L;
        long value = 0;
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return -1L;
            if (value > (Long.MAX_VALUE - 9L) / 10L) return -1L;
            value = value * 10 + (c - '0');
        }
        return value;
    }
}
