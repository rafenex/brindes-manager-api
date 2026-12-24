package br.com.rafael.brindesmanager.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

@Entity
@Table(name = "catalog_product_shares")
@IdClass(CatalogProductShareId.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CatalogProductShare {

    @Id
    @Column(name = "product_id")
    private Long productId;

    @Id
    @Column(name = "company_id")
    private Long companyId;

    @Column(name = "source_company_id")
    private Long sourceCompanyId;

    @Column(name = "granted_by_user_id")
    private Long grantedByUserId;

    @Column(nullable = false)
    private Boolean active;

    @Column(name = "granted_at", nullable = false)
    private OffsetDateTime grantedAt;

    @Column(name = "revoked_at")
    private OffsetDateTime revokedAt;

    @PrePersist
    public void prePersist() {
        if (this.active == null) {
            this.active = true;
        }
        if (this.grantedAt == null) {
            this.grantedAt = OffsetDateTime.now();
        }
    }
}
