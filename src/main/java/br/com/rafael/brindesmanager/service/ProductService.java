package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.CreateProductRequest;
import br.com.rafael.brindesmanager.dto.request.ProductRequest;
import br.com.rafael.brindesmanager.dto.response.ProductDropdownResponse;
import br.com.rafael.brindesmanager.dto.response.ProductResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class ProductService {

    private final ManualProductService manualProducts;

    @Transactional
    public ProductResponse create(CreateProductRequest request) {
        return manualProducts.create(request);
    }

    @Transactional(readOnly = true)
    public List<ProductResponse> findAll(Long categoryId) {
        return manualProducts.findAll(categoryId);
    }

    @Transactional(readOnly = true)
    public ProductResponse findById(Long id) {
        return manualProducts.findById(id);
    }

    @Transactional
    public ProductResponse update(Long id, ProductRequest request) {
        return manualProducts.update(id, request);
    }

    @Transactional
    public void delete(Long id) {
        manualProducts.delete(id);
    }

    @Transactional(readOnly = true)
    public List<ProductDropdownResponse> findAllDropdown() {
        return manualProducts.findAllDropdown();
    }
}
