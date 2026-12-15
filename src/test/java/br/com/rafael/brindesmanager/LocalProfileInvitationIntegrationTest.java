package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.request.AcceptInvitationRequest;
import br.com.rafael.brindesmanager.dto.request.CreateCompanyWithAdminInviteRequest;
import br.com.rafael.brindesmanager.dto.response.CompanyWithInviteResponse;
import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import br.com.rafael.brindesmanager.repository.UserInvitationRepository;
import br.com.rafael.brindesmanager.security.CustomUserDetails;
import br.com.rafael.brindesmanager.service.EmailSender;
import br.com.rafael.brindesmanager.service.InvitationService;
import br.com.rafael.brindesmanager.service.LocalEmailSender;
import br.com.rafael.brindesmanager.service.SystemAdminService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("local")
@TestPropertySource(properties = {
        "spring.datasource.url=${SPRING_DATASOURCE_URL:jdbc:postgresql://localhost:5432/brindesdb}",
        "app.resend.api-key="
})
class LocalProfileInvitationIntegrationTest {

    @Autowired
    private EmailSender emailSender;

    @Autowired
    private SystemAdminService systemAdminService;

    @Autowired
    private InvitationService invitationService;

    @Autowired
    private AppUserRepository appUserRepository;

    @Autowired
    private CompanyRepository companyRepository;

    @Autowired
    private UserInvitationRepository invitationRepository;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void createsCompanyAndAdminInviteWithoutExternalEmailAndAllowsFullActivation() {
        assertThat(emailSender).isInstanceOf(LocalEmailSender.class);

        AppUser superAdmin = appUserRepository.findByEmailIgnoreCase("dvr.rafa@gmail.com")
                .orElseThrow(() -> new AssertionError("SUPER_ADMIN deveria ter sido provisionado automaticamente no perfil local"));

        CustomUserDetails principal = new CustomUserDetails(superAdmin);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        principal,
                        null,
                        principal.getAuthorities()
                )
        );

        String uniqueSuffix = UUID.randomUUID().toString().substring(0, 8);
        String adminEmail = "admin-local-" + uniqueSuffix + "@teste.local";
        Long createdCompanyId = null;

        try {
            CompanyWithInviteResponse created = systemAdminService.createCompanyAndInviteAdmin(
                    new CreateCompanyWithAdminInviteRequest("Empresa Local " + uniqueSuffix, adminEmail)
            );
            createdCompanyId = created.company().id();

            String link = created.invitation().invitationLink();
            assertThat(link).isNotBlank().contains("/convite/");

            String rawToken = link.substring(link.lastIndexOf("/convite/") + "/convite/".length());
            var metadata = invitationService.getInvitationMetadata(rawToken);
            assertThat(metadata.email()).isEqualTo(adminEmail);
            assertThat(metadata.role()).isEqualTo("ADMIN");

            var accepted = invitationService.acceptInvitation(
                    rawToken,
                    new AcceptInvitationRequest("Admin Local", "SenhaForte@123", "SenhaForte@123")
            );
            assertThat(accepted.email()).isEqualTo(adminEmail);

            AppUser activated = appUserRepository.findByEmailIgnoreCase(adminEmail).orElseThrow();
            assertThat(activated.getActive()).isTrue();
            assertThat(activated.getEmailConfirmed()).isTrue();
        } finally {
            SecurityContextHolder.clearContext();
            if (createdCompanyId != null) {
                jdbc.update("delete from user_invitations where company_id = ?", createdCompanyId);
                jdbc.update("delete from app_users where company_id = ?", createdCompanyId);
                jdbc.update("delete from companies where id = ?", createdCompanyId);
            }
        }
    }
}
