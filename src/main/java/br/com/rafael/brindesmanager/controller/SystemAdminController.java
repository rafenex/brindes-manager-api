package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.request.CreateCompanyWithAdminInviteRequest;
import br.com.rafael.brindesmanager.dto.request.InviteUserRequest;
import br.com.rafael.brindesmanager.dto.response.CompanyWithInviteResponse;
import br.com.rafael.brindesmanager.dto.response.InvitationResponse;
import br.com.rafael.brindesmanager.dto.response.SystemCompanyResponse;
import br.com.rafael.brindesmanager.service.SystemAdminService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/system-admin")
@RequiredArgsConstructor
public class SystemAdminController {

    private final SystemAdminService systemAdminService;

    @GetMapping("/companies")
    public List<SystemCompanyResponse> listCompanies() {
        return systemAdminService.listCompanies();
    }

    @PostMapping("/companies")
    @ResponseStatus(HttpStatus.CREATED)
    public CompanyWithInviteResponse createCompanyAndInviteAdmin(
            @RequestBody @Valid CreateCompanyWithAdminInviteRequest request) {
        return systemAdminService.createCompanyAndInviteAdmin(request);
    }

    @GetMapping("/invitations")
    public List<InvitationResponse> listAdminInvitations() {
        return systemAdminService.listAdminInvitations();
    }

    @PostMapping("/companies/{companyId}/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    public InvitationResponse inviteAdminForCompany(
            @PathVariable Long companyId,
            @RequestBody @Valid InviteUserRequest request) {
        return systemAdminService.inviteAdminForCompany(companyId, request);
    }

    public record UpdateCompanyCodeRequest(String code) {}
    public record UpdatePublicDomainRequest(String publicDomain) {}

    @PatchMapping("/companies/{companyId}/code")
    public SystemCompanyResponse updateCompanyCode(
            @PathVariable Long companyId,
            @RequestBody UpdateCompanyCodeRequest request) {
        return systemAdminService.updateCompanyCode(companyId, request == null ? null : request.code());
    }

    @PatchMapping("/companies/{companyId}/public-domain")
    public SystemCompanyResponse updatePublicDomain(
            @PathVariable Long companyId,
            @RequestBody UpdatePublicDomainRequest request) {
        return systemAdminService.updatePublicDomain(companyId, request == null ? null : request.publicDomain());
    }

    @PostMapping("/invitations/{id}/resend")
    public InvitationResponse resendAdminInvitation(@PathVariable Long id) {
        return systemAdminService.resendAdminInvitation(id);
    }
}
