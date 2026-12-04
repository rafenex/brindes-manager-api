package br.com.rafael.brindesmanager.entity;

import lombok.*;

import java.io.Serializable;
import java.util.Objects;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class CatalogCompanyProductId implements Serializable {

    private Long companyId;
    private Long productId;

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof CatalogCompanyProductId that)) {
            return false;
        }
        return Objects.equals(companyId, that.companyId) && Objects.equals(productId, that.productId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(companyId, productId);
    }
}
