package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.enums.UserRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/**
 * Local-only email sender that skips external email dispatch (Resend) so companies and admin/user
 * invitations can be created and activated offline via the invitation link displayed in the UI.
 * All non-local environments continue using {@link ResendEmailSender}.
 */
@Service
@Profile("local")
@Primary
public class LocalEmailSender implements EmailSender {

    private static final Logger log = LoggerFactory.getLogger(LocalEmailSender.class);

    @Override
    public void sendPasswordResetEmail(String recipientEmail, String link) {
        log.info("[LOCAL] Envio de recuperação desativado.");
    }

    @Override
    public void sendInvitationEmail(String recipientEmail, String companyName, UserRole role, String invitationLink) {
        log.info("[LOCAL] Convite gerado sem envio externo de e-mail | empresa='{}' | perfil={} | destinatario={} | link={}",
                companyName, role, recipientEmail, invitationLink);
    }
}
