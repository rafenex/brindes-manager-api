package br.com.rafael.brindesmanager.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

@Entity
@Table(name = "catalog_products")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CatalogProduct {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_company_id")
    private Company ownerCompany;

    @Column(nullable = false, length = 10)
    private String source;

    @Column(nullable = false, columnDefinition = "text")
    private String reference;

    @Column(columnDefinition = "text")
    private String name;

    @Column(columnDefinition = "text")
    private String description;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "category_id")
    private Category category;

    @Column(nullable = false)
    private Boolean active;

    @Column(name = "sharing_scope", nullable = false, length = 16)
    private String sharingScope;

    @Column(name = "shared_name", columnDefinition = "text")
    private String sharedName;

    @Column(name = "shared_description", columnDefinition = "text")
    private String sharedDescription;

    @Column(nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    private OffsetDateTime updatedAt;

    @PrePersist
    public void prePersist() {
        if (this.active == null) {
            this.active = true;
        }
        if (this.sharingScope == null) {
            this.sharingScope = "XBZ".equals(this.source) ? "SHARED" : "EXCLUSIVE";
        }
        this.createdAt = OffsetDateTime.now();
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = OffsetDateTime.now();
    }
}
