package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.request.CreateProductRequest;
import br.com.rafael.brindesmanager.dto.request.ProductRequest;
import br.com.rafael.brindesmanager.dto.response.ProductDropdownResponse;
import br.com.rafael.brindesmanager.dto.response.ProductResponse;
import br.com.rafael.brindesmanager.exception.ApiErrorResponse;
import br.com.rafael.brindesmanager.service.ProductService;
import br.com.rafael.brindesmanager.service.ProductEditorService;
import br.com.rafael.brindesmanager.service.ProductSeoService;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

@RestController
@RequestMapping("/api/products")
@RequiredArgsConstructor
public class ProductController {

    private final ProductService productService;
    private final ProductEditorService editor;

    @PostMapping("/editor")
    @ResponseStatus(HttpStatus.CREATED)
    public ProductEditorService.Product createFull(@Valid @RequestBody ProductEditorService.Request request) {
        return editor.create(request);
    }

    @GetMapping("/editor/{id}")
    public ProductEditorService.Product edit(@PathVariable long id,
                                             @RequestParam(required = false) Long companyId) {
        return companyId == null ? editor.read(id) : editor.readForCompany(companyId, id);
    }

    @PutMapping("/editor/{id}")
    public ProductEditorService.Product updateFull(@PathVariable long id,
                                                    @RequestParam(required = false) Long companyId,
                                                    @Valid @RequestBody ProductEditorService.Request request) {
        return companyId == null ? editor.update(id, request) : editor.updateForCompany(companyId, id, request);
    }

    @PostMapping("/seo/suggest")
    public ProductSeoService.Generated suggestSeo(@Valid @RequestBody ProductEditorService.SeoSuggestRequest request) {
        return editor.suggestSeo(request);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiErrorResponse> editorError(ResponseStatusException exception) {
        var status = HttpStatus.valueOf(exception.getStatusCode().value());
        return ResponseEntity.status(status).body(new ApiErrorResponse(
                LocalDateTime.now(), status.value(), status.getReasonPhrase(), List.of(exception.getReason())));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ProductResponse create(@RequestBody @Valid CreateProductRequest request) {
        return productService.create(request);
    }

    @GetMapping
    public List<ProductResponse> findAll(
            @RequestParam(required = false) Long categoryId
    ) {
        return productService.findAll(categoryId);
    }

    @GetMapping("/{id}")
    public ProductResponse findById(@PathVariable Long id) {
        return productService.findById(id);
    }

    @PutMapping("/{id}")
    public ProductResponse update(
            @PathVariable Long id,
            @RequestBody @Valid ProductRequest request
    ) {
        return productService.update(id, request);
    }

    public record CategoryUpdate(@JsonProperty(required = true) Long categoryId) {}

    @PatchMapping("/{id}/category")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateCategory(@PathVariable long id, @RequestBody CategoryUpdate request) {
        productService.updateXbzCategory(id, request.categoryId());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        productService.delete(id);
    }

    @GetMapping("/dropdown")
    public List<ProductDropdownResponse> findAllDropdown() {
        return productService.findAllDropdown();
    }
}
