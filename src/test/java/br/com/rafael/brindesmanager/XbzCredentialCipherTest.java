package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.security.XbzCredentialCipher;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.Base64;

import static org.assertj.core.api.Assertions.*;

class XbzCredentialCipherTest {

    static final String TEST_KEY = Base64.getEncoder().encodeToString(new byte[32]);

    @Test
    void protectsValuesWithFreshNoncesAndBoundContext() {
        var cipher = new XbzCredentialCipher(TEST_KEY);
        String value = cipher.encrypt("fake-token", 1, 2, "token");
        assertThat(value).startsWith("v1.").doesNotContain("fake-token")
                .isNotEqualTo(cipher.encrypt("fake-token", 1, 2, "token"));
        assertThat(cipher.decrypt(value, 1, 2, "token")).isEqualTo("fake-token");
        assertThatThrownBy(() -> cipher.decrypt(value, 11, 2, "token")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> cipher.decrypt(value, 1, 22, "token")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> cipher.decrypt(value, 1, 2, "authenticationCnpj")).isInstanceOf(ResponseStatusException.class);

        byte[] changed = Base64.getDecoder().decode(value.substring(3));
        changed[changed.length - 1] ^= 1;
        String tampered = "v1." + Base64.getEncoder().encodeToString(changed);
        assertThatThrownBy(() -> cipher.decrypt(tampered, 1, 2, "token"))
                .isInstanceOf(ResponseStatusException.class).hasNoCause();
    }

    @Test
    void refusesMissingOrInvalidKeysWithoutRevealingTheValue() {
        for (String key : java.util.List.of("", "invalid-key")) {
            assertThatThrownBy(() -> new XbzCredentialCipher(key).encrypt("fake-token", 1, 2, "token"))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageNotContaining("fake-token").hasMessageNotContaining("invalid-key").hasNoCause();
        }
    }
}
