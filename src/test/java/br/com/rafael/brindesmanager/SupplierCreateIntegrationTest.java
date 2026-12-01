package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.SupplierResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SupplierCreateIntegrationTest extends SupplierIntegrationSupport {

    @Test
    void createsBothTypesWithMinimalFieldsForBothProfiles() {
        for (var user : List.of(register(), asRegularUser(register()))) {
            for (String type : List.of("MANUAL", "XBZ")) {
                var result = call(user, HttpMethod.POST, PATH, request("Fornecedor " + type, type), SupplierResponse.class);
                assertThat(result.getStatusCode()).isEqualTo(HttpStatus.CREATED);
                var supplier = result.getBody();
                assertThat(supplier.integrationType().name()).isEqualTo(type);
                assertThat(supplier.active()).isTrue();
                assertThat(supplier.createdAt()).isNotNull();
                assertThat(supplier.updatedAt()).isNull();
                assertThat(supplier.cnpj()).isNull();
                assertThat(jdbc.queryForObject("select company_id from suppliers where id = ?", Long.class, supplier.id()))
                        .isEqualTo(company(user));
            }
        }
    }

    @Test
    void persistsOptionalFieldsAndRejectsInvalidOrConflictingCreates() {
        var owner = register();
        var result = call(owner, HttpMethod.POST, PATH, Map.of(
                "name", "Fornecedor", "integrationType", "XBZ", "cnpj", "001234",
                "phone", "123", "email", "a@example.test", "website", "https://example.test", "notes", "Anotação"),
                SupplierResponse.class);
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var supplier = call(owner, HttpMethod.GET, PATH + "/" + result.getBody().id(), null, SupplierResponse.class).getBody();
        assertThat(List.of(supplier.cnpj(), supplier.phone(), supplier.email(), supplier.website(), supplier.notes()))
                .containsExactly("001234", "123", "a@example.test", "https://example.test", "Anotação");

        for (var invalid : List.of(request("  ", "MANUAL"), request("Nome", "OUTRO"),
                Map.of("name", "Sem tipo"), Map.of("integrationType", "MANUAL"))) {
            assertThat(call(owner, HttpMethod.POST, PATH, invalid, String.class).getStatusCode())
                    .isEqualTo(HttpStatus.BAD_REQUEST);
        }
        var conflict = call(owner, HttpMethod.POST, PATH, request("Duplicado", "XBZ"), String.class);
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflict.getBody()).contains("Já existe um fornecedor XBZ ativo nesta empresa");
        assertThat(jdbc.queryForObject("select count(*) from suppliers where company_id = ?", Long.class, company(owner)))
                .isEqualTo(1L);
    }
}
