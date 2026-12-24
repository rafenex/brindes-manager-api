package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.CategoryRequest;
import br.com.rafael.brindesmanager.dto.response.CategoryDropdownResponse;
import br.com.rafael.brindesmanager.dto.response.CategoryResponse;
import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.entity.Category;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.CategoryNameConflictException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.CategoryRepository;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class CategoryService {

    private final CategoryRepository categoryRepository;
    private final CompanyRepository companyRepository;
    private final CurrentUserService currentUserService;

    @Transactional
    public CategoryResponse create(CategoryRequest request) {
        try {
            return toResponse(createCategory(request));
        } catch (CategoryNameConflictException ex) {
            throw new BusinessException(ex.getMessage());
        }
    }

    @Transactional
    public Category createForProduct(String name) {
        return createCategory(new CategoryRequest(name, null));
    }

    @Transactional
    public Category createForProductInCompany(Long companyId, String name) {
        if (categoryRepository.existsByNormalizedName(companyId, name, 0)) {
            throw new CategoryNameConflictException();
        }
        var company = companyRepository.findByIdAndActiveTrue(companyId)
                .orElseThrow(() -> new NotFoundException("Empresa não encontrada"));
        Category category = Category.builder()
                .name(name)
                .company(company)
                .build();
        return categoryRepository.save(category);
    }

    private Category createCategory(CategoryRequest request) {
        AppUser user = currentUserService.getCurrentUser();
        Long companyId = user.getCompany().getId();

        if (categoryRepository.existsByNormalizedName(companyId, request.name(), 0)) {
            throw new CategoryNameConflictException();
        }

        Category category = Category.builder()
                .name(request.name())
                .description(request.description())
                .imageUrl(normalizeOptionalImageUrl(request.imageUrl()))
                .company(user.getCompany())
                .build();

        return categoryRepository.save(category);
    }

    @Transactional(readOnly = true)
    public List<CategoryResponse> findAll() {
        return findAllByCompanyId(currentUserService.getCurrentCompanyId());
    }

    @Transactional(readOnly = true)
    public List<CategoryResponse> findAllByCompanyId(Long companyId) {
        return categoryRepository
                .findAllByCompanyIdAndActiveTrueOrderByNameAsc(companyId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public CategoryResponse findById(Long id) {
        Category category = findActiveCategoryById(id);

        return toResponse(category);
    }

    @Transactional
    public CategoryResponse update(Long id, CategoryRequest request) {
        Long companyId = currentUserService.getCurrentCompanyId();

        Category category = lockActiveCategory(id);

        if (categoryRepository.existsByNormalizedName(companyId, request.name(), id)) {
            throw new BusinessException("Já existe uma categoria com esse nome");
        }

        category.setName(request.name());
        category.setDescription(request.description());
        category.setImageUrl(normalizeOptionalImageUrl(request.imageUrl()));
        category.setUpdatedAt(LocalDateTime.now());

        Category updatedCategory = categoryRepository.save(category);

        return toResponse(updatedCategory);
    }

    @Transactional
    public void delete(Long id) {
        Category category = lockActiveCategory(id);
        if (categoryRepository.hasLinkedProducts(category.getCompany().getId(), id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Não é possível inativar a categoria porque ela possui produtos vinculados.");
        }

        category.setActive(false);
        category.setUpdatedAt(LocalDateTime.now());

        categoryRepository.save(category);
    }

    public Category lockActiveCategory(Long id) {
        return lockActiveCategoryInCompany(currentUserService.getCurrentCompanyId(), id);
    }

    public Category lockActiveCategoryInCompany(Long companyId, Long id) {
        return categoryRepository.findOneByIdAndCompanyIdAndActiveTrue(id, companyId)
                .orElseThrow(() -> new NotFoundException("Categoria não encontrada"));
    }

    private Category findActiveCategoryById(Long id) {
        Long companyId = currentUserService.getCurrentCompanyId();

        return categoryRepository
                .findByIdAndCompanyIdAndActiveTrue(id, companyId)
                .orElseThrow(() ->
                        new NotFoundException("Categoria não encontrada")
                );
    }

    @Transactional(readOnly = true)
    public List<CategoryDropdownResponse> findAllDropdown() {
        Long companyId = currentUserService.getCurrentCompanyId();

        return categoryRepository
                .findAllByCompanyIdOrderByNameAsc(companyId)
                .stream()
                .map(category -> new CategoryDropdownResponse(
                        category.getId(),
                        category.getName(),
                        category.getActive()
                ))
                .toList();
    }

    public Category findByCategoryId(Long id) {
        Long companyId = currentUserService.getCurrentCompanyId();

        return categoryRepository
                .findByIdAndCompanyId(id, companyId)
                .orElseThrow(() ->
                        new NotFoundException("Categoria não encontrada")
                );
    }

    private String normalizeOptionalImageUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        String trimmed = rawUrl.trim();
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null || uri.getHost().isBlank()) {
                throw new BusinessException("URL de imagem inválida. Utilize um endereço http:// ou https://.");
            }
            return trimmed;
        } catch (IllegalArgumentException ex) {
            throw new BusinessException("URL de imagem inválida.");
        }
    }

    private CategoryResponse toResponse(Category category) {
        return new CategoryResponse(
                category.getId(),
                category.getName(),
                category.getDescription(),
                category.getImageUrl(),
                category.getActive(),
                category.getSource(),
                category.getCreatedAt(),
                category.getUpdatedAt()
        );
    }
}
