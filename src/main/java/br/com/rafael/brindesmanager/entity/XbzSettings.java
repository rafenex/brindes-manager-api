package br.com.rafael.brindesmanager.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "xbz_settings")
@Getter
@NoArgsConstructor
public class XbzSettings {

    @Id
    private Long supplierId;

    @Column(nullable = false, updatable = false)
    private Long companyId;

    @Column(nullable = false, columnDefinition = "text")
    private String authenticationCnpj;

    @Column(nullable = false, columnDefinition = "text")
    private String token;

    @Column(nullable = false)
    private Instant updatedAt;

    public XbzSettings(Long supplierId, Long companyId) {
        this.supplierId = supplierId;
        this.companyId = companyId;
    }

    public void update(String encryptedCnpj, String encryptedToken, Instant now) {
        authenticationCnpj = encryptedCnpj;
        token = encryptedToken;
        updatedAt = now;
    }
}
