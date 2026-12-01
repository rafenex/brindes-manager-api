package br.com.rafael.brindesmanager.dto.request;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.AssertTrue;

public record UpdateSupplierStatusRequest(JsonNode active) {

    @AssertTrue(message = "Informe a situação com um valor booleano")
    public boolean isActiveValid() {
        return active != null && active.isBoolean();
    }
}
