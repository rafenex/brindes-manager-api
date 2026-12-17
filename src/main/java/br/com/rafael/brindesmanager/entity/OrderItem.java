package br.com.rafael.brindesmanager.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Entity
@Table(name = "order_items")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OrderItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "order_id", nullable = false)
    private CustomerOrder order;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "catalog_variant_id", nullable = false)
    private CatalogVariant catalogVariant;

    @Column(name = "product_reference", columnDefinition = "text")
    private String productReference;

    @Column(name = "product_name", columnDefinition = "text")
    private String productName;

    @Column(nullable = false)
    private Integer quantity;

    @Column(name = "unit_price", precision = 18, scale = 2)
    private BigDecimal unitPrice;

    @Column(name = "total_price", precision = 28, scale = 2)
    private BigDecimal totalPrice;

    @Column(name = "custom_description", length = 500)
    private String customDescription;

    @Column(name = "composed_image_url", columnDefinition = "text")
    private String composedImageUrl;

    @Column(name = "logo_image_url", columnDefinition = "text")
    private String logoImageUrl;

    @Column(name = "logo_pos_x")
    private Double logoPosX;

    @Column(name = "logo_pos_y")
    private Double logoPosY;

    @Column(name = "logo_scale")
    private Double logoScale;

    @Column(name = "logo_rotation")
    private Double logoRotation;

    @Builder.Default
    @Column(name = "logo_remove_white_bg", nullable = false)
    private Boolean logoRemoveWhiteBg = Boolean.FALSE;

    @Builder.Default
    @Column(name = "logo_white_bg_mode", nullable = false, length = 20)
    private String logoWhiteBgMode = "NONE";

    @Column(name = "custom_texts", columnDefinition = "text")
    private String customTextsJson;

    @Column(name = "customization_elements", columnDefinition = "text")
    private String customizationElementsJson;

    @Builder.Default
    @Column(name = "product_rotation", nullable = false)
    private Integer productRotation = 0;

    @Builder.Default
    @OneToMany(mappedBy = "orderItem", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("sortOrder ASC, id ASC")
    private List<OrderItemOption> quantityOptions = new ArrayList<>();

    public void addQuantityOption(OrderItemOption option) {
        if (this.quantityOptions == null) {
            this.quantityOptions = new ArrayList<>();
        }
        option.setOrderItem(this);
        this.quantityOptions.add(option);
    }

    public boolean hasMultipleOptions() {
        return quantityOptions != null && quantityOptions.size() > 1;
    }

    public Optional<OrderItemOption> findSelectedOption() {
        if (quantityOptions == null) {
            return Optional.empty();
        }
        return quantityOptions.stream()
                .filter(OrderItemOption::isSelectedOption)
                .findFirst();
    }
}
