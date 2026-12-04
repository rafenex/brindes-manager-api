package br.com.rafael.brindesmanager.config;

import br.com.rafael.brindesmanager.security.XbzCredentialCipher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
public class XbzSecurityConfig {

    @Bean
    XbzCredentialCipher xbzCredentialCipher(@Value("${APP_XBZ_ENCRYPTION_KEY:}") String key) {
        return new XbzCredentialCipher(key);
    }

    @Bean("xbzClock")
    Clock xbzClock() {
        return Clock.systemUTC();
    }
}
