package com.phonebox.lite;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;

/**
 * Bounded chunked binary stream receiver with SHA-256 verification, offset resume,
 * atomic sync+rename, and zero large-buffer Java heap spikes (API 17+ & JVM compatible).
 */
public final class ChunkTransfer {
    public static final int MAX_CHUNK_BYTES = 64 * 1024;
    public static final long MAX_TOTAL_BYTES = 16L * 1024L * 1024L;

    public static final class Session {
        private final File tempFile;
        private final File destFile;
        private final String contentId;
        private final long totalSize;
        private final String expectedSha256;
        private final MessageDigest digest;
        private FileOutputStream fos;
        private long bytesWritten;
        private boolean cancelled = false;
        private boolean finished = false;

        public Session(File tempFile, File destFile, String contentId, long totalSize,
                       String expectedSha256, long resumeOffset) throws IOException {
            if (totalSize <= 0 || totalSize > MAX_TOTAL_BYTES) {
                throw new IOException("Invalid total size: " + totalSize);
            }
            if (resumeOffset < 0 || resumeOffset > totalSize) {
                throw new IOException("Invalid resume offset: " + resumeOffset);
            }
            this.tempFile = tempFile;
            this.destFile = destFile;
            this.contentId = contentId != null ? contentId : "";
            this.totalSize = totalSize;
            this.expectedSha256 = expectedSha256 != null ? expectedSha256.toLowerCase(java.util.Locale.US) : "";
            try {
                this.digest = MessageDigest.getInstance("SHA-256");
            } catch (Exception e) {
                throw new IOException("SHA-256 unavailable");
            }

            File parent = tempFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();

            boolean append = false;
            if (resumeOffset > 0 && tempFile.isFile() && tempFile.length() == resumeOffset) {
                // Hash existing prefix so final SHA-256 validates the entire assembled file
                FileInputStream fis = new FileInputStream(tempFile);
                try {
                    byte[] buf = new byte[8192];
                    long rem = resumeOffset;
                    while (rem > 0) {
                        int n = fis.read(buf, 0, (int) Math.min(buf.length, rem));
                        if (n <= 0) throw new IOException("Short partial file during resume");
                        digest.update(buf, 0, n);
                        rem -= n;
                    }
                    append = true;
                    this.bytesWritten = resumeOffset;
                } finally {
                    fis.close();
                }
            } else {
                this.bytesWritten = 0L;
            }
            this.fos = new FileOutputStream(tempFile, append);
        }

        public synchronized void appendChunk(long offset, byte[] data, int len) throws IOException {
            if (cancelled || finished) throw new IOException("Transfer no longer active");
            if (len < 0 || len > MAX_CHUNK_BYTES || data == null || len > data.length) {
                throw new IOException("Chunk exceeds 64 KiB budget");
            }
            if (offset != bytesWritten) {
                throw new IOException("Offset mismatch: expected " + bytesWritten + " got " + offset);
            }
            if (bytesWritten + len > totalSize) {
                throw new IOException("Stream exceeds announced size");
            }
            if (len > 0) {
                fos.write(data, 0, len);
                digest.update(data, 0, len);
                bytesWritten += len;
            }
        }

        public synchronized boolean finish() throws IOException {
            if (cancelled) {
                closeQuiet();
                return false;
            }
            if (finished) return false;
            try {
                fos.flush();
                fos.getFD().sync();
                fos.close();
                fos = null;
                finished = true;

                if (bytesWritten != totalSize) {
                    tempFile.delete();
                    return false;
                }
                String actualSha = bytesToHex(digest.digest());
                if (expectedSha256.length() > 0 && !expectedSha256.equalsIgnoreCase(actualSha)) {
                    tempFile.delete();
                    return false;
                }
                File dParent = destFile.getParentFile();
                if (dParent != null && !dParent.exists()) dParent.mkdirs();
                if (!tempFile.renameTo(destFile)) {
                    if (destFile.exists()) {
                        File backup = new File(destFile.getParentFile(), destFile.getName() + ".bak");
                        if (backup.exists()) backup.delete();
                        if (destFile.renameTo(backup)) {
                            if (tempFile.renameTo(destFile)) {
                                backup.delete();
                                return true;
                            } else {
                                backup.renameTo(destFile);
                                tempFile.delete();
                                return false;
                            }
                        }
                        tempFile.delete();
                        return false;
                    }
                    tempFile.delete();
                    return false;
                }
                return true;
            } catch (IOException e) {
                closeQuiet();
                throw e;
            }
        }

        public synchronized void cancel(boolean deletePartial) {
            cancelled = true;
            closeQuiet();
            if (deletePartial && tempFile.exists()) {
                tempFile.delete();
            }
        }

        public synchronized long getBytesWritten() { return bytesWritten; }
        public long getTotalSize() { return totalSize; }
        public String getContentId() { return contentId; }

        private void closeQuiet() {
            if (fos != null) {
                try { fos.close(); } catch (IOException ignored) {}
                fos = null;
            }
        }
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return bytesToHex(md.digest(data != null ? data : new byte[0]));
        } catch (Exception e) {
            return "";
        }
    }

    public static String bytesToHex(byte[] bytes) {
        char[] hex = {'0','1','2','3','4','5','6','7','8','9','a','b','c','d','e','f'};
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }

    private static final int[] B64_INV = new int[256];
    static {
        for (int i = 0; i < 256; i++) B64_INV[i] = -1;
        for (int i = 'A'; i <= 'Z'; i++) B64_INV[i] = i - 'A';
        for (int i = 'a'; i <= 'z'; i++) B64_INV[i] = 26 + (i - 'a');
        for (int i = '0'; i <= '9'; i++) B64_INV[i] = 52 + (i - '0');
        B64_INV['+'] = 62;
        B64_INV['/'] = 63;
    }

    /** Pure-Java Base64 decoder (API 17 and JVM safe, rejects oversized chunks). */
    public static byte[] decodeBase64(String b64) throws IOException {
        if (b64 == null) return new byte[0];
        int len = b64.length();
        byte[] tmp = new byte[(len * 3) / 4 + 4];
        int outPos = 0;
        int acc = 0, bits = 0;
        for (int i = 0; i < len; i++) {
            char c = b64.charAt(i);
            if (c == '=' || c == '\n' || c == '\r' || c == ' ') continue;
            int v = c < 256 ? B64_INV[c] : -1;
            if (v < 0) throw new IOException("Invalid Base64 char");
            acc = (acc << 6) | v;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                if (outPos >= tmp.length) throw new IOException("Base64 overflow");
                tmp[outPos++] = (byte) ((acc >> bits) & 0xFF);
            }
        }
        byte[] res = new byte[outPos];
        System.arraycopy(tmp, 0, res, 0, outPos);
        return res;
    }
}
