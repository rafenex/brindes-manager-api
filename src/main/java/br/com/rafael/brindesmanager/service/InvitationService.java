package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.AcceptInvitationRequest;
import br.com.rafael.brindesmanager.dto.response.AcceptInvitationResponse;
import br.com.rafael.brindesmanager.dto.response.InvitationMetadataResponse;
import br.com.rafael.brindesmanager.dto.response.InvitationResponse;
import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.entity.Company;
import br.com.rafael.brindesmanager.entity.UserInvitation;
import br.com.rafael.brindesmanager.enums.InvitationStatus;
import br.com.rafael.brindesmanager.enums.UserRole;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import br.com.rafael.brindesmanager.repository.UserInvitationRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

@Service
public class InvitationService {

    public static final Duration INVITATION_TTL = Duration.ofHours(24);
    public static final Duration RESEND_COOLDOWN = Duration.ofSeconds(60);
    public static final int MAX_SENDS_PER_24H = 5;

    private final UserInvitationRepository invitationRepository;
    private final AppUserRepository appUserRepository;
    private final PasswordEncoder passwordEncoder;
    private final EmailSender emailSender;
    private final String frontendBaseUrl;
    private final boolean exposeLinkInResponse;
    private final SecureRandom secureRandom = new SecureRandom();

    public InvitationService(
            UserInvitationRepository invitationRepository,
            AppUserRepository appUserRepository,
            PasswordEncoder passwordEncoder,
            EmailSender emailSender,
            @Value("${app.frontend.base-url:http://localhost:4200}") String frontendBaseUrl,
            @Value("${app.invitations.expose-link-in-response:false}") boolean exposeLinkInResponse) {
        this.invitationRepository = invitationRepository;
        this.appUserRepository = appUserRepository;
        this.passwordEncoder = passwordEncoder;
        this.emailSender = emailSender;
        this.frontendBaseUrl = frontendBaseUrl;
        this.exposeLinkInResponse = exposeLinkInResponse;
    }

    @Transactional
    public InvitationResponse createInvitation(AppUser actor, Company targetCompany, String rawEmail, UserRole targetRole) {
        if (targetRole == UserRole.SUPER_ADMIN || targetRole == null) {
            throw new AccessDeniedException("Não é permitido emitir convite para este perfil");
        }
        if (targetRole == UserRole.ADMIN && actor.getRole() != UserRole.SUPER_ADMIN) {
            throw new AccessDeniedException("Somente o SUPER_ADMIN pode convidar administradores");
        }
        if (targetRole == UserRole.USER && actor.getRole() != UserRole.ADMIN && actor.getRole() != UserRole.SUPER_ADMIN) {
            throw new AccessDeniedException("Apenas administradores podem convidar usuários");
        }

        String normalizedEmail = normalizeEmail(rawEmail);
        if (appUserRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new BusinessException("Já existe um usuário com esse e-mail");
        }

        LocalDateTime now = LocalDateTime.now();
        enforceRateLimits(normalizedEmail, now);
        revokePendingInvitations(normalizedEmail, now);

        String rawToken = generateRawToken();
        UserInvitation invitation = UserInvitation.builder()
                .email(normalizedEmail)
                .company(targetCompany)
                .role(targetRole)
                .tokenHash(hashToken(rawToken))
                .status(InvitationStatus.PENDING)
                .invitedBy(actor)
                .createdAt(now)
                .expiresAt(now.plus(INVITATION_TTL))
                .build();

        UserInvitation saved = invitationRepository.save(invitation);
        String link = buildInvitationLink(rawToken);
        emailSender.sendInvitationEmail(normalizedEmail, targetCompany.getName(), targetRole, link);
        return toResponse(saved, now, exposeLinkInResponse ? link : null);
    }

    @Transactional
    public InvitationResponse resendInvitation(AppUser actor, Long invitationId, boolean systemAdminScope) {
        UserInvitation existing = invitationRepository.findWithCompanyById(invitationId)
                .orElseThrow(() -> new NotFoundException("Convite não encontrado"));

        if (systemAdminScope) {
            if (actor.getRole() != UserRole.SUPER_ADMIN) {
                throw new AccessDeniedException("Somente o SUPER_ADMIN pode reenviar convites de administração");
            }
            if (existing.getRole() != UserRole.ADMIN) {
                throw new BusinessException("Somente convites de administrador podem ser reenviados por esta área");
            }
        } else {
            if (actor.getRole() != UserRole.ADMIN && actor.getRole() != UserRole.SUPER_ADMIN) {
                throw new AccessDeniedException("Apenas administradores podem reenviar convites");
            }
            if (!existing.getCompany().getId().equals(actor.getCompany().getId()) || existing.getRole() != UserRole.USER) {
                throw new AccessDeniedException("Você não tem permissão para reenviar este convite");
            }
        }

        if (existing.getStatus() == InvitationStatus.ACCEPTED) {
            throw new BusinessException("Este convite já foi aceito");
        }

        return createInvitation(actor, existing.getCompany(), existing.getEmail(), existing.getRole());
    }

    @Transactional(readOnly = true)
    public List<InvitationResponse> listCompanyUserInvitations(Long companyId) {
        LocalDateTime now = LocalDateTime.now();
        return invitationRepository.findAllByCompanyIdAndRoleOrderByCreatedAtDesc(companyId, UserRole.USER)
                .stream()
                .map(inv -> toResponse(inv, now))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<InvitationResponse> listAllAdminInvitations() {
        LocalDateTime now = LocalDateTime.now();
        return invitationRepository.findAllByRoleOrderByCreatedAtDesc(UserRole.ADMIN)
                .stream()
                .map(inv -> toResponse(inv, now))
                .toList();
    }

    @Transactional(readOnly = true)
    public InvitationMetadataResponse getInvitationMetadata(String rawToken) {
        UserInvitation invitation = findValidToken(rawToken, false);
        return new InvitationMetadataResponse(
                invitation.getEmail(),
                invitation.getCompany().getName(),
                invitation.getRole().name(),
                invitation.getExpiresAt()
        );
    }

    @Transactional
    public AcceptInvitationResponse acceptInvitation(String rawToken, AcceptInvitationRequest request) {
        if (!request.password().equals(request.confirmPassword())) {
            throw new BusinessException("A confirmação de senha não confere com a senha informada");
        }

        UserInvitation invitation = findValidToken(rawToken, true);
        if (invitation.getRole() == UserRole.SUPER_ADMIN) {
            throw new AccessDeniedException("Perfil inválido para aceite de convite");
        }

        if (appUserRepository.existsByEmailIgnoreCase(invitation.getEmail())) {
            throw new BusinessException("Já existe uma conta cadastrada com este e-mail");
        }

        LocalDateTime now = LocalDateTime.now();
        AppUser newUser = AppUser.builder()
                .name(request.name().trim())
                .email(invitation.getEmail())
                .password(passwordEncoder.encode(request.password()))
                .role(invitation.getRole())
                .active(true)
                .emailConfirmed(true)
                .emailConfirmedAt(now)
                .failedLoginAttempts(0)
                .lockoutLevel(0)
                .company(invitation.getCompany())
                .build();

        AppUser savedUser = appUserRepository.save(newUser);
        invitation.setStatus(InvitationStatus.ACCEPTED);
        invitation.setAcceptedAt(now);
        invitationRepository.save(invitation);

        return new AcceptInvitationResponse(
                savedUser.getId(),
                savedUser.getName(),
                savedUser.getEmail(),
                savedUser.getRole().name(),
                invitation.getCompany().getName()
        );
    }

    private UserInvitation findValidToken(String rawToken, boolean lock) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new BusinessException("Convite inválido ou expirado");
        }
        String tokenHash = hashToken(rawToken.trim());
        UserInvitation invitation = (lock
                ? invitationRepository.findLockedByTokenHash(tokenHash)
                : invitationRepository.findByTokenHash(tokenHash))
                .orElseThrow(() -> new BusinessException("Convite inválido ou expirado"));

        if (invitation.getStatus() == InvitationStatus.ACCEPTED) {
            throw new BusinessException("Este convite já foi utilizado");
        }
        if (invitation.getStatus() == InvitationStatus.REVOKED) {
            throw new BusinessException("Este convite foi substituído por um novo envio");
        }
        if (!invitation.getExpiresAt().isAfter(LocalDateTime.now())) {
            throw new BusinessException("Este convite expirou. Solicite um novo convite ao administrador.");
        }
        return invitation;
    }

    private void enforceRateLimits(String normalizedEmail, LocalDateTime now) {
        invitationRepository.findTopByEmailIgnoreCaseOrderByCreatedAtDesc(normalizedEmail).ifPresent(last -> {
            LocalDateTime nextAllowed = last.getCreatedAt().plus(RESEND_COOLDOWN);
            if (nextAllowed.isAfter(now)) {
                long remainingSeconds = Math.max(1, Duration.between(now, nextAllowed).toSeconds());
                throw new ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "Aguarde " + remainingSeconds + " segundos antes de reenviar um convite para este e-mail."
                );
            }
        });

        long sendsLast24h = invitationRepository.countByEmailIgnoreCaseAndCreatedAtAfter(
                normalizedEmail, now.minusHours(24));
        if (sendsLast24h >= MAX_SENDS_PER_24H) {
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "Limite de 5 envios de convite em 24 horas atingido para este e-mail. Tente novamente mais tarde."
            );
        }
    }

    private void revokePendingInvitations(String normalizedEmail, LocalDateTime now) {
        List<UserInvitation> pending = invitationRepository.findAllByEmailIgnoreCaseAndStatus(
                normalizedEmail, InvitationStatus.PENDING);
        for (UserInvitation inv : pending) {
            inv.setStatus(InvitationStatus.REVOKED);
            inv.setRevokedAt(now);
        }
        if (!pending.isEmpty()) {
            invitationRepository.saveAll(pending);
        }
    }

    private String generateRawToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String hashToken(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private String buildInvitationLink(String rawToken) {
        String base = frontendBaseUrl == null ? "http://localhost:4200" : frontendBaseUrl.trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/convite/" + rawToken;
    }

    private String normalizeEmail(String rawEmail) {
        return rawEmail.trim().toLowerCase(Locale.ROOT);
    }

    private InvitationResponse toResponse(UserInvitation inv, LocalDateTime now) {
        return toResponse(inv, now, null);
    }

    private InvitationResponse toResponse(UserInvitation inv, LocalDateTime now, String invitationLink) {
        boolean expired = inv.getStatus() == InvitationStatus.PENDING && !inv.getExpiresAt().isAfter(now);
        return new InvitationResponse(
                inv.getId(),
                inv.getEmail(),
                inv.getCompany().getId(),
                inv.getCompany().getName(),
                inv.getRole().name(),
                inv.getStatus().name(),
                expired,
                inv.getCreatedAt(),
                inv.getExpiresAt(),
                inv.getAcceptedAt(),
                invitationLink
        );
    }
}
