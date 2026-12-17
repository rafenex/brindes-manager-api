package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.enums.UserRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@Service
public class ResendEmailSender implements EmailSender {

    private static final Logger log = LoggerFactory.getLogger(ResendEmailSender.class);

    private final RestClient resendRestClient;
    private final String apiKey;
    private final String fromAddress;

    public ResendEmailSender(
            @Qualifier("resendRestClient") RestClient resendRestClient,
            @Value("${app.resend.api-key:}") String apiKey,
            @Value("${app.resend.from:Brindes Manager <onboarding@resend.dev>}") String fromAddress) {
        this.resendRestClient = resendRestClient;
        this.apiKey = apiKey;
        this.fromAddress = fromAddress;
    }

    @Override
    public void sendInvitationEmail(String recipientEmail, String companyName, UserRole role, String invitationLink) {
        String roleLabel = role == UserRole.ADMIN ? "Administrador" : "Usuário";
        send(recipientEmail, "Convite para acessar o Brindes Manager — " + companyName,
                buildHtml(companyName, roleLabel, invitationLink));
    }

    @Override
    public void sendPasswordResetEmail(String recipientEmail, String link) {
        send(recipientEmail, "Redefina sua senha do Brindes Manager", """
                <p>Recebemos uma solicitação de recuperação de senha.</p>
                <p><a href="%s">Definir nova senha</a></p>
                <p>Este link é de uso único e expira em 30 minutos.
                Se não fez o pedido, ignore este e-mail.</p>
                """.formatted(escapeHtml(link)));
    }

    private void send(String recipientEmail, String subject, String html) {
        if (apiKey == null || apiKey.isBlank()) {
            log.error("Resend API key is not configured (APP_RESEND_API_KEY). Unable to send email.");
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Serviço de envio de e-mail indisponível no momento. Verifique a configuração de ambiente."
            );
        }

        Map<String, Object> payload = Map.of(
                "from", fromAddress,
                "to", List.of(recipientEmail),
                "subject", subject,
                "html", html
        );

        try {
            resendRestClient.post()
                    .uri("/emails")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey.trim())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException ex) {
            log.error("Falha no envio pelo Resend.");
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Não foi possível enviar o e-mail de convite no momento. Tente novamente em instantes."
            );
        }
    }

    private String buildHtml(String companyName, String roleLabel, String invitationLink) {
        String safeCompany = escapeHtml(companyName);
        String safeRole = escapeHtml(roleLabel);
        String safeLink = escapeHtml(invitationLink);

        return """
                <div style="font-family: Arial, sans-serif; max-width: 560px; margin: 0 auto; color: #1f2937;">
                  <h2 style="color: #111827;">Você foi convidado para o Brindes Manager</h2>
                  <p>Você recebeu um convite individual para confirmar seu e-mail e ativar sua conta na empresa <strong>%s</strong> com o perfil <strong>%s</strong>.</p>
                  <p style="margin: 24px 0;">
                    <a href="%s" style="background-color: #2563eb; color: #ffffff; padding: 12px 20px; border-radius: 6px; text-decoration: none; font-weight: bold;">
                      Confirmar e-mail e concluir cadastro
                    </a>
                  </p>
                  <p style="font-size: 13px; color: #4b5563;">Este link é individual, de uso único e válido por <strong>24 horas</strong>.</p>
                  <p style="font-size: 12px; color: #6b7280; word-break: break-all;">Se o botão não funcionar, copie e cole este endereço no navegador:<br/>%s</p>
                </div>
                """.formatted(safeCompany, safeRole, safeLink, safeLink);
    }

    private String escapeHtml(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
