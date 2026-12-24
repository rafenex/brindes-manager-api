package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.request.CategoryRequest;
import br.com.rafael.brindesmanager.dto.response.CategoryDropdownResponse;
import br.com.rafael.brindesmanager.dto.response.CategoryResponse;
import br.com.rafael.brindesmanager.security.CatalogAccessResolver;
import br.com.rafael.brindesmanager.service.CategoryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/categories")
@RequiredArgsConstructor
public class CategoryController {

    private final CategoryService categoryService;
    private final CatalogAccessResolver accessResolver;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CategoryResponse create(@RequestBody @Valid CategoryRequest request) {
        return categoryService.create(request);
    }

    @GetMapping
    public List<CategoryResponse> findAll(@RequestParam(required = false) Long companyId) {
        if (companyId == null) {
            return categoryService.findAll();
        }
        return categoryService.findAllByCompanyId(accessResolver.resolveCompanyId(companyId));
    }

    @GetMapping("/{id}")
    public CategoryResponse findById(@PathVariable Long id) {
        return categoryService.findById(id);
    }

    @PutMapping("/{id}")
    public CategoryResponse update(
            @PathVariable Long id,
            @RequestBody @Valid CategoryRequest request
    ) {
        return categoryService.update(id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        categoryService.delete(id);
    }

    @GetMapping("/dropdown")
    public List<CategoryDropdownResponse> findAllDropdown() {
        return categoryService.findAllDropdown();
    }
}