package br.com.rafael.brindesmanager.entity;

import lombok.*;

import java.io.Serializable;
import java.util.Objects;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class CatalogCompanyVariantId implements Serializable {

    private Long companyId;
    private Long variantId;

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof CatalogCompanyVariantId that)) {
            return false;
        }
        return Objects.equals(companyId, that.companyId) && Objects.equals(variantId, that.variantId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(companyId, variantId);
    }
}
