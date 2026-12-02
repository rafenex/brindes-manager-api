package br.com.rafael.brindesmanager.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "catalog_company_variants")
@IdClass(CatalogCompanyVariantId.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CatalogCompanyVariant {

    @Id
    @Column(name = "company_id")
    private Long companyId;

    @Id
    @Column(name = "variant_id")
    private Long variantId;

    @Column(name = "supplier_id")
    private Long supplierId;

    @Column(name = "source_price", precision = 12, scale = 2)
    private BigDecimal sourcePrice;

    @Column(name = "sale_price", precision = 18, scale = 2)
    private BigDecimal salePrice;

    @Column(name = "source_stock")
    private Long sourceStock;

    @Column(name = "stock_reported_in_latest", nullable = false)
    private Boolean stockReportedInLatest;

    @Column(name = "confirmation_status", nullable = false, length = 20)
    private String confirmationStatus;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @PrePersist
    public void prePersist() {
        if (this.stockReportedInLatest == null) {
            this.stockReportedInLatest = false;
        }
        if (this.confirmationStatus == null) {
            this.confirmationStatus = "PRESENT";
        }
        this.createdAt = LocalDateTime.now();
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = LocalDateTime.now();
    }
}
