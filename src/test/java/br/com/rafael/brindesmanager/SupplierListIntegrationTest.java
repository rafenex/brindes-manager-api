package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.response.SupplierResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

class SupplierListIntegrationTest extends SupplierIntegrationSupport {

    @Test
    void listsOnlyCurrentCompanyForBothProfilesIncludingInactive() {
        var owner = register();
        var other = register();
        assertThat(call(owner, HttpMethod.GET, PATH, null, SupplierResponse[].class).getBody()).isEmpty();
        long inactive = seed(company(owner), "A", "XBZ", false);
        long active = seed(company(owner), "B", "MANUAL", true);
        seed(company(other), "C", "MANUAL", true);

        var adminList = call(owner, HttpMethod.GET, PATH, null, SupplierResponse[].class);
        assertThat(adminList.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(adminList.getBody()).extracting(SupplierResponse::id).containsExactly(inactive, active);
        assertThat(adminList.getBody()).extracting(SupplierResponse::active).containsExactly(false, true);
        assertThat(call(asRegularUser(owner), HttpMethod.GET, PATH, null, SupplierResponse[].class).getBody())
                .extracting(SupplierResponse::id).containsExactly(inactive, active);
        assertThat(call(null, HttpMethod.GET, PATH, null, String.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}
