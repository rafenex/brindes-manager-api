package br.com.rafael.brindesmanager.service;

public interface ObjectStorageClient {

    boolean isConfigured();

    String putPublicObject(String objectKey, byte[] content, String contentType);

    void deleteObject(String objectKey);
}
