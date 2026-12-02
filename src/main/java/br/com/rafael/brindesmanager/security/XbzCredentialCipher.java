package br.com.rafael.brindesmanager.security;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

public final class XbzCredentialCipher {

    private static final int NONCE_BYTES = 12;
    private static final String VERSION = "v1.";
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;

    public XbzCredentialCipher(String configuredKey) {
        key = parseKey(configuredKey);
    }

    private static SecretKeySpec parseKey(String value) {
        try {
            byte[] bytes = Base64.getDecoder().decode(value.trim());
            try {
                return bytes.length == 32 ? new SecretKeySpec(bytes, "AES") : null;
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    public String encrypt(String value, long companyId, long supplierId, String field) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, nonce, companyId, supplierId, field)
                    .doFinal(value.getBytes(StandardCharsets.UTF_8));
            return VERSION + Base64.getEncoder().encodeToString(
                    ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array());
        } catch (GeneralSecurityException exception) {
            throw unavailable();
        }
    }

    public String decrypt(String value, long companyId, long supplierId, String field) {
        if (!value.startsWith(VERSION)) {
            throw unavailable();
        }
        try {
            byte[] encrypted = Base64.getDecoder().decode(value.substring(VERSION.length()));
            if (encrypted.length < NONCE_BYTES + 16) {
                throw unavailable();
            }
            byte[] result = cipher(Cipher.DECRYPT_MODE, Arrays.copyOf(encrypted, NONCE_BYTES), companyId, supplierId, field)
                    .doFinal(encrypted, NONCE_BYTES, encrypted.length - NONCE_BYTES);
            return new String(result, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException exception) {
            throw unavailable();
        }
    }

    private Cipher cipher(int mode, byte[] nonce, long companyId, long supplierId, String field)
            throws GeneralSecurityException {
        if (key == null) {
            throw unavailable();
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD((companyId + ":" + supplierId + ":" + field).getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Proteção das credenciais XBZ indisponível");
    }
}
