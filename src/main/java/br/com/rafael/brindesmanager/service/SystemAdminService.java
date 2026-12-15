package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.CreateCompanyWithAdminInviteRequest;
import br.com.rafael.brindesmanager.dto.request.InviteUserRequest;
import br.com.rafael.brindesmanager.dto.response.CompanyWithInviteResponse;
import br.com.rafael.brindesmanager.dto.response.InvitationResponse;
import br.com.rafael.brindesmanager.dto.response.SystemCompanyResponse;
import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.entity.Company;
import br.com.rafael.brindesmanager.enums.InvitationStatus;
import br.com.rafael.brindesmanager.enums.UserRole;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import br.com.rafael.brindesmanager.repository.UserInvitationRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class SystemAdminService {

    private final CompanyRepository companyRepository;
    private final AppUserRepository appUserRepository;
    private final UserInvitationRepository invitationRepository;
    private final CurrentUserService currentUserService;
    private final InvitationService invitationService;
    private final XbzSupplierBootstrap xbzSupplierBootstrap;

    @Transactional(readOnly = true)
    public List<SystemCompanyResponse> listCompanies() {
        requireSuperAdmin();
        LocalDateTime now = LocalDateTime.now();
        return companyRepository.findAll(Sort.by(Sort.Direction.DESC, "createdAt"))
                .stream()
                .map(company -> toCompanyResponse(company, now))
                .toList();
    }

    @Transactional
    public CompanyWithInviteResponse createCompanyAndInviteAdmin(CreateCompanyWithAdminInviteRequest request) {
        AppUser actor = requireSuperAdmin();

        String normalizedCode = normalizeAndValidateCode(request.companyCode(), null);
        String normalizedDomain = normalizeAndValidatePublicDomain(request.publicDomain(), null);
        Company company = companyRepository.save(Company.builder()
                .name(request.companyName().trim())
                .code(normalizedCode)
                .publicDomain(normalizedDomain)
                .build());
        if (normalizedCode != null) {
            xbzSupplierBootstrap.provisionConfiguredCompanies();
        }

        InvitationResponse invitation = invitationService.createInvitation(
                actor, company, request.adminEmail(), UserRole.ADMIN);

        return new CompanyWithInviteResponse(
                toCompanyResponse(company, LocalDateTime.now()),
                invitation
        );
    }

    @Transactional
    public InvitationResponse inviteAdminForCompany(Long companyId, InviteUserRequest request) {
        AppUser actor = requireSuperAdmin();
        Company company = companyRepository.findById(companyId)
                .orElseThrow(() -> new NotFoundException("Empresa não encontrada"));
        return invitationService.createInvitation(actor, company, request.email(), UserRole.ADMIN);
    }

    @Transactional(readOnly = true)
    public List<InvitationResponse> listAdminInvitations() {
        requireSuperAdmin();
        return invitationService.listAllAdminInvitations();
    }

    @Transactional
    public SystemCompanyResponse updateCompanyCode(Long companyId, String rawCode) {
        requireSuperAdmin();
        Company company = companyRepository.findById(companyId)
                .orElseThrow(() -> new NotFoundException("Empresa não encontrada"));
        String normalizedCode = normalizeAndValidateCode(rawCode, companyId);
        company.setCode(normalizedCode);
        Company saved = companyRepository.save(company);
        if (normalizedCode != null) {
            xbzSupplierBootstrap.provisionConfiguredCompanies();
        }
        return toCompanyResponse(saved, LocalDateTime.now());
    }

    @Transactional
    public SystemCompanyResponse updatePublicDomain(Long companyId, String rawDomain) {
        requireSuperAdmin();
        Company company = companyRepository.findById(companyId)
                .orElseThrow(() -> new NotFoundException("Empresa não encontrada"));
        String normalizedDomain = normalizeAndValidatePublicDomain(rawDomain, companyId);
        company.setPublicDomain(normalizedDomain);
        Company saved = companyRepository.save(company);
        return toCompanyResponse(saved, LocalDateTime.now());
    }

    @Transactional
    public InvitationResponse resendAdminInvitation(Long invitationId) {
        AppUser actor = requireSuperAdmin();
        return invitationService.resendInvitation(actor, invitationId, true);
    }

    private AppUser requireSuperAdmin() {
        AppUser actor = currentUserService.getCurrentUser();
        if (!Boolean.TRUE.equals(actor.getActive()) || actor.getRole() != UserRole.SUPER_ADMIN) {
            throw new AccessDeniedException("Acesso restrito ao SUPER_ADMIN");
        }
        return actor;
    }

    private String normalizeAndValidateCode(String rawCode, Long currentCompanyId) {
        String normalized = CompanyIntegrationEnvResolver.normalizeCode(rawCode);
        if (rawCode != null && !rawCode.isBlank() && normalized == null) {
            throw new BusinessException("Código da empresa inválido. Use de 2 a 32 caracteres (A-Z, 0-9 ou _).");
        }
        if (normalized != null) {
            boolean duplicated = currentCompanyId == null
                    ? companyRepository.existsByCodeIgnoreCase(normalized)
                    : companyRepository.existsByCodeIgnoreCaseAndIdNot(normalized, currentCompanyId);
            if (duplicated) {
                throw new BusinessException("Já existe outra empresa cadastrada com o código " + normalized);
            }
        }
        return normalized;
    }

    private String normalizeAndValidatePublicDomain(String rawDomain, Long currentCompanyId) {
        String normalized = PublicDomainNormalizer.normalizeDomain(rawDomain);
        if (rawDomain != null && !rawDomain.isBlank() && normalized == null) {
            throw new BusinessException("Domínio público inválido. Informe um domínio válido (ex.: dvrbrindes.com.br ou dvr.localhost).");
        }
        if (normalized != null) {
            boolean duplicated = currentCompanyId == null
                    ? companyRepository.existsByPublicDomainIgnoreCase(normalized)
                    : companyRepository.existsByPublicDomainIgnoreCaseAndIdNot(normalized, currentCompanyId);
            if (duplicated) {
                throw new BusinessException("Já existe outra empresa cadastrada com o domínio " + normalized);
            }
        }
        return normalized;
    }

    private SystemCompanyResponse toCompanyResponse(Company company, LocalDateTime now) {
        long userCount = appUserRepository.countByCompanyIdAndDeletedAtIsNull(company.getId());
        long pendingAdminInvites = invitationRepository.countByCompanyIdAndRoleAndStatusAndExpiresAtAfter(
                company.getId(), UserRole.ADMIN, InvitationStatus.PENDING, now);
        return new SystemCompanyResponse(
                company.getId(),
                company.getName(),
                company.getCode(),
                company.getPublicDomain(),
                userCount,
                pendingAdminInvites,
                company.getCreatedAt()
        );
    }
}
