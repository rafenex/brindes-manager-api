package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.response.StorageUsageResponse;
import br.com.rafael.brindesmanager.dto.response.StoredImageResponse;
import br.com.rafael.brindesmanager.security.CatalogAccessResolver;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.ImageContentService;
import br.com.rafael.brindesmanager.service.ImageStorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/images")
@RequiredArgsConstructor
public class ImageController {

    private final ImageStorageService imageStorageService;
    private final ImageContentService imageContentService;
    private final CurrentUserService currentUserService;
    private final CatalogAccessResolver accessResolver;

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public StoredImageResponse upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "scope", required = false) String scope) {
        long companyId = currentUserService.getCurrentCompanyId();
        if ("private".equalsIgnoreCase(scope)) {
            return imageStorageService.uploadPrivate(companyId, file);
        }
        return imageStorageService.upload(companyId, file);
    }

    @GetMapping("/usage")
    public StorageUsageResponse usage() {
        return imageStorageService.getUsage(currentUserService.getCurrentCompanyId());
    }

    @GetMapping("/variant-photo/{variantId}")
    public ResponseEntity<byte[]> variantPhoto(@PathVariable long variantId) {
        ImageContentService.ImagePayload payload = imageContentService.fetchVariantPhoto(
                currentUserService.getCurrentCompanyId(), variantId);
        return ResponseEntity.ok()
                .contentType(payload.contentType())
                .cacheControl(CacheControl.maxAge(5, TimeUnit.MINUTES).cachePrivate())
                .body(payload.bytes());
    }

    @GetMapping("/managed-content")
    public ResponseEntity<byte[]> managedContent(@RequestParam("url") String url) {
        ImageContentService.ImagePayload payload = imageContentService.fetchManagedCompanyImage(
                currentUserService.getCurrentCompanyId(), url);
        return ResponseEntity.ok()
                .contentType(payload.contentType())
                .cacheControl(CacheControl.maxAge(5, TimeUnit.MINUTES).cachePrivate())
                .body(payload.bytes());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id) {
        imageStorageService.deleteById(currentUserService.getCurrentCompanyId(), id, accessResolver.isSuperAdmin());
    }
}
