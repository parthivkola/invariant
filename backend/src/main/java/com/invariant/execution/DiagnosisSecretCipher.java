package com.invariant.execution;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.invariant.api.ApiError;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Encrypts provider API keys before they reach PostgreSQL. */
@Component
final class DiagnosisSecretCipher {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final byte[] key;

    DiagnosisSecretCipher(@Value("${invariant.diagnosis.encryption-key:}") String encodedKey) {
        byte[] decoded = null;
        try {
            byte[] candidate = Base64.getDecoder().decode(encodedKey);
            if (candidate.length == 32) {
                decoded = candidate;
            }
        } catch (IllegalArgumentException ignored) {
            // Keep the app usable without diagnosis credentials; the settings UI reports this feature as unavailable.
        }
        this.key = decoded;
    }

    record Encrypted(byte[] nonce, byte[] ciphertext) {}

    boolean configured() {
        return key != null;
    }

    Encrypted encrypt(String secret) {
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(nonce);
        return new Encrypted(nonce, crypt(Cipher.ENCRYPT_MODE, secret.getBytes(java.nio.charset.StandardCharsets.UTF_8), nonce));
    }

    String decrypt(byte[] ciphertext, byte[] nonce) {
        return new String(crypt(Cipher.DECRYPT_MODE, ciphertext, nonce), java.nio.charset.StandardCharsets.UTF_8);
    }

    private byte[] crypt(int mode, byte[] value, byte[] nonce) {
        if (key == null) {
            if (mode == Cipher.ENCRYPT_MODE) {
                throw new ApiError(503, "LLM_SECRET_STORAGE_UNAVAILABLE",
                        "Configure a valid server-side LLM encryption key before saving provider credentials.");
            }
            throw new IllegalStateException("Stored LLM credential could not be decrypted.");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            return cipher.doFinal(value);
        } catch (GeneralSecurityException failure) {
            // Do not include the key or ciphertext in API errors or logs.
            if (mode == Cipher.ENCRYPT_MODE) {
                throw new ApiError(503, "LLM_SECRET_STORAGE_UNAVAILABLE",
                        "Configure a valid server-side LLM encryption key before saving provider credentials.");
            }
            throw new IllegalStateException("Stored LLM credential could not be decrypted.");
        }
    }
}
