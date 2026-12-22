package com.phonebox.lite;

import java.security.MessageDigest;
import java.util.Locale;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * API-17-compatible session HMAC-SHA256 authentication, host sanitization, and secret redaction.
 */
public final class SessionAuth {
    private SessionAuth() {}

    public static String hmacSha256Hex(String key, String message) {
        if (key == null || key.length() == 0 || message == null) return "";
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec spec = new SecretKeySpec(key.getBytes("UTF-8"), "HmacSHA256");
            mac.init(spec);
            byte[] raw = mac.doFinal(message.getBytes("UTF-8"));
            return ChunkTransfer.bytesToHex(raw);
        } catch (Exception e) {
            return "";
        }
    }

    public static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return ChunkTransfer.bytesToHex(md.digest((text != null ? text : "").getBytes("UTF-8")));
        } catch (Exception e) {
            return "";
        }
    }

    public static String buildHttpSignature(String key, String method, String path, String ts, String nonce, String body) {
        String bodyHash = sha256Hex(body != null ? body : "");
        String canonical = "v1|" + (method != null ? method.toUpperCase(Locale.US) : "GET")
            + "|" + (path != null ? path : "/") + "|" + ts + "|" + nonce + "|" + bodyHash;
        return hmacSha256Hex(key, canonical);
    }

    public static String buildTcpAuthProof(String key, String deviceId, String ts, String nonce) {
        String canonical = "tcp-v1|" + (deviceId != null ? deviceId : "") + "|" + ts + "|" + nonce;
        return hmacSha256Hex(key, canonical);
    }

    public static String newNonce() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int diff = 0;
        for (int i = 0; i < a.length(); i++) {
            diff |= a.charAt(i) ^ b.charAt(i);
        }
        return diff == 0;
    }

    public static String sanitizeHost(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("http://")) s = s.substring(7);
        else if (s.startsWith("https://")) s = s.substring(8);
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        int firstColon = s.indexOf(':');
        int lastColon = s.lastIndexOf(':');
        if (firstColon > 0 && firstColon == lastColon) {
            String maybePort = s.substring(lastColon + 1);
            if (maybePort.matches("\\d{1,5}")) s = s.substring(0, lastColon);
        }
        return s.trim();
    }

    public static String redactSecrets(String input) {
        if (input == null) return "";
        // Redact 64-char hex tokens and 6-digit PIN phrases
        String out = input.replaceAll("(?i)\\b[a-f0-9]{64}\\b", "[REDACTED-KEY]");
        out = out.replaceAll("(?i)(pin|code)([\"'\\s:=]+)\\d{6}", "$1$2[REDACTED]");
        return out;
    }
}
