package br.com.rafael.brindesmanager.entity;

import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.io.Serializable;

@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode
public class CatalogProductShareId implements Serializable {
    private Long productId;
    private Long companyId;
}
