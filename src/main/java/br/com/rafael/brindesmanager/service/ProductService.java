package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.CreateProductRequest;
import br.com.rafael.brindesmanager.dto.request.ProductRequest;
import br.com.rafael.brindesmanager.dto.response.ProductDropdownResponse;
import br.com.rafael.brindesmanager.dto.response.ProductResponse;
import br.com.rafael.brindesmanager.entity.Category;
import br.com.rafael.brindesmanager.entity.Product;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.exception.ProductReferenceConflictException;
import br.com.rafael.brindesmanager.repository.ProductRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.function.Supplier;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ProductService {

    private final ProductRepository productRepository;
    private final CategoryService categoryService;
    private final CurrentUserService currentUserService;

    @Transactional
    public ProductResponse create(CreateProductRequest request) {
        try {
            return toResponse(createProduct(request.reference(), request.name(), request.description(),
                request.basePrice(), () -> request.categoryId() == null
                        ? categoryService.createForProduct(request.newCategoryName())
                        : categoryService.findActiveCategoryById(request.categoryId())));
        } catch (ProductReferenceConflictException ex) {
            throw new BusinessException("Já existe um produto com essa referência");
        }
    }

    Product createForOrder(String reference, String name, String description, BigDecimal basePrice,
                           Category category) {
        return createProduct(reference, name, description, basePrice, () -> category);
    }

    private Product createProduct(String reference, String name, String description, BigDecimal basePrice,
                                  Supplier<Category> categoryResolver) {
        Long companyId = currentUserService.getCurrentCompanyId();

        if (productRepository.existsByCompanyIdAndReferenceIgnoreCase(
                companyId,
                reference
        )) {
            throw new ProductReferenceConflictException(reference);
        }

        Category category = categoryResolver.get();

        Product product = Product.builder()
                .reference(reference)
                .name(name)
                .description(description)
                .basePrice(basePrice)
                .category(category)
                .company(category.getCompany())
                .build();

        return productRepository.save(product);
    }

    @Transactional(readOnly = true)
    public List<ProductResponse> findAll(Long categoryId) {
        Long companyId = currentUserService.getCurrentCompanyId();

        List<Product> products;

        if (categoryId != null) {
            products = productRepository
                    .findAllByCompanyIdAndCategoryIdAndActiveTrueOrderByNameAsc(
                            companyId,
                            categoryId
                    );
        } else {
            products = productRepository
                    .findAllByCompanyIdAndActiveTrueOrderByNameAsc(companyId);
        }

        return products.stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public ProductResponse findById(Long id) {
        Product product = findActiveProductById(id);

        return toResponse(product);
    }

    @Transactional
    public ProductResponse update(Long id, ProductRequest request) {
        Long companyId = currentUserService.getCurrentCompanyId();

        Product product = findActiveProductById(id);

        boolean referenceChanged =
                !product.getReference().equalsIgnoreCase(request.reference());

        if (referenceChanged &&
                productRepository.existsByCompanyIdAndReferenceIgnoreCase(
                        companyId,
                        request.reference()
                )) {
            throw new BusinessException("Já existe um produto com essa referência");
        }

        Category category =
                categoryService.findByCategoryId(request.categoryId());

        product.setReference(request.reference());
        product.setName(request.name());
        product.setDescription(request.description());
        product.setBasePrice(request.basePrice());
        product.setCategory(category);
        product.setUpdatedAt(LocalDateTime.now());

        Product updatedProduct = productRepository.save(product);

        return toResponse(updatedProduct);
    }

    @Transactional
    public void delete(Long id) {
        Product product = findActiveProductById(id);

        product.setActive(false);
        product.setUpdatedAt(LocalDateTime.now());

        productRepository.save(product);
    }

    public Product findActiveProductById(Long id) {
        Long companyId = currentUserService.getCurrentCompanyId();

        return productRepository
                .findByIdAndCompanyIdAndActiveTrue(id, companyId)
                .orElseThrow(() ->
                        new NotFoundException("Produto não encontrado")
                );
    }

    @Transactional(readOnly = true)
    public List<ProductDropdownResponse> findAllDropdown() {
        Long companyId = currentUserService.getCurrentCompanyId();

        return productRepository
                .findAllByCompanyIdOrderByNameAsc(companyId)
                .stream()
                .map(product -> new ProductDropdownResponse(
                        product.getId(),
                        product.getReference(),
                        product.getName(),
                        product.getBasePrice(),
                        product.getActive()
                ))
                .toList();
    }

    public Product findByProductId(Long id) {
        Long companyId = currentUserService.getCurrentCompanyId();

        return productRepository
                .findByIdAndCompanyId(id, companyId)
                .orElseThrow(() ->
                        new NotFoundException("Produto não encontrado")
                );
    }

    private ProductResponse toResponse(Product product) {
        return new ProductResponse(
                product.getId(),
                product.getReference(),
                product.getName(),
                product.getDescription(),
                product.getBasePrice(),
                product.getActive(),
                product.getCategory().getId(),
                product.getCategory().getName(),
                product.getCreatedAt(),
                product.getUpdatedAt()
        );
    }
}
