package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.CreateUserRequest;
import br.com.rafael.brindesmanager.dto.request.InviteUserRequest;
import br.com.rafael.brindesmanager.dto.request.UpdateUserRequest;
import br.com.rafael.brindesmanager.dto.response.InvitationResponse;
import br.com.rafael.brindesmanager.dto.response.UserResponse;
import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.enums.UserRole;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class UserService {

    private final AppUserRepository appUserRepository;
    private final CurrentUserService currentUserService;
    private final InvitationService invitationService;

    public UserResponse create(CreateUserRequest request) {
        throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "Cadastro direto desabilitado. Utilize o envio de convite por e-mail."
        );
    }

    @Transactional
    public InvitationResponse inviteCommonUser(InviteUserRequest request) {
        AppUser actor = currentUserService.getCurrentUser();
        verifyCanManageCompanyUsers(actor);
        return invitationService.createInvitation(actor, actor.getCompany(), request.email(), UserRole.USER);
    }

    @Transactional(readOnly = true)
    public List<InvitationResponse> listCompanyInvitations() {
        AppUser actor = currentUserService.getCurrentUser();
        verifyCanManageCompanyUsers(actor);
        return invitationService.listCompanyUserInvitations(actor.getCompany().getId());
    }

    @Transactional
    public InvitationResponse resendCompanyInvitation(Long invitationId) {
        AppUser actor = currentUserService.getCurrentUser();
        verifyCanManageCompanyUsers(actor);
        return invitationService.resendInvitation(actor, invitationId, false);
    }

    @Transactional(readOnly = true)
    public List<UserResponse> findAll() {
        return appUserRepository
                .findAllByCompanyIdAndDeletedAtIsNullOrderByNameAsc(currentUserService.getCurrentCompanyId())
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public UserResponse findForEdit(Long id) {
        AppUser actor = currentUserService.getCurrentUser();
        verifyAdministrator(actor, id);
        AppUser target = appUserRepository.findByIdAndCompanyIdAndDeletedAtIsNull(id, actor.getCompany().getId())
                .orElseThrow(() -> new NotFoundException("Conta de usuário indisponível"));
        verifyTargetNotProtectedFromActor(actor, target);
        return toResponse(target);
    }

    @Transactional
    public UserResponse update(Long id, UpdateUserRequest request) {
        AppUser target = lockTarget(id);
        if (appUserRepository.existsByEmailIgnoreCaseAndIdNot(request.email(), id)) {
            throw new BusinessException("Já existe um usuário com esse e-mail");
        }
        target.setName(request.name());
        target.setEmail(request.email());
        target.setUpdatedAt(LocalDateTime.now());
        return toResponse(target);
    }

    @Transactional
    public void delete(Long id) {
        AppUser target = lockTarget(id);
        LocalDateTime deletedAt = LocalDateTime.now();
        target.setDeletedAt(deletedAt);
        target.setActive(false);
        target.setUpdatedAt(deletedAt);
    }

    private AppUser lockTarget(Long id) {
        var principal = currentUserService.getAuthenticatedPrincipal();
        verifyAdministrator(principal.getUser(), id);

        List<AppUser> locked = appUserRepository.lockForManagement(principal.getCompanyId(), principal.getId(), id);
        AppUser actor = locked.stream()
                .filter(user -> user.getId().equals(principal.getId()))
                .findFirst()
                .orElseThrow(() -> new AccessDeniedException("Acesso à gestão de usuários negado"));
        verifyAdministrator(actor, id);

        AppUser target = locked.stream()
                .filter(user -> user.getId().equals(id) && user.getDeletedAt() == null)
                .findFirst()
                .orElseThrow(() -> new NotFoundException("Conta de usuário indisponível"));
        verifyTargetNotProtectedFromActor(actor, target);
        return target;
    }

    private void verifyCanManageCompanyUsers(AppUser actor) {
        if (!Boolean.TRUE.equals(actor.getActive())
                || (actor.getRole() != UserRole.ADMIN && actor.getRole() != UserRole.SUPER_ADMIN)) {
            throw new AccessDeniedException("Acesso à gestão de usuários negado");
        }
    }

    private void verifyAdministrator(AppUser actor, Long targetId) {
        verifyCanManageCompanyUsers(actor);
        if (actor.getId().equals(targetId)) {
            throw new AccessDeniedException("Acesso à gestão desta conta negado");
        }
    }

    private void verifyTargetNotProtectedFromActor(AppUser actor, AppUser target) {
        if (target.getRole() == UserRole.SUPER_ADMIN && actor.getRole() != UserRole.SUPER_ADMIN) {
            throw new AccessDeniedException("Não é permitido alterar ou excluir uma conta SUPER_ADMIN");
        }
    }

    private UserResponse toResponse(AppUser user) {
        return new UserResponse(
                user.getId(),
                user.getName(),
                user.getEmail(),
                user.getRole().name(),
                user.getActive()
        );
    }
}
