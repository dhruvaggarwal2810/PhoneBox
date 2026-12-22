package com.phonebox.lite;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Persistent, ack-correlated offline mutation outbox and revision tracker.
 * Pure Java (API 17+ and standard JVM compatible) with zero external JSON dependencies.
 *
 * Guarantees:
 * - In-flight mutations stay immutable until a matching server ACK or conflict resolution.
 * - Per-document FIFO serialization so later edits wait on the in-flight predecessor.
 * - Successor edits descending from an in-flight edit automatically rebase onto the ACKed revision.
 * - Newest local tablet drafts and unresolved conflicts survive both conflicts and process restarts.
 */
public final class OutboxStore {

    public interface BackingStorage {
        String load(String key, String defValue);
        void save(String key, String value);
    }

    public static final class MutationRecord {
        public final String mutationId;
        public final String document;
        public final long baseRevision;
        public final String payload;
        public final long createdAt;
        public int attempts;
        public long nextRetryAt;
        public String lastError;
        public final String parentMutationId;

        public MutationRecord(String mutationId, String document, long baseRevision, String payload,
                              long createdAt, int attempts, long nextRetryAt, String lastError) {
            this(mutationId, document, baseRevision, payload, createdAt, attempts, nextRetryAt, lastError, "");
        }

        public MutationRecord(String mutationId, String document, long baseRevision, String payload,
                              long createdAt, int attempts, long nextRetryAt, String lastError,
                              String parentMutationId) {
            this.mutationId = mutationId;
            this.document = document;
            this.baseRevision = baseRevision;
            this.payload = payload != null ? payload : "";
            this.createdAt = createdAt;
            this.attempts = attempts;
            this.nextRetryAt = nextRetryAt;
            this.lastError = lastError != null ? lastError : "";
            this.parentMutationId = parentMutationId != null ? parentMutationId : "";
        }

        public MutationRecord withBaseRevision(long newBaseRevision, String nextParentId) {
            return new MutationRecord(
                mutationId, document, newBaseRevision, payload,
                createdAt, attempts, nextRetryAt, lastError, nextParentId
            );
        }
    }

    public static final class ConflictState {
        public final String document;
        public final String mutationId;
        public final long baseRevision;
        public final long serverRevision;
        public final String tabletPayload;
        public final String serverPayload;

        public ConflictState(String document, String mutationId, long baseRevision, long serverRevision,
                             String tabletPayload, String serverPayload) {
            this.document = document;
            this.mutationId = mutationId;
            this.baseRevision = baseRevision;
            this.serverRevision = serverRevision;
            this.tabletPayload = tabletPayload != null ? tabletPayload : "";
            this.serverPayload = serverPayload != null ? serverPayload : "";
        }
    }

    public static final String DOC_NOTES = "notes";
    public static final String DOC_PRODUCTIVITY = "productivity";
    public static final String DOC_FOCUS = "focus";

    private static final String KEY_OUTBOX = "outbox_records_v1";
    private static final String KEY_CONFLICTS = "outbox_conflicts_v1";
    private static final String KEY_DRAFTS = "outbox_latest_drafts_v1";
    private static final String KEY_REV_PREFIX = "doc_rev_";

    private final BackingStorage storage;
    private final List<MutationRecord> queue = new ArrayList<MutationRecord>();
    private final Map<String, Long> revisions = new LinkedHashMap<String, Long>();
    private final Map<String, ConflictState> conflicts = new LinkedHashMap<String, ConflictState>();
    private final Map<String, String> latestDrafts = new LinkedHashMap<String, String>();
    private final Map<String, String> inFlightByDoc = new LinkedHashMap<String, String>();

    private String lastSavedQueue = null;
    private String lastSavedConflicts = null;
    private String lastSavedDrafts = null;

    public OutboxStore(BackingStorage storage) {
        this.storage = storage;
        loadFromStorage();
    }

    private synchronized void loadFromStorage() {
        queue.clear();
        conflicts.clear();
        latestDrafts.clear();
        inFlightByDoc.clear();

        revisions.put(DOC_NOTES, parseLongSafe(storage.load(KEY_REV_PREFIX + DOC_NOTES, "0"), 0L));
        revisions.put(DOC_PRODUCTIVITY, parseLongSafe(storage.load(KEY_REV_PREFIX + DOC_PRODUCTIVITY, "0"), 0L));
        revisions.put(DOC_FOCUS, parseLongSafe(storage.load(KEY_REV_PREFIX + DOC_FOCUS, "0"), 0L));

        String rawQueue = storage.load(KEY_OUTBOX, "");
        if (rawQueue != null && rawQueue.length() > 0) {
            String[] lines = rawQueue.split("\n");
            for (String line : lines) {
                if (line.length() == 0) continue;
                MutationRecord rec = decodeRecord(line);
                if (rec != null) queue.add(rec);
            }
        }
        lastSavedQueue = rawQueue != null ? rawQueue : "";

        String rawConflicts = storage.load(KEY_CONFLICTS, "");
        if (rawConflicts != null && rawConflicts.length() > 0) {
            String[] lines = rawConflicts.split("\n");
            for (String line : lines) {
                if (line.length() == 0) continue;
                ConflictState cs = decodeConflict(line);
                if (cs != null && cs.document != null && cs.document.length() > 0) {
                    conflicts.put(cs.document, cs);
                }
            }
        }
        lastSavedConflicts = rawConflicts != null ? rawConflicts : "";

        String rawDrafts = storage.load(KEY_DRAFTS, "");
        if (rawDrafts != null && rawDrafts.length() > 0) {
            String[] lines = rawDrafts.split("\n");
            for (String line : lines) {
                if (line.length() == 0) continue;
                List<String> parts = splitEscaped(line);
                if (parts.size() >= 2 && parts.get(0).length() > 0) {
                    latestDrafts.put(parts.get(0), parts.get(1));
                }
            }
        }
        lastSavedDrafts = rawDrafts != null ? rawDrafts : "";

        // Backfill latestDrafts from any restored conflict/queue entries if missing
        for (MutationRecord rec : queue) {
            latestDrafts.put(rec.document, rec.payload);
        }
        for (ConflictState cs : conflicts.values()) {
            if (!latestDrafts.containsKey(cs.document)) {
                latestDrafts.put(cs.document, cs.tabletPayload);
            }
        }
    }

    private void persistAll() {
        StringBuilder qSb = new StringBuilder();
        for (int i = 0; i < queue.size(); i++) {
            if (i > 0) qSb.append('\n');
            qSb.append(encodeRecord(queue.get(i)));
        }
        String qStr = qSb.toString();
        if (!qStr.equals(lastSavedQueue)) {
            lastSavedQueue = qStr;
            storage.save(KEY_OUTBOX, qStr);
        }

        StringBuilder cSb = new StringBuilder();
        int ci = 0;
        for (ConflictState cs : conflicts.values()) {
            if (ci++ > 0) cSb.append('\n');
            cSb.append(encodeConflict(cs));
        }
        String cStr = cSb.toString();
        if (!cStr.equals(lastSavedConflicts)) {
            lastSavedConflicts = cStr;
            storage.save(KEY_CONFLICTS, cStr);
        }

        StringBuilder dSb = new StringBuilder();
        int di = 0;
        for (Map.Entry<String, String> e : latestDrafts.entrySet()) {
            if (di++ > 0) dSb.append('\n');
            dSb.append(escape(e.getKey())).append('|').append(escape(e.getValue()));
        }
        String dStr = dSb.toString();
        if (!dStr.equals(lastSavedDrafts)) {
            lastSavedDrafts = dStr;
            storage.save(KEY_DRAFTS, dStr);
        }
    }

    public synchronized long getRevision(String document) {
        Long v = revisions.get(document);
        return v != null ? v : 0L;
    }

    public synchronized void setRevision(String document, long revision) {
        if (document == null || revision < 0L) return;
        Long prev = revisions.get(document);
        if (prev == null || revision > prev) {
            revisions.put(document, revision);
            storage.save(KEY_REV_PREFIX + document, String.valueOf(revision));
        }
    }

    public synchronized String getLatestDraft(String document) {
        if (document == null) return null;
        if (latestDrafts.containsKey(document)) return latestDrafts.get(document);
        ConflictState cs = conflicts.get(document);
        return cs != null ? cs.tabletPayload : null;
    }

    public synchronized MutationRecord enqueue(String document, String payload, long nowMs) {
        String cleanPayload = payload != null ? payload : "";
        latestDrafts.put(document, cleanPayload);

        // Preserve any unresolved conflict while keeping the user's latest draft up to date.
        ConflictState existingConflict = conflicts.get(document);
        if (existingConflict != null) {
            ConflictState updated = new ConflictState(
                document,
                existingConflict.mutationId,
                existingConflict.baseRevision,
                existingConflict.serverRevision,
                cleanPayload,
                existingConflict.serverPayload
            );
            conflicts.put(document, updated);
            persistAll();
            return new MutationRecord(
                existingConflict.mutationId,
                document,
                existingConflict.serverRevision,
                cleanPayload,
                nowMs,
                0,
                nowMs,
                "Conflict pending resolution"
            );
        }

        String activeInFlightId = inFlightByDoc.get(document);
        long baseRev = getRevision(document);
        String parentId = activeInFlightId != null ? activeInFlightId : "";

        // Coalesce only not-in-flight trailing records for the same document; never mutate an in-flight record.
        for (int i = queue.size() - 1; i >= 0; i--) {
            MutationRecord existing = queue.get(i);
            if (document.equals(existing.document) && !existing.mutationId.equals(activeInFlightId)) {
                baseRev = existing.baseRevision;
                if (existing.parentMutationId.length() > 0) {
                    parentId = existing.parentMutationId;
                }
                queue.remove(i);
                break;
            }
        }

        MutationRecord rec = new MutationRecord(
            UUID.randomUUID().toString(),
            document,
            baseRev,
            cleanPayload,
            nowMs,
            0,
            nowMs,
            "",
            parentId
        );
        queue.add(rec);
        persistAll();
        return rec;
    }

    public synchronized MutationRecord peekNextReady(long nowMs) {
        Set<String> blockedDocs = new HashSet<String>();
        for (MutationRecord r : queue) {
            if (!blockedDocs.add(r.document)) {
                // Strict per-document FIFO ordering: trailing edits wait on earlier ones.
                continue;
            }
            if (conflicts.containsKey(r.document)) continue;
            if (inFlightByDoc.containsKey(r.document)) continue;
            if (r.nextRetryAt <= nowMs) return r;
        }
        return null;
    }

    public synchronized void markInFlight(String mutationId) {
        if (mutationId == null || mutationId.length() == 0) return;
        for (MutationRecord r : queue) {
            if (mutationId.equals(r.mutationId)) {
                inFlightByDoc.put(r.document, mutationId);
                return;
            }
        }
    }

    public synchronized boolean isInFlight(String mutationId) {
        return mutationId != null && mutationId.length() > 0 && inFlightByDoc.containsValue(mutationId);
    }

    public synchronized boolean hasInFlight(String document) {
        return document != null && inFlightByDoc.containsKey(document);
    }

    public synchronized boolean onAck(String mutationId, String document, long newRevision) {
        if (mutationId == null || mutationId.length() == 0) return false;
        int matchIdx = -1;
        MutationRecord matched = null;
        for (int i = 0; i < queue.size(); i++) {
            MutationRecord r = queue.get(i);
            if (mutationId.equals(r.mutationId)) {
                if (document != null && document.length() > 0 && !document.equals(r.document)) {
                    return false;
                }
                matchIdx = i;
                matched = r;
                break;
            }
        }
        if (matched == null) return false;

        String doc = matched.document;
        String activeId = inFlightByDoc.get(doc);
        if (mutationId.equals(activeId)) {
            inFlightByDoc.remove(doc);
        }

        queue.remove(matchIdx);
        long effectiveRev = newRevision >= 0L ? Math.max(newRevision, getRevision(doc)) : getRevision(doc);
        setRevision(doc, effectiveRev);

        // Rebase queued descendants of this acknowledged write onto the new server revision.
        boolean moreForDoc = false;
        for (int i = 0; i < queue.size(); i++) {
            MutationRecord child = queue.get(i);
            if (!doc.equals(child.document)) continue;
            moreForDoc = true;
            if (mutationId.equals(child.parentMutationId)
                || (child.parentMutationId.length() == 0 && child.baseRevision <= effectiveRev)) {
                queue.set(i, child.withBaseRevision(effectiveRev, ""));
            }
        }
        if (!moreForDoc && !conflicts.containsKey(doc)) {
            latestDrafts.remove(doc);
        }
        persistAll();
        return true;
    }

    public synchronized void onFailure(String mutationId, String error, long nowMs, long jitterSeed) {
        if (mutationId == null) return;
        for (MutationRecord r : queue) {
            if (mutationId.equals(r.mutationId)) {
                String activeId = inFlightByDoc.get(r.document);
                if (mutationId.equals(activeId)) {
                    inFlightByDoc.remove(r.document);
                }
                r.attempts += 1;
                r.lastError = error != null ? error : "Send failed";
                r.nextRetryAt = nowMs + computeBackoffMs(r.attempts, jitterSeed);
                persistAll();
                break;
            }
        }
    }

    public synchronized void onTransportDropped(long nowMs) {
        if (inFlightByDoc.isEmpty()) return;
        Set<String> droppedIds = new HashSet<String>(inFlightByDoc.values());
        inFlightByDoc.clear();
        for (MutationRecord r : queue) {
            if (droppedIds.contains(r.mutationId)) {
                r.nextRetryAt = nowMs;
            }
        }
    }

    public synchronized ConflictState onConflict(String mutationId, String document, long serverRevision, String serverPayload) {
        MutationRecord match = null;
        for (MutationRecord r : queue) {
            if ((mutationId != null && mutationId.length() > 0 && mutationId.equals(r.mutationId)
                    && (document == null || document.equals(r.document)))
                || ((mutationId == null || mutationId.length() == 0) && document != null && document.equals(r.document))) {
                match = r;
                break;
            }
        }
        if (match == null) return null;

        String doc = match.document;
        String activeId = inFlightByDoc.get(doc);
        if (match.mutationId.equals(activeId) || (mutationId == null && activeId != null)) {
            inFlightByDoc.remove(doc);
        }

        // Determine newest tablet draft across queued edits and latestDrafts before retiring conflicted queue entries.
        String newestDraft = match.payload;
        for (int i = queue.size() - 1; i >= 0; i--) {
            MutationRecord r = queue.get(i);
            if (doc.equals(r.document)) {
                newestDraft = r.payload;
                break;
            }
        }
        if (latestDrafts.containsKey(doc) && latestDrafts.get(doc) != null) {
            newestDraft = latestDrafts.get(doc);
        }
        latestDrafts.put(doc, newestDraft);

        for (int i = queue.size() - 1; i >= 0; i--) {
            if (doc.equals(queue.get(i).document)) {
                queue.remove(i);
            }
        }

        setRevision(doc, serverRevision);
        ConflictState cs = new ConflictState(
            doc,
            match.mutationId,
            match.baseRevision,
            serverRevision,
            newestDraft,
            serverPayload
        );
        conflicts.put(doc, cs);
        persistAll();
        return cs;
    }

    public synchronized ConflictState getConflict(String document) {
        return conflicts.get(document);
    }

    public synchronized boolean hasConflict(String document) {
        return conflicts.containsKey(document);
    }

    /** Resolution 1: Submit the newest preserved tablet draft against the latest serverRevision. */
    public synchronized MutationRecord resolveKeepTablet(String document, long nowMs) {
        ConflictState cs = conflicts.remove(document);
        String newestPayload = latestDrafts.containsKey(document)
            ? latestDrafts.get(document)
            : (cs != null ? cs.tabletPayload : null);
        if (cs == null && newestPayload == null) return null;

        long rev = cs != null ? cs.serverRevision : getRevision(document);
        setRevision(document, rev);
        inFlightByDoc.remove(document);
        for (int i = queue.size() - 1; i >= 0; i--) {
            if (document.equals(queue.get(i).document)) queue.remove(i);
        }
        String finalPayload = newestPayload != null ? newestPayload : cs.tabletPayload;
        latestDrafts.put(document, finalPayload);
        MutationRecord rec = new MutationRecord(
            UUID.randomUUID().toString(),
            document,
            rev,
            finalPayload,
            nowMs,
            0,
            nowMs,
            "",
            ""
        );
        queue.add(rec);
        persistAll();
        return rec;
    }

    /** Resolution 2: Discard tablet draft for document ONLY upon explicit user choice and accept server version. */
    public synchronized String resolveKeepServer(String document) {
        ConflictState cs = conflicts.remove(document);
        inFlightByDoc.remove(document);
        latestDrafts.remove(document);
        for (int i = queue.size() - 1; i >= 0; i--) {
            if (document.equals(queue.get(i).document)) queue.remove(i);
        }
        if (cs != null) {
            setRevision(document, cs.serverRevision);
        }
        persistAll();
        return cs != null ? cs.serverPayload : null;
    }

    /** Resolution 3: Submit a caller-merged payload rebased onto latest serverRevision. */
    public synchronized MutationRecord resolveWithMerged(String document, String mergedPayload, long nowMs) {
        ConflictState cs = conflicts.remove(document);
        long rev = cs != null ? cs.serverRevision : getRevision(document);
        setRevision(document, rev);
        inFlightByDoc.remove(document);
        for (int i = queue.size() - 1; i >= 0; i--) {
            if (document.equals(queue.get(i).document)) queue.remove(i);
        }
        String cleanMerged = mergedPayload != null ? mergedPayload : "";
        latestDrafts.put(document, cleanMerged);
        MutationRecord rec = new MutationRecord(
            UUID.randomUUID().toString(),
            document,
            rev,
            cleanMerged,
            nowMs,
            0,
            nowMs,
            "",
            ""
        );
        queue.add(rec);
        persistAll();
        return rec;
    }

    public synchronized boolean hasPending(String document) {
        for (MutationRecord r : queue) {
            if (document.equals(r.document)) return true;
        }
        return false;
    }

    public synchronized int getPendingCount() {
        return queue.size();
    }

    public synchronized MutationRecord getLatestPending(String document) {
        for (int i = queue.size() - 1; i >= 0; i--) {
            MutationRecord r = queue.get(i);
            if (document.equals(r.document)) return r;
        }
        return null;
    }

    public static long computeBackoffMs(int attempts, long jitterSeed) {
        int exp = Math.max(0, Math.min(5, attempts - 1));
        long base = Math.min(30000L, 1000L << exp);
        long jitter = Math.abs(jitterSeed) % 450L;
        return base + jitter;
    }

    private static String encodeRecord(MutationRecord r) {
        return escape(r.mutationId) + "|"
            + escape(r.document) + "|"
            + r.baseRevision + "|"
            + r.createdAt + "|"
            + r.attempts + "|"
            + r.nextRetryAt + "|"
            + escape(r.lastError) + "|"
            + escape(r.parentMutationId) + "|"
            + escape(r.payload);
    }

    private static MutationRecord decodeRecord(String line) {
        List<String> parts = splitEscaped(line);
        if (parts.size() < 8) return null;
        if (parts.size() == 8) {
            return new MutationRecord(
                parts.get(0),
                parts.get(1),
                parseLongSafe(parts.get(2), 0L),
                parts.get(7),
                parseLongSafe(parts.get(3), 0L),
                (int) parseLongSafe(parts.get(4), 0L),
                parseLongSafe(parts.get(5), 0L),
                parts.get(6),
                ""
            );
        }
        return new MutationRecord(
            parts.get(0),
            parts.get(1),
            parseLongSafe(parts.get(2), 0L),
            parts.get(8),
            parseLongSafe(parts.get(3), 0L),
            (int) parseLongSafe(parts.get(4), 0L),
            parseLongSafe(parts.get(5), 0L),
            parts.get(6),
            parts.get(7)
        );
    }

    private static String encodeConflict(ConflictState cs) {
        return escape(cs.document) + "|"
            + escape(cs.mutationId) + "|"
            + cs.baseRevision + "|"
            + cs.serverRevision + "|"
            + escape(cs.serverPayload) + "|"
            + escape(cs.tabletPayload);
    }

    private static ConflictState decodeConflict(String line) {
        List<String> parts = splitEscaped(line);
        if (parts.size() < 6) return null;
        return new ConflictState(
            parts.get(0),
            parts.get(1),
            parseLongSafe(parts.get(2), 0L),
            parseLongSafe(parts.get(3), 0L),
            parts.get(5),
            parts.get(4)
        );
    }

    private static String escape(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '|') sb.append("\\p");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else sb.append(c);
        }
        return sb.toString();
    }

    private static List<String> splitEscaped(String s) {
        List<String> out = new ArrayList<String>(9);
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == '\\') cur.append('\\');
                else if (n == 'p') cur.append('|');
                else if (n == 'n') cur.append('\n');
                else if (n == 'r') cur.append('\r');
                else cur.append(n);
            } else if (c == '|') {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }

    private static long parseLongSafe(String s, long def) {
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return def;
        }
    }
}
