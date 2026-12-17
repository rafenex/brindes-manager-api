package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.service.ImageStorageService;
import br.com.rafael.brindesmanager.service.ObjectStorageClient;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/public/storage")
@RequiredArgsConstructor
public class LocalStorageController {

    private final ObjectStorageClient objectStorageClient;
    private final ImageStorageService imageStorageService;

    @GetMapping("/**")
    public ResponseEntity<byte[]> getLocalObject(HttpServletRequest request) {
        String fullPath = request.getRequestURI();
        String prefix = "/api/public/storage/";
        int idx = fullPath.indexOf(prefix);
        if (idx < 0) {
            return ResponseEntity.notFound().build();
        }
        String key = fullPath.substring(idx + prefix.length());
        if (imageStorageService.isPrivateObjectKey(key)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return objectStorageClient.readManagedObjectByKey(key)
                .map(bytes -> ResponseEntity.ok()
                        .cacheControl(CacheControl.maxAge(5, TimeUnit.MINUTES).cachePublic())
                        .contentType(detectMediaType(key, bytes))
                        .body(bytes))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private static MediaType detectMediaType(String key, byte[] bytes) {
        String lower = key.toLowerCase();
        if (lower.endsWith(".png")) {
            return MediaType.IMAGE_PNG;
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return MediaType.IMAGE_JPEG;
        }
        if (lower.endsWith(".webp")) {
            return MediaType.parseMediaType("image/webp");
        }
        if (bytes.length >= 4 && bytes[0] == (byte) 0x89 && bytes[1] == 0x50
                && bytes[2] == 0x4E && bytes[3] == 0x47) {
            return MediaType.IMAGE_PNG;
        }
        return MediaType.IMAGE_JPEG;
    }
}
