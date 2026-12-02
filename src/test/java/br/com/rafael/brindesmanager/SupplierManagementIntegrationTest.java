package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.SupplierResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SupplierManagementIntegrationTest extends SupplierIntegrationSupport {

    @Test
    void editsAndChangesStatusForBothProfilesPreservingDataAndAudit() {
        for (var user : List.of(register(), asRegularUser(register()))) {
            long id = seed(company(user), "Original", "MANUAL", true);
            jdbc.update("update suppliers set notes = 'Remover' where id = ?", id);
            String path = PATH + "/" + id;
            var original = call(user, HttpMethod.GET, path, null, SupplierResponse.class).getBody();
            var disabledResult = call(user, HttpMethod.PATCH, path + "/status", Map.of("active", false), SupplierResponse.class);
            assertThat(disabledResult.getStatusCode()).isEqualTo(HttpStatus.OK);
            var disabled = disabledResult.getBody();
            assertThat(disabled.active()).isFalse();
            assertThat(disabled.updatedAt()).isNotNull();
            var edited = call(user, HttpMethod.PUT, path, request("Alterado", "MANUAL"), SupplierResponse.class).getBody();
            assertThat(edited.active()).isFalse();
            assertThat(edited.notes()).isNull();
            assertThat(edited.updatedAt()).isAfter(disabled.updatedAt());
            var enabled = call(user, HttpMethod.PATCH, path + "/status", Map.of("active", true), SupplierResponse.class).getBody();
            assertThat(enabled.id()).isEqualTo(id);
            assertThat(enabled.active()).isTrue();
            assertThat(enabled.name()).isEqualTo("Alterado");
            assertThat(enabled.createdAt()).isEqualTo(original.createdAt());
            assertThat(enabled.updatedAt()).isAfter(edited.updatedAt());
            assertThat(call(user, HttpMethod.PATCH, path + "/status", Map.of("active", true), SupplierResponse.class)
                    .getBody().updatedAt()).isEqualTo(enabled.updatedAt());
            assertThat(call(user, HttpMethod.PATCH, path + "/status", Map.of("active", "false"), String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(call(user, HttpMethod.PUT, path, request(" ", "MANUAL"), String.class)
                    .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(call(user, HttpMethod.GET, path, null, SupplierResponse.class).getBody().name()).isEqualTo("Alterado");
        }
    }

    @Test
    void doesNotReadOrChangeRecordsFromOtherCompanies() {
        var other = register();
        String path = PATH + "/" + seed(company(other), "Protegido", "XBZ", false);
        var user = register();
        assertForeignOperationsDenied(user, path);
        assertForeignOperationsDenied(asRegularUser(user), path);
        var supplier = call(other, HttpMethod.GET, path, null, SupplierResponse.class).getBody();
        assertThat(supplier.name()).isEqualTo("Protegido");
        assertThat(supplier.active()).isFalse();
    }

    private void assertForeignOperationsDenied(br.com.rafael.brindesmanager.dto.response.AuthResponse user, String path) {
        assertThat(call(user, HttpMethod.GET, path, null, String.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(user, HttpMethod.PUT, path, request("Outro", "MANUAL"), String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        for (boolean active : List.of(true, false)) {
            assertThat(call(user, HttpMethod.PATCH, path + "/status", Map.of("active", active), String.class).getStatusCode())
                    .isEqualTo(HttpStatus.NOT_FOUND);
        }
    }

    @Test
    void rejectsConflictingChangesAndReusesReleasedSlot() {
        var owner = register();
        long company = company(owner);
        String existing = PATH + "/" + seed(company, "Titular", "XBZ", true);
        String inactive = PATH + "/" + seed(company, "Inativo", "XBZ", false);
        String manual = PATH + "/" + seed(company, "Manual", "MANUAL", true);
        assertThat(call(owner, HttpMethod.PUT, existing, request("Titular atualizado", "XBZ"), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(call(owner, HttpMethod.PUT, manual, request("Ignorado", "XBZ"), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(call(owner, HttpMethod.PATCH, inactive + "/status", Map.of("active", true), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        var manualAfter = call(owner, HttpMethod.GET, manual, null, SupplierResponse.class).getBody();
        var inactiveAfter = call(owner, HttpMethod.GET, inactive, null, SupplierResponse.class).getBody();
        assertThat(manualAfter.name()).isEqualTo("Manual");
        assertThat(manualAfter.updatedAt()).isNull();
        assertThat(inactiveAfter.active()).isFalse();
        assertThat(inactiveAfter.updatedAt()).isNull();
        assertThat(call(owner, HttpMethod.PATCH, existing + "/status", Map.of("active", false), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(call(owner, HttpMethod.PATCH, inactive + "/status", Map.of("active", true), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
    }
}
