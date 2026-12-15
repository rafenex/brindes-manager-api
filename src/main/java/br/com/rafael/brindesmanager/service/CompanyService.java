package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.UpdateCompanyRequest;
import br.com.rafael.brindesmanager.dto.response.CompanyResponse;
import br.com.rafael.brindesmanager.entity.Company;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.net.URI;
import java.util.List;

@Service
@RequiredArgsConstructor
public class CompanyService {

    private final CompanyRepository companyRepository;
    private final CurrentUserService currentUserService;
    private final ImageStorageService imageStorageService;

    @Transactional(readOnly = true)
    public CompanyResponse findCurrentCompany() {
        Company company = getCurrentCompany();
        return toResponse(company);
    }

    @Transactional
    public CompanyResponse update(UpdateCompanyRequest request) {
        Company company = getCurrentCompany();

        company.setName(request.name());
        company.setAddress(request.address());
        company.setEmail(request.email());
        company.setPhone(request.phone());
        if (request.publicPrimaryColor() != null) {
            if (request.publicPrimaryColor().isBlank()) {
                company.setPublicPrimaryColor(null);
            } else {
                String normalizedColor = PublicDomainNormalizer.normalizeHexColor(request.publicPrimaryColor());
                if (normalizedColor == null) {
                    throw new BusinessException("Cor principal inválida. Utilize o formato hexadecimal #RRGGBB (ex.: #1E3A8A).");
                }
                company.setPublicPrimaryColor(normalizedColor);
            }
        }
        if (request.publicTagline() != null) {
            String trimmedTagline = request.publicTagline().trim();
            company.setPublicTagline(trimmedTagline.isEmpty() ? null : trimmedTagline);
        }

        Company updatedCompany = companyRepository.save(company);
        return toResponse(updatedCompany);
    }

    @Transactional
    public CompanyResponse updateLogoUrl(String rawLogoUrl) {
        String normalized = normalizeOptionalUrl(rawLogoUrl);
        if (normalized == null) {
            throw new BusinessException("Informe uma URL válida para o logo da empresa.");
        }

        Company company = getCurrentCompany();
        String previousLogoUrl = company.getLogoUrl();

        company.setLogoUrl(normalized);
        company.setLogo(null);
        company.setLogoContentType(null);
        Company saved = companyRepository.save(company);

        if (previousLogoUrl != null && !previousLogoUrl.equals(normalized)) {
            imageStorageService.scheduleCleanupAfterCommit(company.getId(), List.of(previousLogoUrl));
        }

        return toResponse(saved);
    }

    @Transactional
    public CompanyResponse updateLogo(MultipartFile file) {
        Company company = getCurrentCompany();
        String previousLogoUrl = company.getLogoUrl();

        var uploaded = imageStorageService.upload(company.getId(), file);
        company.setLogoUrl(uploaded.url());
        company.setLogo(null);
        company.setLogoContentType(null);
        Company saved = companyRepository.save(company);

        if (previousLogoUrl != null && !previousLogoUrl.equals(uploaded.url())) {
            imageStorageService.scheduleCleanupAfterCommit(company.getId(), List.of(previousLogoUrl));
        }

        return toResponse(saved);
    }

    @Transactional
    public void deleteLogo() {
        Company company = getCurrentCompany();
        String previousLogoUrl = company.getLogoUrl();

        company.setLogoUrl(null);
        company.setLogo(null);
        company.setLogoContentType(null);
        companyRepository.save(company);

        if (previousLogoUrl != null && !previousLogoUrl.isBlank()) {
            imageStorageService.scheduleCleanupAfterCommit(company.getId(), List.of(previousLogoUrl));
        }
    }

    private Company getCurrentCompany() {
        return currentUserService
                .getCurrentUser()
                .getCompany();
    }

    private String normalizeOptionalUrl(String rawUrl) {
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

    private CompanyResponse toResponse(Company company) {
        String logoUrl = company.getLogoUrl();
        boolean hasLogo = logoUrl != null && !logoUrl.isBlank();
        return new CompanyResponse(
                company.getId(),
                company.getName(),
                company.getAddress(),
                company.getEmail(),
                company.getPhone(),
                hasLogo,
                logoUrl,
                company.getPublicDomain(),
                company.getPublicPrimaryColor(),
                company.getPublicTagline()
        );
    }
}
