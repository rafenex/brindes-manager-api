package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.SupplierRequest;
import br.com.rafael.brindesmanager.dto.response.SupplierResponse;
import br.com.rafael.brindesmanager.entity.Supplier;
import br.com.rafael.brindesmanager.enums.SupplierIntegrationType;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.SupplierRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class SupplierService {

    private final SupplierRepository repository;
    private final CurrentUserService currentUser;

    @Transactional(readOnly = true)
    public List<SupplierResponse> findAll() {
        return repository.findAllByCompanyIdOrderByNameAsc(currentUser.getCurrentCompanyId())
                .stream().map(SupplierService::toResponse).toList();
    }

    @Transactional
    public SupplierResponse create(SupplierRequest request) {
        Supplier supplier = Supplier.builder().company(currentUser.getCurrentUser().getCompany()).build();
        applyRequest(supplier, request);
        return toResponse(repository.saveAndFlush(supplier));
    }

    @Transactional(readOnly = true)
    public SupplierResponse findById(Long id) {
        return repository.findByIdAndCompanyId(id, currentUser.getCurrentCompanyId())
                .map(SupplierService::toResponse).orElseThrow(SupplierService::notFound);
    }

    @Transactional
    public SupplierResponse update(Long id, SupplierRequest request) {
        Supplier supplier = lockSupplier(id);
        applyRequest(supplier, request);
        supplier.setUpdatedAt(LocalDateTime.now());
        repository.flush();
        return toResponse(supplier);
    }

    @Transactional
    public SupplierResponse updateStatus(Long id, boolean active) {
        Supplier supplier = lockSupplier(id);
        if (supplier.getActive() != active) {
            supplier.setActive(active);
            repository.flush();
        }
        return toResponse(supplier);
    }

    private Supplier lockSupplier(Long id) {
        return repository.findOneByIdAndCompanyId(id, currentUser.getCurrentCompanyId())
                .orElseThrow(SupplierService::notFound);
    }

    private static NotFoundException notFound() {
        return new NotFoundException("Fornecedor não encontrado");
    }

    private static void applyRequest(Supplier supplier, SupplierRequest request) {
        supplier.setName(request.name().strip());
        supplier.setCnpj(optionalText(request.cnpj()));
        supplier.setPhone(optionalText(request.phone()));
        supplier.setEmail(optionalText(request.email()));
        supplier.setWebsite(optionalText(request.website()));
        supplier.setNotes(optionalText(request.notes()));
        supplier.setIntegrationType(SupplierIntegrationType.valueOf(request.integrationType()));
    }

    private static String optionalText(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static SupplierResponse toResponse(Supplier supplier) {
        return new SupplierResponse(supplier.getId(), supplier.getName(), supplier.getCnpj(),
                supplier.getPhone(), supplier.getEmail(), supplier.getWebsite(), supplier.getNotes(),
                supplier.getIntegrationType(), supplier.getActive(), supplier.getCreatedAt(), supplier.getUpdatedAt());
    }
}
