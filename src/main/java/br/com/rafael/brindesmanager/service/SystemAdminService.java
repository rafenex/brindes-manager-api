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

        Company company = companyRepository.save(Company.builder()
                .name(request.companyName().trim())
                .build());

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

    private SystemCompanyResponse toCompanyResponse(Company company, LocalDateTime now) {
        long userCount = appUserRepository.countByCompanyIdAndDeletedAtIsNull(company.getId());
        long pendingAdminInvites = invitationRepository.countByCompanyIdAndRoleAndStatusAndExpiresAtAfter(
                company.getId(), UserRole.ADMIN, InvitationStatus.PENDING, now);
        return new SystemCompanyResponse(
                company.getId(),
                company.getName(),
                userCount,
                pendingAdminInvites,
                company.getCreatedAt()
        );
    }
}
