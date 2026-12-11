package br.com.rafael.brindesmanager.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Duration;

@Component
public class GmailClient {
    private final RestClient client;

    public GmailClient() {
        var requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10)).build());
        requests.setReadTimeout(Duration.ofSeconds(30));
        client = RestClient.builder().requestFactory(requests).build();
    }

    public JsonNode token(String id, String secret, String grant, String value, String redirect, String verifier) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("client_id", id);
        form.add("client_secret", secret);
        form.add("grant_type", grant);
        form.add(grant.equals("refresh_token") ? "refresh_token" : "code", value);
        if (redirect != null) form.add("redirect_uri", redirect);
        if (verifier != null) form.add("code_verifier", verifier);
        try {
            return client.post().uri("https://oauth2.googleapis.com/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve().body(JsonNode.class);
        } catch (RestClientResponseException failure) {
            throw new Failure(failure.getStatusCode().value() == 400 || failure.getStatusCode().value() == 401);
        } catch (RestClientException failure) {
            throw new Failure(false);
        }
    }

    public JsonNode read(String access, String resource, String query, String page) {
        try {
            return client.get().uri(uri -> {
                uri.scheme("https").host("gmail.googleapis.com").path("/gmail/v1/users/me");
                if (resource.startsWith("messages/")) uri.pathSegment("messages", resource.substring(9)).queryParam("format", "full");
                else uri.pathSegment(resource);
                if (query != null) uri.queryParam("q", "{query}").queryParam("maxResults", 100);
                if (page != null) uri.queryParam("pageToken", "{page}");
                var args = new java.util.HashMap<String, String>();
                if (query != null) args.put("query", query);
                if (page != null) args.put("page", page);
                return uri.build(args);
            }).headers(headers -> headers.setBearerAuth(access)).retrieve().body(JsonNode.class);
        } catch (RestClientResponseException failure) {
            throw new Failure(failure.getStatusCode().value() == 401 || failure.getStatusCode().value() == 403);
        } catch (RestClientException failure) {
            throw new Failure(false);
        }
    }

    public static final class Failure extends RuntimeException {
        final boolean authorization;
        public Failure(boolean authorization) {
            super(authorization ? "Autorize novamente o acesso ao Gmail." : "Não foi possível consultar o Gmail.");
            this.authorization = authorization;
        }
    }
}
