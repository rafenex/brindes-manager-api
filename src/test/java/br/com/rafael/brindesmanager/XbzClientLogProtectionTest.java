package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.service.XbzClient;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class XbzClientLogProtectionTest {

    @Test
    void refusesToSendWhenTransportLoggingIsEnabled() {
        var transport = mock(HttpClient.class);
        var client = new XbzClient(transport, URI.create("https://localhost/test"), Duration.ofSeconds(1));
        String property = "jdk.httpclient.HttpClient.log";
        String original = System.getProperty(property);
        try {
            System.setProperty(property, "requests,headers");
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(client, "requireAvailable"))
                    .isInstanceOf(ResponseStatusException.class).hasNoCause();
            verifyNoInteractions(transport);
        } finally {
            if (original == null) System.clearProperty(property);
            else System.setProperty(property, original);
        }
    }
}
