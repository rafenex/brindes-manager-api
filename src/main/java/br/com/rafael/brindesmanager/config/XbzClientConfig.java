package br.com.rafael.brindesmanager.config;

import br.com.rafael.brindesmanager.service.XbzClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class XbzClientConfig {

    @Bean
    XbzClient xbzClient(@Value("${app.xbz.catalog.timeout-seconds}") int catalogTimeoutSeconds) {
        return new XbzClient(HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5)).build(),
                URI.create("https://api.minhaxbz.com.br:5001/api/clientes/GetListaDeProdutos"),
                Duration.ofSeconds(20), Duration.ofSeconds(catalogTimeoutSeconds));
    }
}
