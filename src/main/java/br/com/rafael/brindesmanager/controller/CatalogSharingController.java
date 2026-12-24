package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.service.CatalogSharingService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/catalog/shares")
@RequiredArgsConstructor
public class CatalogSharingController {

    private final CatalogSharingService sharingService;

    @GetMapping("/companies")
    public List<CatalogSharingService.CompanySummary> listCompanies() {
        return sharingService.listCompanies();
    }

    @GetMapping("/{productId}")
    public CatalogSharingService.ProductSharesResponse getProductShares(@PathVariable long productId) {
        return sharingService.getProductShares(productId);
    }

    @PostMapping
    public CatalogSharingService.ShareResult share(@Valid @RequestBody CatalogSharingService.ShareRequest request) {
        return sharingService.share(request);
    }

    @PostMapping("/unlink")
    public CatalogSharingService.UnlinkResult unlink(@Valid @RequestBody CatalogSharingService.UnlinkRequest request) {
        return sharingService.unlink(request);
    }

    @DeleteMapping("/central/{productId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteCentralProduct(@PathVariable long productId) {
        sharingService.deleteCentralProduct(productId);
    }
}
