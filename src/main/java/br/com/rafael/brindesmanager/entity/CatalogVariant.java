package br.com.rafael.brindesmanager.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

@Entity
@Table(name = "catalog_variants")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CatalogVariant {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false)
    private CatalogProduct product;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_company_id")
    private Company ownerCompany;

    @Column(columnDefinition = "text")
    private String reference;

    @Column(name = "external_code", columnDefinition = "text")
    private String externalCode;

    @Column(columnDefinition = "text")
    private String name;

    @Column(columnDefinition = "text")
    private String description;

    @Column(name = "primary_color", columnDefinition = "text")
    private String primaryColor;

    @Column(name = "secondary_color", columnDefinition = "text")
    private String secondaryColor;

    @Column(name = "source_category", columnDefinition = "text")
    private String sourceCategory;

    @Column(name = "source_subcategory", columnDefinition = "text")
    private String sourceSubcategory;

    @Column(name = "image_url", columnDefinition = "text")
    private String imageUrl;

    private BigDecimal height;

    private BigDecimal width;

    private BigDecimal depth;

    @Column(nullable = false)
    private Boolean active;

    @Column(name = "legacy_product_id")
    private Long legacyProductId;

    @Column(nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    private OffsetDateTime updatedAt;

    @PrePersist
    public void prePersist() {
        if (this.active == null) {
            this.active = true;
        }
        this.createdAt = OffsetDateTime.now();
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = OffsetDateTime.now();
    }
}
