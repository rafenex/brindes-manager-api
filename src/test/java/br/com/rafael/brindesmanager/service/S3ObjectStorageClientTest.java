package br.com.rafael.brindesmanager.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class S3ObjectStorageClientTest {

    @TempDir
    Path tempDir;

    @Test
    void localProviderUsesDiskEvenWhenS3OrR2PropertiesArePresent() {
        S3ObjectStorageClient client = new S3ObjectStorageClient(
                "local",
                "brindes-uploads-exemplo",
                "sa-east-1",
                "https://uploads.exemplo.com.br",
                "AKIAEXEMPLO",
                "SEGREDOEXEMPLO",
                "",
                "r2-key",
                "r2-secret",
                "https://r2.exemplo.test",
                "https://pub.r2.exemplo.test",
                "brindes-r2",
                "auto",
                true,
                tempDir.toString(),
                "http://localhost:8080/api/public/storage",
                null
        );

        assertThat(client.isConfigured()).isTrue();
        assertThat(client.activeMode()).isEqualTo(S3ObjectStorageClient.StorageMode.LOCAL);

        byte[] payload = "fake-png-bytes".getBytes(StandardCharsets.UTF_8);
        String url = client.putPublicObject("companies/1/2026/12/logo.png", payload, "image/png");
        assertThat(url).isEqualTo("http://localhost:8080/api/public/storage/companies/1/2026/12/logo.png");
        assertThat(client.readLocalObject(url)).contains(payload);
        assertThat(client.readLocalObjectByKey("companies/1/2026/12/logo.png")).contains(payload);

        client.deleteObject("companies/1/2026/12/logo.png");
        assertThat(client.readLocalObjectByKey("companies/1/2026/12/logo.png")).isEmpty();

        assertThatThrownBy(() -> client.putPublicObject("../escape.png", payload, "image/png"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void s3ProviderUploadsAndDeletesUsingConfiguredCloudFrontPublicUrl() {
        S3Client mockS3 = mock(S3Client.class);
        S3ObjectStorageClient client = new S3ObjectStorageClient(
                "s3",
                "brindes-uploads-exemplo",
                "sa-east-1",
                "https://uploads.exemplo.com.br/",
                "",
                "",
                "",
                "", "", "", "", "", "",
                false,
                tempDir.toString(),
                "http://localhost:8080/api/public/storage",
                mockS3
        );

        assertThat(client.isConfigured()).isTrue();
        assertThat(client.activeMode()).isEqualTo(S3ObjectStorageClient.StorageMode.S3);
        assertThat(client.resolvedPublicBaseUrl()).isEqualTo("https://uploads.exemplo.com.br");

        byte[] content = new byte[]{1, 2, 3, 4};
        String publicUrl = client.putPublicObject("companies/42/2026/12/item.jpg", content, "image/jpeg");

        assertThat(publicUrl).isEqualTo("https://uploads.exemplo.com.br/companies/42/2026/12/item.jpg");

        ArgumentCaptor<PutObjectRequest> putCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(mockS3).putObject(putCaptor.capture(), any(RequestBody.class));
        assertThat(putCaptor.getValue().bucket()).isEqualTo("brindes-uploads-exemplo");
        assertThat(putCaptor.getValue().key()).isEqualTo("companies/42/2026/12/item.jpg");
        assertThat(putCaptor.getValue().contentType()).isEqualTo("image/jpeg");
        assertThat(putCaptor.getValue().cacheControl()).isEqualTo("public, max-age=31536000, immutable");
        assertThat(putCaptor.getValue().acl()).isNull();

        client.deleteObject("companies/42/2026/12/item.jpg");
        ArgumentCaptor<DeleteObjectRequest> deleteCaptor = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(mockS3).deleteObject(deleteCaptor.capture());
        assertThat(deleteCaptor.getValue().bucket()).isEqualTo("brindes-uploads-exemplo");
        assertThat(deleteCaptor.getValue().key()).isEqualTo("companies/42/2026/12/item.jpg");
        assertThat(client.readLocalObject(publicUrl)).isEmpty();
    }

    @Test
    void s3ProviderDerivesDefaultAwsPublicUrlWhenPublicUrlIsBlank() {
        S3Client mockS3 = mock(S3Client.class);
        S3ObjectStorageClient client = new S3ObjectStorageClient(
                "s3",
                "brindes-uploads-exemplo",
                "sa-east-1",
                "",
                "", "", "",
                "", "", "", "", "", "",
                false,
                tempDir.toString(),
                "http://localhost:8080/api/public/storage",
                mockS3
        );

        assertThat(client.isConfigured()).isTrue();
        assertThat(client.resolvedPublicBaseUrl())
                .isEqualTo("https://brindes-uploads-exemplo.s3.sa-east-1.amazonaws.com");
    }

    @Test
    void s3ProviderFailsExplicitlyWhenIncompleteWithoutFallingBackToDisk() {
        S3ObjectStorageClient client = new S3ObjectStorageClient(
                "s3",
                "",
                "sa-east-1",
                "https://uploads.exemplo.com.br",
                "", "", "",
                "", "", "", "", "", "",
                true,
                tempDir.toString(),
                "http://localhost:8080/api/public/storage",
                null
        );

        assertThat(client.isConfigured()).isFalse();
        assertThat(client.activeMode()).isEqualTo(S3ObjectStorageClient.StorageMode.NONE);
        assertThatThrownBy(() -> client.putPublicObject("companies/1/a.png", new byte[]{1}, "image/png"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    @Test
    void autoProviderPrioritizesS3OverLegacyR2AndFallsBackToR2DuringTransition() {
        S3Client mockS3 = mock(S3Client.class);

        S3ObjectStorageClient bothConfigured = new S3ObjectStorageClient(
                "auto",
                "brindes-uploads-exemplo",
                "sa-east-1",
                "https://uploads.exemplo.com.br",
                "", "", "",
                "r2-key", "r2-secret", "https://r2.exemplo.test", "https://pub.r2.exemplo.test", "brindes-r2", "auto",
                true,
                tempDir.toString(),
                "http://localhost:8080/api/public/storage",
                mockS3
        );
        assertThat(bothConfigured.activeMode()).isEqualTo(S3ObjectStorageClient.StorageMode.S3);

        S3ObjectStorageClient onlyR2 = new S3ObjectStorageClient(
                "auto",
                "", "", "", "", "", "",
                "r2-key", "r2-secret", "https://r2.exemplo.test", "https://pub.r2.exemplo.test", "brindes-r2", "auto",
                true,
                tempDir.toString(),
                "http://localhost:8080/api/public/storage",
                mockS3
        );
        assertThat(onlyR2.activeMode()).isEqualTo(S3ObjectStorageClient.StorageMode.R2);
        assertThat(onlyR2.resolvedPublicBaseUrl()).isEqualTo("https://pub.r2.exemplo.test");
    }

    @Test
    void s3ProviderReadsManagedObjectViaAwsSdkAndReturnsEmptyOnMissingKey() {
        S3Client mockS3 = mock(S3Client.class);
        byte[] expectedBytes = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47};
        when(mockS3.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenAnswer(inv -> {
                    GetObjectRequest req = inv.getArgument(0);
                    if ("companies/42/2026/12/item.png".equals(req.key())) {
                        return ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), expectedBytes);
                    }
                    throw NoSuchKeyException.builder().message("Not found").build();
                });

        S3ObjectStorageClient client = new S3ObjectStorageClient(
                "s3",
                "brindes-uploads-exemplo",
                "sa-east-1",
                "https://api.exemplo.com.br/api/public/storage",
                "", "", "",
                "", "", "", "", "", "",
                false,
                tempDir.toString(),
                "http://localhost:8080/api/public/storage",
                mockS3
        );

        assertThat(client.readManagedObject("https://api.exemplo.com.br/api/public/storage/companies/42/2026/12/item.png"))
                .contains(expectedBytes);
        assertThat(client.readManagedObject("https://cdn.xbzbrindes.com.br/externo.jpg"))
                .isEmpty();
        assertThat(client.readManagedObjectByKey("companies/42/2026/12/missing.png"))
                .isEmpty();
    }
}
