package br.com.rafael.brindesmanager.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "companies")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Company {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 150)
    private String name;

    @Column(length = 32)
    private String code;

    @Column(name = "public_domain", length = 255)
    private String publicDomain;

    @Column(name = "public_primary_color", length = 7)
    private String publicPrimaryColor;

    @Column(name = "public_secondary_color", length = 7)
    private String publicSecondaryColor;

    @Column(name = "public_tagline", length = 160)
    private String publicTagline;

    @Column(name = "public_whatsapp", length = 30)
    private String publicWhatsapp;

    @Column(name = "public_instagram_url", length = 255)
    private String publicInstagramUrl;

    @Column(name = "public_facebook_url", length = 255)
    private String publicFacebookUrl;

    @Column(name = "public_linkedin_url", length = 255)
    private String publicLinkedinUrl;

    @Column(name = "public_website_url", length = 255)
    private String publicWebsiteUrl;

    @Column(name = "public_business_hours", length = 160)
    private String publicBusinessHours;

    @Column(nullable = false)
    private Boolean active;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @Column(length = 255)
    private String address;

    @Column(length = 160)
    private String email;

    @Column(length = 30)
    private String phone;

    @Column(columnDefinition = "bytea")
    private byte[] logo;

    @Column(name = "logo_content_type", length = 100)
    private String logoContentType;

    @Column(name = "logo_url", columnDefinition = "text")
    private String logoUrl;

    @PrePersist
    public void prePersist() {
        this.active = true;
        this.createdAt = LocalDateTime.now();
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = LocalDateTime.now();
    }
}