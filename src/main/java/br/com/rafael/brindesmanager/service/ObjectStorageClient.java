package br.com.rafael.brindesmanager.service;

import java.util.Optional;

public interface ObjectStorageClient {

    boolean isConfigured();

    String putPublicObject(String objectKey, byte[] content, String contentType);

    void deleteObject(String objectKey);

    default Optional<byte[]> readLocalObject(String publicUrl) {
        return Optional.empty();
    }

    default Optional<byte[]> readLocalObjectByKey(String objectKey) {
        return Optional.empty();
    }
}
