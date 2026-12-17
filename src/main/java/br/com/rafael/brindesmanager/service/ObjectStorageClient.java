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

    default Optional<byte[]> readManagedObject(String publicUrl) {
        return readLocalObject(publicUrl);
    }

    default Optional<byte[]> readManagedObjectByKey(String objectKey) {
        return readLocalObjectByKey(objectKey);
    }
}
