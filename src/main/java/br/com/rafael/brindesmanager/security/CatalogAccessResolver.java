package br.com.rafael.brindesmanager.security;

import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.enums.UserRole;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Resolve o companyId efetivo para endpoints de catalogo/produtos que suportam
 * o seletor de empresa de origem exclusivo do SUPER_ADMIN (C01),
 * sem alterar o contexto global de autenticacao nem afetar os demais modulos.
 */
@Service
@RequiredArgsConstructor
public class CatalogAccessResolver {

    private final CurrentUserService currentUserService;
    private final CompanyRepository companyRepository;

    public boolean isSuperAdmin() {
        return currentUserService.getCurrentUser().getRole() == UserRole.SUPER_ADMIN;
    }

    public AppUser requireSuperAdmin() {
        AppUser user = currentUserService.getCurrentUser();
        if (user.getRole() != UserRole.SUPER_ADMIN) {
            throw new AccessDeniedException("Apenas SUPER_ADMIN pode realizar esta operação");
        }
        return user;
    }

    public Long resolveCompanyId(Long requestedCompanyId) {
        AppUser user = currentUserService.getCurrentUser();
        Long ownCompanyId = user.getCompany().getId();
        if (requestedCompanyId == null || requestedCompanyId.equals(ownCompanyId)) {
            return ownCompanyId;
        }
        if (user.getRole() != UserRole.SUPER_ADMIN) {
            throw new AccessDeniedException("Acesso não autorizado aos dados de outra empresa");
        }
        companyRepository.findByIdAndActiveTrue(requestedCompanyId)
                .orElseThrow(() -> new NotFoundException("Empresa não encontrada"));
        return requestedCompanyId;
    }
}
