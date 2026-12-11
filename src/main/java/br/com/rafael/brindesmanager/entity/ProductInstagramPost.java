package br.com.rafael.brindesmanager.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

@Entity
@Table(name = "product_instagram_posts")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProductInstagramPost {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "company_id", nullable = false)
    private Long companyId;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Column(name = "stored_image_id")
    private Long storedImageId;

    @Column(name = "image_url", nullable = false, columnDefinition = "text")
    private String imageUrl;

    @Column(nullable = false, columnDefinition = "text")
    private String caption;

    @Column(name = "scenario_id")
    private Long scenarioId;

    @Column(name = "scenario_name_snapshot", nullable = false, length = 120)
    private String scenarioNameSnapshot;

    @Column(name = "reference_image_url", nullable = false, columnDefinition = "text")
    private String referenceImageUrl;

    @Column(name = "post_details", columnDefinition = "text")
    private String postDetails;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @PrePersist
    public void prePersist() {
        if (this.caption == null) {
            this.caption = "";
        }
        if (this.createdAt == null) {
            this.createdAt = OffsetDateTime.now();
        }
    }
}
