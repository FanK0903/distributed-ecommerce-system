package edu.team.harbor.email.config;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

public final class PayloadFingerprint {
    private PayloadFingerprint() {
    }

    public static String sha256(byte[] canonicalPayload) {
        Objects.requireNonNull(canonicalPayload, "canonicalPayload");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonicalPayload));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public static String source(byte[] body, String transportId) {
        return sha256((sha256(body) + ":" + transportId).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
