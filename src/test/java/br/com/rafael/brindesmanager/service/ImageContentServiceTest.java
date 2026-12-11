package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.entity.StoredImage;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.CatalogVariantRepository;
import br.com.rafael.brindesmanager.repository.StoredImageRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;

import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ImageContentServiceTest {

    @Mock
    private CatalogVariantRepository catalogVariantRepository;

    @Mock
    private StoredImageRepository storedImageRepository;

    @Mock
    private HttpClient httpClient;

    @Test
    void rejectsVariantPhotoWhenVariantDoesNotBelongToCompanyOrHasNoPhoto() {
        ImageContentService service = new ImageContentService(catalogVariantRepository, storedImageRepository, httpClient, false);
        when(catalogVariantRepository.resolvePrimaryImageUrl(1L, 99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.fetchVariantPhoto(1L, 99L))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void rejectsManagedContentWhenUrlNotOwnedByCompany() {
        ImageContentService service = new ImageContentService(catalogVariantRepository, storedImageRepository, httpClient, false);
        when(storedImageRepository.findFirstByCompanyIdAndPublicUrlAndDeletedAtIsNull(1L, "https://cdn.example.test/other.png"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.fetchManagedCompanyImage(1L, "https://cdn.example.test/other.png"))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void rejectsLoopbackAndNonHttpOriginsWhenPublicNetworkEnforced() {
        ImageContentService service = new ImageContentService(catalogVariantRepository, storedImageRepository, httpClient, true);

        assertThatThrownBy(() -> service.parseAndValidateOrigin("file:///etc/passwd"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.parseAndValidateOrigin("http://127.0.0.1:8080/secret.png"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.parseAndValidateOrigin("http://localhost/secret.png"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void servesRegisteredVariantPhotoAndManagedCompanyImage() throws Exception {
        byte[] pngHeader = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4};
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn(pngHeader);
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type", List.of("image/png")), (a, b) -> true));
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        ImageContentService service = new ImageContentService(catalogVariantRepository, storedImageRepository, httpClient, false);

        when(catalogVariantRepository.resolvePrimaryImageUrl(1L, 10L))
                .thenReturn(Optional.of("https://cdn.example.test/blue-pen.png"));
        ImageContentService.ImagePayload variantPayload = service.fetchVariantPhoto(1L, 10L);
        assertThat(variantPayload.bytes()).isEqualTo(pngHeader);
        assertThat(variantPayload.contentType()).isEqualTo(MediaType.IMAGE_PNG);

        StoredImage stored = StoredImage.builder()
                .companyId(1L)
                .publicUrl("https://r2.example.test/companies/1/logo.png")
                .build();
        when(storedImageRepository.findFirstByCompanyIdAndPublicUrlAndDeletedAtIsNull(1L, stored.getPublicUrl()))
                .thenReturn(Optional.of(stored));
        ImageContentService.ImagePayload managedPayload = service.fetchManagedCompanyImage(1L, stored.getPublicUrl());
        assertThat(managedPayload.bytes()).isEqualTo(pngHeader);
        assertThat(managedPayload.contentType()).isEqualTo(MediaType.IMAGE_PNG);
    }
}
