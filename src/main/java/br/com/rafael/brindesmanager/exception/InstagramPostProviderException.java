package br.com.rafael.brindesmanager.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public class InstagramPostProviderException extends ResponseStatusException {

    private final String errorCode;

    public InstagramPostProviderException(HttpStatus status, String errorCode, String reason) {
        super(status, reason);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public static InstagramPostProviderException freeQuotaExceeded(String providerMessage) {
        return new InstagramPostProviderException(
                HttpStatus.TOO_MANY_REQUESTS,
                "PROVIDER_FREE_QUOTA_EXCEEDED",
                providerMessage != null && !providerMessage.isBlank()
                        ? providerMessage
                        : "A franquia gratuita do provedor de geração de imagens foi atingida no momento. A geração paga está desativada."
        );
    }

    public static InstagramPostProviderException unavailable(String errorCode, String message) {
        return new InstagramPostProviderException(HttpStatus.BAD_GATEWAY, errorCode, message);
    }
}
