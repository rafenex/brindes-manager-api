package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.SupplierRequest;
import br.com.rafael.brindesmanager.dto.response.SupplierResponse;
import br.com.rafael.brindesmanager.entity.Supplier;
import br.com.rafael.brindesmanager.enums.SupplierIntegrationType;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.SupplierRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class SupplierService {

    private final SupplierRepository repository;
    private final CurrentUserService currentUser;
    private final JdbcTemplate jdbc;

    @Transactional
    public List<SupplierResponse> findAll() {
        return findAllByCompanyId(currentUser.getCurrentCompanyId());
    }

    @Transactional(readOnly = true)
    public List<SupplierResponse> findAllByCompanyId(long company) {
        return repository.findAllByCompanyIdOrderByNameAsc(company)
                .stream().map(this::toResponse).toList();
    }

    @Transactional
    public SupplierResponse create(SupplierRequest request) {
        Supplier supplier = Supplier.builder().company(currentUser.getCurrentUser().getCompany()).build();
        supplier.setIntegrationType(SupplierIntegrationType.MANUAL);
        applyRequest(supplier, request);
        return toResponse(repository.saveAndFlush(supplier));
    }

    @Transactional(readOnly = true)
    public SupplierResponse findById(Long id) {
        return repository.findByIdAndCompanyId(id, currentUser.getCurrentCompanyId())
                .map(this::toResponse).orElseThrow(SupplierService::notFound);
    }

    @Transactional
    public SupplierResponse update(Long id, SupplierRequest request) {
        Supplier supplier = lockSupplier(id);
        requireManual(supplier);
        applyRequest(supplier, request);
        supplier.setUpdatedAt(LocalDateTime.now());
        repository.flush();
        return toResponse(supplier);
    }

    @Transactional
    public SupplierResponse updateStatus(Long id, boolean active) {
        Supplier supplier = lockSupplier(id);
        requireManual(supplier);
        if (!active && hasProducts(supplier)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "O fornecedor possui produtos vinculados");
        }
        if (supplier.getActive() != active) {
            supplier.setActive(active);
            repository.flush();
        }
        return toResponse(supplier);
    }

    @Transactional
    public long requireActiveSupplier(long company, Long id) {
        if (id != null) {
            var supplier = repository.findOneByIdAndCompanyId(id, company);
            if (supplier.isPresent() && supplier.get().getActive()) return id;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Selecione um fornecedor ativo da empresa");
    }

    /**
     * Valida que o fornecedor escolhido pertence à empresa, está ativo e é manual.
     */
    @Transactional
    public long requireActiveManualSupplier(long company, Long id) {
        long supplierId = requireActiveSupplier(company, id);
        Supplier supplier = repository.findOneByIdAndCompanyId(supplierId, company)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Selecione um fornecedor ativo da empresa"));
        if (supplier.getIntegrationType() != SupplierIntegrationType.MANUAL) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Selecione um fornecedor manual ativo da empresa");
        }
        return supplierId;
    }

    private boolean hasProducts(Supplier supplier) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from catalog_company_products where company_id = ? and supplier_id = ?)
                """, Boolean.class, supplier.getCompany().getId(), supplier.getId()));
    }

    private static void requireManual(Supplier supplier) {
        if (supplier.getIntegrationType() != SupplierIntegrationType.MANUAL) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Fornecedor integrado permite somente visualização");
        }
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
    }

    private static String optionalText(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private SupplierResponse toResponse(Supplier supplier) {
        return new SupplierResponse(supplier.getId(), supplier.getName(), supplier.getCnpj(),
                supplier.getPhone(), supplier.getEmail(), supplier.getWebsite(), supplier.getNotes(),
                supplier.getIntegrationType(), supplier.getActive(), hasProducts(supplier), supplier.getCreatedAt(), supplier.getUpdatedAt());
    }
}
