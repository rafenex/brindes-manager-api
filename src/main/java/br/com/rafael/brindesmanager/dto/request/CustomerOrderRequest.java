package br.com.rafael.brindesmanager.dto.request;

import br.com.rafael.brindesmanager.dto.request.CreateCustomerOrderRequest.CategoryDraft;
import br.com.rafael.brindesmanager.dto.request.CreateCustomerOrderRequest.Item;
import br.com.rafael.brindesmanager.dto.request.CreateCustomerOrderRequest.ProductDraft;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

public record CustomerOrderRequest(

        @NotNull(message = "O cliente é obrigatório")
        Long customerId,

        @Size(max = 1000, message = "A observação deve ter no máximo 1000 caracteres")
        String notes,

        @NotEmpty(message = "O pedido deve ter pelo menos um item")
        List<@NotNull @Valid Item> items,
        List<@NotNull @Valid ProductDraft> productDrafts,
        List<@NotNull @Valid CategoryDraft> categoryDrafts
) {
    public CustomerOrderRequest {
        productDrafts = productDrafts == null ? List.of() : productDrafts;
        categoryDrafts = categoryDrafts == null ? List.of() : categoryDrafts;
    }
}
