package dev.levity.platform.security;

import java.security.MessageDigest;

final class MessageDigestSafe {
    private MessageDigestSafe() {
    }

    static boolean equal(byte[] left, byte[] right) {
        return MessageDigest.isEqual(left, right);
    }
}
