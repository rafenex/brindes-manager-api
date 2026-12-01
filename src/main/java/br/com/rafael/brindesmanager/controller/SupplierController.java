package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.request.SupplierRequest;
import br.com.rafael.brindesmanager.dto.request.UpdateSupplierStatusRequest;
import br.com.rafael.brindesmanager.dto.response.SupplierResponse;
import br.com.rafael.brindesmanager.service.SupplierService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/suppliers")
@RequiredArgsConstructor
public class SupplierController {

    private final SupplierService service;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SupplierResponse create(@Valid @RequestBody SupplierRequest request) {
        return service.create(request);
    }

    @GetMapping
    public List<SupplierResponse> findAll() {
        return service.findAll();
    }

    @GetMapping("/{id}")
    public SupplierResponse findById(@PathVariable Long id) {
        return service.findById(id);
    }

    @PutMapping("/{id}")
    public SupplierResponse update(@PathVariable Long id, @Valid @RequestBody SupplierRequest request) {
        return service.update(id, request);
    }

    @PatchMapping("/{id}/status")
    public SupplierResponse updateStatus(@PathVariable Long id, @Valid @RequestBody UpdateSupplierStatusRequest request) {
        return service.updateStatus(id, request.active().booleanValue());
    }
}
