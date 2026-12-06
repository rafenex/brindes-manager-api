package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.request.UpdateCompanyRequest;
import br.com.rafael.brindesmanager.dto.response.CompanyResponse;
import br.com.rafael.brindesmanager.service.CompanyService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/company/me")
@RequiredArgsConstructor
public class CompanyController {

    private final CompanyService companyService;

    @GetMapping
    public CompanyResponse findCurrentCompany() {
        return companyService.findCurrentCompany();
    }

    @PutMapping
    public CompanyResponse update(
            @RequestBody @Valid UpdateCompanyRequest request
    ) {
        return companyService.update(request);
    }

    @PutMapping(
            value = "/logo",
            consumes = MediaType.APPLICATION_JSON_VALUE
    )
    public CompanyResponse updateLogoUrl(@RequestBody @Valid UpdateLogoUrlRequest request) {
        return companyService.updateLogoUrl(request.logoUrl());
    }

    @PutMapping(
            value = "/logo",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE
    )
    public CompanyResponse updateLogo(
            @RequestParam("file") MultipartFile file
    ) {
        return companyService.updateLogo(file);
    }

    @DeleteMapping("/logo")
    public ResponseEntity<Void> deleteLogo() {
        companyService.deleteLogo();
        return ResponseEntity.noContent().build();
    }

    public record UpdateLogoUrlRequest(@NotBlank(message = "A URL do logo é obrigatória") String logoUrl) {}
}
