package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.service.PublicCatalogService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/public/catalog")
@RequiredArgsConstructor
public class PublicCatalogController {

    private final PublicCatalogService publicCatalogService;
    private final ObjectMapper objectMapper;

    @GetMapping("/home")
    public ResponseEntity<PublicCatalogService.HomeResponse> home(
            @RequestHeader(value = "X-Catalog-Domain", required = false) String catalogDomain,
            HttpServletRequest request) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(publicCatalogService.home(resolveDomain(catalogDomain, null, request)));
    }

    @GetMapping("/products")
    public ResponseEntity<PublicCatalogService.ProductsResponse> products(
            @RequestHeader(value = "X-Catalog-Domain", required = false) String catalogDomain,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "24") int size,
            HttpServletRequest request) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(publicCatalogService.products(resolveDomain(catalogDomain, null, request), categoryId, q, page, size));
    }

    @GetMapping("/products/{productId}")
    public ResponseEntity<PublicCatalogService.ProductDetailResponse> productDetail(
            @RequestHeader(value = "X-Catalog-Domain", required = false) String catalogDomain,
            @PathVariable long productId,
            HttpServletRequest request) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(publicCatalogService.productDetail(resolveDomain(catalogDomain, null, request), productId));
    }

    @GetMapping("/variant-photo/{variantId}")
    public ResponseEntity<byte[]> variantPhoto(
            @RequestHeader(value = "X-Catalog-Domain", required = false) String catalogDomain,
            @RequestParam(required = false) String domain,
            @PathVariable long variantId,
            HttpServletRequest request) {
        var payload = publicCatalogService.variantPhoto(resolveDomain(catalogDomain, domain, request), variantId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(5, TimeUnit.MINUTES).cachePublic())
                .contentType(payload.contentType())
                .body(payload.bytes());
    }

    @PostMapping(value = "/quotes", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PublicCatalogService.SubmitQuoteResponse> submitQuote(
            @RequestHeader(value = "X-Catalog-Domain", required = false) String catalogDomain,
            @RequestBody PublicCatalogService.SubmitQuoteRequest body,
            HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(publicCatalogService.submitQuote(resolveDomain(catalogDomain, null, request), body));
    }

    @PostMapping(value = "/quotes", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<PublicCatalogService.SubmitQuoteResponse> submitQuoteMultipart(
            @RequestHeader(value = "X-Catalog-Domain", required = false) String catalogDomain,
            @RequestPart("payload") String payloadJson,
            MultipartHttpServletRequest request) {
        PublicCatalogService.SubmitQuoteRequest body;
        try {
            body = objectMapper.readValue(payloadJson, PublicCatalogService.SubmitQuoteRequest.class);
        } catch (Exception ex) {
            throw new BusinessException("Dados da solicitação inválidos.");
        }

        Map<Integer, MultipartFile> logoFiles = new HashMap<>();
        Map<Integer, MultipartFile> composedFiles = new HashMap<>();
        Map<Integer, Map<String, MultipartFile>> elementImageFiles = new HashMap<>();
        for (var entry : request.getFileMap().entrySet()) {
            String key = entry.getKey();
            MultipartFile file = entry.getValue();
            if (key == null || file == null || file.isEmpty()) {
                continue;
            }
            if (key.startsWith("logo_")) {
                parseIndex(key.substring("logo_".length())).ifPresent(idx -> logoFiles.put(idx, file));
            } else if (key.startsWith("composed_")) {
                parseIndex(key.substring("composed_".length())).ifPresent(idx -> composedFiles.put(idx, file));
            } else if (key.startsWith("elementImage_")) {
                String rest = key.substring("elementImage_".length());
                int sep = rest.indexOf('_');
                if (sep > 0 && sep < rest.length() - 1) {
                    String elementId = rest.substring(sep + 1).trim();
                    if (!elementId.isEmpty()) {
                        parseIndex(rest.substring(0, sep)).ifPresent(idx ->
                                elementImageFiles.computeIfAbsent(idx, k -> new HashMap<>()).put(elementId, file)
                        );
                    }
                }
            }
        }

        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(publicCatalogService.submitQuote(
                        resolveDomain(catalogDomain, null, request),
                        body,
                        logoFiles,
                        composedFiles,
                        elementImageFiles
                ));
    }

    @GetMapping("/logo")
    public ResponseEntity<byte[]> logo(
            @RequestHeader(value = "X-Catalog-Domain", required = false) String catalogDomain,
            @RequestParam(required = false) String domain,
            HttpServletRequest request) {
        var payload = publicCatalogService.logo(resolveDomain(catalogDomain, domain, request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(5, TimeUnit.MINUTES).cachePublic())
                .contentType(MediaType.parseMediaType(payload.contentType()))
                .body(payload.bytes());
    }

    private static java.util.Optional<Integer> parseIndex(String raw) {
        try {
            int idx = Integer.parseInt(raw);
            return idx >= 0 ? java.util.Optional.of(idx) : java.util.Optional.empty();
        } catch (NumberFormatException ex) {
            return java.util.Optional.empty();
        }
    }

    private String resolveDomain(String catalogDomain, String queryDomain, HttpServletRequest request) {
        if (catalogDomain != null && !catalogDomain.isBlank()) {
            return catalogDomain;
        }
        if (queryDomain != null && !queryDomain.isBlank()) {
            return queryDomain;
        }
        String forwardedHost = request.getHeader("X-Forwarded-Host");
        if (forwardedHost != null && !forwardedHost.isBlank()) {
            return forwardedHost;
        }
        return request.getHeader("Host");
    }
}
