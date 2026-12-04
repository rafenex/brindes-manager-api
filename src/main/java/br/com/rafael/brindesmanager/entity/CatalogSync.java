package br.com.rafael.brindesmanager.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "catalog_syncs")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CatalogSync {

    @Id
    @Column(name = "company_id")
    private Long companyId;

    @Column(name = "supplier_id")
    private Long supplierId;

    @Column(name = "last_success_at")
    private OffsetDateTime lastSuccessAt;

    @Column(name = "last_product_count")
    private Integer lastProductCount;

    @Column(name = "attempt_id")
    private UUID attemptId;

    @Column(name = "attempt_expires_at")
    private OffsetDateTime attemptExpiresAt;
}
