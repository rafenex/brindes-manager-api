package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.response.StorageUsageResponse;
import br.com.rafael.brindesmanager.dto.response.StoredImageResponse;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.ImageStorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/images")
@RequiredArgsConstructor
public class ImageController {

    private final ImageStorageService imageStorageService;
    private final CurrentUserService currentUserService;

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public StoredImageResponse upload(@RequestParam("file") MultipartFile file) {
        return imageStorageService.upload(currentUserService.getCurrentCompanyId(), file);
    }

    @GetMapping("/usage")
    public StorageUsageResponse usage() {
        return imageStorageService.getUsage(currentUserService.getCurrentCompanyId());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id) {
        imageStorageService.deleteById(currentUserService.getCurrentCompanyId(), id);
    }
}
