import com.phonebox.lite.ChunkTransfer;
import com.phonebox.lite.ClockMetrics;
import com.phonebox.lite.MotionPolicy;
import com.phonebox.lite.OfflineHoroscope;
import com.phonebox.lite.OutboxStore;
import com.phonebox.lite.SessionAuth;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Pure-JVM unit tests (no Android SDK runtime required) covering:
 * - Acked OutboxStore persistence, coalescing, idempotency, conflict & KeepTablet/KeepServer/Merge resolution
 * - ChunkTransfer streaming assembly, 64 KiB cap, SHA-256 verification, offset resume & cancel
 * - SessionAuth HMAC-SHA256 signing, constant-time compare, sanitization & secret redaction
 * - OfflineHoroscope normalization, seeded determinism & stale-response guard
 * - MotionPolicy Eco/Balanced/Visual/ReducedMotion FPS budgets & effectiveScreen ("home_quiet")
 * - ClockMetrics landscape 1024x600 & portrait 600x1024 grid/world-card/bitmap target bounds
 */
public final class PhoneBoxCoreTests {

    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static final class MemStorage implements OutboxStore.BackingStorage {
        final Map<String, String> map = new HashMap<String, String>();
        @Override public String load(String key, String defValue) {
            return map.containsKey(key) ? map.get(key) : defValue;
        }
        @Override public void save(String key, String value) {
            map.put(key, value);
        }
    }

    private static void testOutboxPersistenceConflictAndResolution() {
        MemStorage backing = new MemStorage();
        OutboxStore store = new OutboxStore(backing);
        store.setRevision(OutboxStore.DOC_NOTES, 2L);

        OutboxStore.MutationRecord r1 = store.enqueue(OutboxStore.DOC_NOTES, "{\"text\":\"first\"}", 1000L);
        check(r1.baseRevision == 2L, "baseRevision expected 2");
        // Coalesce un-sent update before delivery
        OutboxStore.MutationRecord r2 = store.enqueue(OutboxStore.DOC_NOTES, "{\"text\":\"second draft\"}", 1100L);
        check(store.getPendingCount() == 1, "coalesced un-sent record count should be 1");
        check(!r1.mutationId.equals(r2.mutationId), "coalesced mutation must have new ID");

        // Simulate app/process restart: queued mutation survives backing store reload
        OutboxStore reloaded = new OutboxStore(backing);
        check(reloaded.getPendingCount() == 1, "pending mutation must survive reload");
        OutboxStore.MutationRecord next = reloaded.peekNextReady(1200L);
        check(next != null && next.mutationId.equals(r2.mutationId), "reloaded record mismatch");

        // Simulate transport drop while in flight (never cleared before ack!)
        reloaded.markInFlight(next.mutationId);
        check(reloaded.isInFlight(next.mutationId), "inFlight flag should be set");
        reloaded.onTransportDropped(1250L);
        check(reloaded.getPendingCount() == 1, "drop before ack must retain pending mutation");
        check(reloaded.peekNextReady(1250L) != null, "record must become ready again on reconnect");

        // Simulate server conflict at revision 5
        reloaded.onConflict(next.mutationId, OutboxStore.DOC_NOTES, 5L, "{\"text\":\"pc edit\"}");
        check(reloaded.hasConflict(OutboxStore.DOC_NOTES), "conflict state expected");
        check(reloaded.peekNextReady(2000L) == null, "conflicted doc must wait for user choice");

        // Resolve via Keep Tablet -> rebased to revision 5 and queued for retry
        OutboxStore.MutationRecord rebased = reloaded.resolveKeepTablet(OutboxStore.DOC_NOTES, 2100L);
        check(rebased != null && rebased.baseRevision == 5L, "rebased baseRevision should be 5");
        check(!reloaded.hasConflict(OutboxStore.DOC_NOTES), "conflict should clear on resolution");

        // Ack clears queue and bumps revision to 6
        check(reloaded.onAck(rebased.mutationId, OutboxStore.DOC_NOTES, 6L), "ack should remove record");
        check(reloaded.getPendingCount() == 0, "queue should be empty after ack");
        check(reloaded.getRevision(OutboxStore.DOC_NOTES) == 6L, "revision should update to 6");
        passed++;
    }

    private static void testOutboxBackoffAndMerge() {
        MemStorage backing = new MemStorage();
        OutboxStore store = new OutboxStore(backing);
        OutboxStore.MutationRecord rec = store.enqueue(OutboxStore.DOC_FOCUS, "{\"left\":120}", 1000L);
        store.onFailure(rec.mutationId, "Timeout", 1000L, 123L);
        OutboxStore.MutationRecord later = store.peekNextReady(1050L);
        check(later == null, "record should respect backoff delay after failure");
        check(store.peekNextReady(10000L) != null, "record should be ready after backoff expires");

        store.onConflict(rec.mutationId, OutboxStore.DOC_FOCUS, 3L, "{\"left\":900}");
        OutboxStore.MutationRecord merged = store.resolveWithMerged(OutboxStore.DOC_FOCUS, "{\"left\":450}", 2000L);
        check(merged != null && merged.baseRevision == 3L, "merged record should rebase on serverRevision 3");
        String keepSrv = store.resolveKeepServer(OutboxStore.DOC_FOCUS);
        check(keepSrv == null, "conflict already cleared");
        passed++;
    }

    private static void testChunkTransferResumeAndShaVerification() throws Exception {
        File tmpDir = new File(System.getProperty("java.io.tmpdir"), "phonebox_core_test_" + System.nanoTime());
        tmpDir.mkdirs();
        File part = new File(tmpDir, "photo.part");
        File dest = new File(tmpDir, "photo.bin");
        try {
            byte[] full = new byte[150 * 1024]; // > 2 x 64KiB chunks
            for (int i = 0; i < full.length; i++) full[i] = (byte) ((i * 31 + 7) & 0xFF);
            String sha = ChunkTransfer.sha256Hex(full);
            check(sha.length() == 64, "SHA-256 hex length should be 64");

            // 1. Transfer first 64 KiB then simulate interruption (cancel(false) keeps partial)
            ChunkTransfer.Session s1 = new ChunkTransfer.Session(part, dest, "cid1", full.length, sha, 0L);
            s1.appendChunk(0L, Arrays.copyOfRange(full, 0, 65536), 65536);
            s1.cancel(false);
            check(part.isFile() && part.length() == 65536L, "partial file should persist after interrupt");
            check(!dest.exists(), "destination must not exist before finish");

            // 2. Reject oversized chunk (> 64 KiB)
            ChunkTransfer.Session sBad = new ChunkTransfer.Session(new File(tmpDir, "bad.part"), dest, "bad", full.length, sha, 0L);
            boolean threw = false;
            try {
                sBad.appendChunk(0L, new byte[ChunkTransfer.MAX_CHUNK_BYTES + 1], ChunkTransfer.MAX_CHUNK_BYTES + 1);
            } catch (IOException expected) {
                threw = true;
            }
            sBad.cancel(true);
            check(threw, "chunk > 64 KiB must be rejected");

            // 3. Resume from offset 65536 and complete atomically
            ChunkTransfer.Session s2 = new ChunkTransfer.Session(part, dest, "cid1", full.length, sha, 65536L);
            s2.appendChunk(65536L, Arrays.copyOfRange(full, 65536, 131072), 65536);
            s2.appendChunk(131072L, Arrays.copyOfRange(full, 131072, full.length), full.length - 131072);
            check(s2.finish(), "resumed chunk transfer should succeed with matching SHA-256");
            check(dest.isFile() && dest.length() == full.length, "assembled file length mismatch");

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            FileInputStream fis = new FileInputStream(dest);
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) bos.write(buf, 0, n);
            fis.close();
            check(Arrays.equals(full, bos.toByteArray()), "resumed bytes must match source byte-for-byte");

            // 4. Reject mismatched SHA-256 without overwriting prior good destination!
            File badPart = new File(tmpDir, "corrupt.part");
            ChunkTransfer.Session sCorrupt = new ChunkTransfer.Session(badPart, dest, "cid2", 1024, "0000000000000000000000000000000000000000000000000000000000000000", 0L);
            sCorrupt.appendChunk(0L, new byte[1024], 1024);
            check(!sCorrupt.finish(), "bad SHA-256 must fail finish()");
            check(dest.length() == full.length, "failed checksum must preserve existing file");

            // 5. Base64 decode check
            byte[] decoded = ChunkTransfer.decodeBase64("UGhvbmVCb3g=");
            check("PhoneBox".equals(new String(decoded, "UTF-8")), "Base64 decode failed");
        } finally {
            File[] children = tmpDir.listFiles();
            if (children != null) for (File c : children) c.delete();
            tmpDir.delete();
        }
        passed++;
    }

    private static void testSessionAuthAndRedaction() {
        String key = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String sig1 = SessionAuth.buildHttpSignature(key, "POST", "/api/notes", "1700000000000", "nonce1234", "{\"text\":\"hi\"}");
        String sig2 = SessionAuth.buildHttpSignature(key, "POST", "/api/notes", "1700000000000", "nonce1234", "{\"text\":\"hi\"}");
        String sigBad = SessionAuth.buildHttpSignature(key, "POST", "/api/notes", "1700000000000", "nonce1234", "{\"text\":\"tamper\"}");
        check(sig1.length() == 64 && SessionAuth.constantTimeEquals(sig1, sig2), "HMAC must be deterministic 64 hex chars");
        check(!SessionAuth.constantTimeEquals(sig1, sigBad), "HMAC must detect body tampering");

        String proof = SessionAuth.buildTcpAuthProof(key, "pb-tab-1234", "1700000000000", "nonce9999");
        check(proof.length() == 64, "TCP auth proof should be 64 hex chars");

        check("192.168.1.42".equals(SessionAuth.sanitizeHost("http://192.168.1.42:8780/api")), "host sanitize failed");
        String redacted = SessionAuth.redactSecrets("Auth failed key=" + key + " pin: 654321");
        check(!redacted.contains(key) && !redacted.contains("654321"), "redaction must strip key and 6-digit PIN");
        passed++;
    }

    private static void testOfflineHoroscopeAndStaleGuard() {
        OfflineHoroscope.Reading r = OfflineHoroscope.generate("scorpio", "28 Oct", 1700000000000L);
        check("Scorpio".equals(r.name) && "daily-offline".equals(r.source), "offline horoscope generation mismatch");
        check(OfflineHoroscope.shouldAcceptResponse("scorpio", "2026-12-22", "scorpio", "2026-12-22"), "matching sign/date should be accepted");
        check(!OfflineHoroscope.shouldAcceptResponse("scorpio", "2026-12-22", "leo", "2026-12-22"), "stale sign response must be rejected");
        check(!OfflineHoroscope.shouldAcceptResponse("leo", "2026-12-21", "leo", "2026-12-22"), "stale date response must be rejected");
        passed++;
    }

    private static void testMotionPolicyAndClockMetrics() {
        // MotionPolicy budgets
        check("home_quiet".equals(MotionPolicy.effectiveServerScreen("home", false)), "disabled home media should emit home_quiet");
        check("home".equals(MotionPolicy.effectiveServerScreen("home", true)), "enabled home media should emit home");
        check(MotionPolicy.ambientBackdropDelayMs(false, "eco", false, false) == -1L, "Eco backdrop must be static");
        check(MotionPolicy.ambientBackdropDelayMs(false, "balanced", true, false) == -1L, "Reduced motion backdrop must be static");
        check(MotionPolicy.ambientBackdropDelayMs(false, "visual", false, false) >= 50L, "Visual mode capped at <=20fps (50ms)");
        check(MotionPolicy.robotFrameDelayMs("visual", true, false, true) == -1L, "Reduced motion robot must stay static even on burst");
        check(MotionPolicy.transitionDurationMs("balanced", true) == 0L, "Reduced motion transition must be 0ms");

        // ClockMetrics 1024x600 vs 600x1024
        check(ClockMetrics.appsGridColumns(1024, 600, 1.0f) == 5, "1024dp landscape 1.0x uses 5 cols");
        check(ClockMetrics.appsGridColumns(1024, 600, 1.3f) == 4, "1.3x font scale falls back to 4 cols");
        check(ClockMetrics.appsGridColumns(600, 1024, 1.0f) == 3, "portrait uses 3 cols");
        check(ClockMetrics.photosLibraryColumns(600, 1024) == 2, "portrait library uses 2 cols");
        check(ClockMetrics.photosLibraryColumns(1024, 600) == 3, "landscape library uses 3 cols");

        // Verify portrait World Clock cards stack vertically with no vertical/horizontal overlap inside 600x1024
        float[] c0 = ClockMetrics.worldCardBounds(0, 600, 1024, 18f, 40f, 120f, 14f);
        float[] c1 = ClockMetrics.worldCardBounds(1, 600, 1024, 18f, 40f, 120f, 14f);
        check(c0[2] - c0[0] > 500f && c1[1] > c0[3], "portrait world cards must stack cleanly without overlap");

        int[] portTarget = ClockMetrics.viewportBitmapTarget(0, 0, true);
        check(portTarget[0] == 600 && portTarget[1] == 1024, "portrait bitmap decode target check");
        passed++;
    }

    private static void testOutboxInFlightConflictAndRebaseRegressions() {
        MemStorage backing = new MemStorage();
        OutboxStore store = new OutboxStore(backing);
        store.setRevision(OutboxStore.DOC_NOTES, 4L);

        // Case A: Enqueue "first", mark in-flight, enqueue "newest", conflict arrives on "first".
        OutboxStore.MutationRecord first = store.enqueue(OutboxStore.DOC_NOTES, "{\"text\":\"first\"}", 1000L);
        store.markInFlight(first.mutationId);
        OutboxStore.MutationRecord newest = store.enqueue(OutboxStore.DOC_NOTES, "{\"text\":\"newest\"}", 1100L);
        check(store.isInFlight(first.mutationId), "first must remain in flight");
        check(!newest.mutationId.equals(first.mutationId), "newest must stay separate while first is in flight");
        // Strictly serialized: peekNextReady must not send newest while first is in flight
        check(store.peekNextReady(1150L) == null, "second edit on same doc must wait for in-flight");

        OutboxStore.ConflictState cs = store.onConflict(first.mutationId, OutboxStore.DOC_NOTES, 5L, "{\"text\":\"pc edit\"}");
        check(cs != null && "{\"text\":\"newest\"}".equals(cs.tabletPayload), "conflict must preserve newest draft, not first");
        check("{\"text\":\"newest\"}".equals(store.getLatestDraft(OutboxStore.DOC_NOTES)), "latest draft must stay newest");

        // Edits during unresolved conflict must keep the conflict active and update the draft
        store.enqueue(OutboxStore.DOC_NOTES, "{\"text\":\"edited during conflict\"}", 1200L);
        check(store.hasConflict(OutboxStore.DOC_NOTES), "conflict must remain active on edit before resolution");

        // Persist across simulated process restart
        OutboxStore restarted = new OutboxStore(backing);
        check(restarted.hasConflict(OutboxStore.DOC_NOTES), "conflict must survive restart");
        check("{\"text\":\"edited during conflict\"}".equals(restarted.getLatestDraft(OutboxStore.DOC_NOTES)), "draft during conflict must survive restart");

        // Keep Tablet must use the newest local draft on serverRevision=5
        OutboxStore.MutationRecord kt = restarted.resolveKeepTablet(OutboxStore.DOC_NOTES, 1300L);
        check(kt != null && kt.baseRevision == 5L && "{\"text\":\"edited during conflict\"}".equals(kt.payload),
            "Keep Tablet must enqueue newest draft against serverRevision 5");
        check(restarted.onAck(kt.mutationId, OutboxStore.DOC_NOTES, 6L), "Keep Tablet retry ACK should succeed");
        check(restarted.getRevision(OutboxStore.DOC_NOTES) == 6L, "revision must become 6");

        // Case B: ACK advances rev 4 -> 5; descendant queued before ACK must rebase from 4 -> 5 cleanly!
        MemStorage backing2 = new MemStorage();
        OutboxStore s2 = new OutboxStore(backing2);
        s2.setRevision(OutboxStore.DOC_NOTES, 4L);
        OutboxStore.MutationRecord m1 = s2.enqueue(OutboxStore.DOC_NOTES, "{\"text\":\"v1\"}", 2000L);
        s2.markInFlight(m1.mutationId);
        s2.enqueue(OutboxStore.DOC_NOTES, "{\"text\":\"v2 interim\"}", 2050L);
        OutboxStore.MutationRecord m2 = s2.enqueue(OutboxStore.DOC_NOTES, "{\"text\":\"v2 final\"}", 2100L);
        check(m2.baseRevision == 4L, "initial baseRevision before ACK is 4");

        // Mismatched document or stale mutationId ACK must be rejected cleanly
        check(!s2.onAck("wrong-id", OutboxStore.DOC_NOTES, 99L), "wrong mutationId ACK must be ignored");
        check(!s2.onAck(m1.mutationId, OutboxStore.DOC_FOCUS, 99L), "mismatched document ACK must be ignored");

        // Matching ACK of m1 advancing server to 5 rebases m2 to baseRevision=5
        check(s2.onAck(m1.mutationId, OutboxStore.DOC_NOTES, 5L), "matching ACK must succeed");
        OutboxStore.MutationRecord readyM2 = s2.peekNextReady(2200L);
        check(readyM2 != null && readyM2.mutationId.equals(m2.mutationId), "m2 must be ready next");
        check(readyM2.baseRevision == 5L && "{\"text\":\"v2 final\"}".equals(readyM2.payload), "m2 must rebase onto rev 5");

        // Case C: Failed in-flight m2 backs off; trailing m3 must NOT jump ahead during m2 backoff, across all docs!
        s2.markInFlight(readyM2.mutationId);
        s2.enqueue(OutboxStore.DOC_NOTES, "{\"text\":\"v3 trailing\"}", 2300L);
        s2.onFailure(readyM2.mutationId, "Forced timeout", 2400L, 42L);
        check(s2.peekNextReady(2450L) == null, "trailing edit must not bypass backing-off head record");

        // Focus & productivity Keep PC + Merge checks
        OutboxStore.MutationRecord p1 = s2.enqueue(OutboxStore.DOC_PRODUCTIVITY, "{\"todos\":[{\"text\":\"tab task\"}]}", 3000L);
        s2.markInFlight(p1.mutationId);
        s2.enqueue(OutboxStore.DOC_PRODUCTIVITY, "{\"todos\":[{\"text\":\"newest tab task\"}]}", 3050L);
        OutboxStore.ConflictState pcs = s2.onConflict(p1.mutationId, OutboxStore.DOC_PRODUCTIVITY, 7L, "{\"todos\":[{\"text\":\"pc task\"}]}");
        check(pcs != null && pcs.tabletPayload.contains("newest tab task"), "productivity conflict must preserve newest draft");
        String pickedPc = s2.resolveKeepServer(OutboxStore.DOC_PRODUCTIVITY);
        check(pickedPc != null && pickedPc.contains("pc task"), "Keep PC should return server document");
        check(!s2.hasPending(OutboxStore.DOC_PRODUCTIVITY) && !s2.hasConflict(OutboxStore.DOC_PRODUCTIVITY), "Keep PC clears tablet pending only on choice");

        OutboxStore.MutationRecord f1 = s2.enqueue(OutboxStore.DOC_FOCUS, "{\"duration\":1500,\"left\":1200}", 3100L);
        s2.markInFlight(f1.mutationId);
        s2.enqueue(OutboxStore.DOC_FOCUS, "{\"duration\":3000,\"left\":2900}", 3150L);
        s2.onConflict(f1.mutationId, OutboxStore.DOC_FOCUS, 8L, "{\"duration\":900,\"left\":600}");
        OutboxStore.MutationRecord fMerged = s2.resolveWithMerged(OutboxStore.DOC_FOCUS, "{\"duration\":3000,\"left\":600}", 3200L);
        check(fMerged.baseRevision == 8L && fMerged.payload.contains("3000"), "Focus merge must target latest serverRevision 8");
        passed++;
    }

    public static void main(String[] args) throws Exception {
        testOutboxPersistenceConflictAndResolution();
        testOutboxBackoffAndMerge();
        testOutboxInFlightConflictAndRebaseRegressions();
        testChunkTransferResumeAndShaVerification();
        testSessionAuthAndRedaction();
        testOfflineHoroscopeAndStaleGuard();
        testMotionPolicyAndClockMetrics();
        System.out.println("PhoneBoxCoreTests: " + passed + "/7 test groups PASSED cleanly.");
    }
}
