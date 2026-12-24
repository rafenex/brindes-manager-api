package br.com.rafael.brindesmanager.catalog;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import br.com.rafael.brindesmanager.TestAuthSupport;
import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.enums.UserRole;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import br.com.rafael.brindesmanager.security.JwtService;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Cobre CA-16 (isolamento multiempresa), CA-17 (produtos exclusivos), CA-18 (catálogos públicos), CA-20 (autorização backend) e C01.
 */
class SharedCatalogSecurityIntegrationTest extends CatalogIntegrationSupport {

    @Autowired
    private CompanyRepository companyRepository;
    @Autowired
    private AppUserRepository appUserRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JwtService jwtService;

    private AuthResponse seedSuperAdmin() {
        return TestAuthSupport.seedCompanyAndUser(
                companyRepository, appUserRepository, passwordEncoder, jwtService,
                "Super Admin", "Plataforma " + UUID.randomUUID(),
                "super-sec-" + UUID.randomUUID() + "@brindes.test", "Senha@123", UserRole.SUPER_ADMIN);
    }

    @Test
    void enforcesBackendAuthorizationAndPreservesMultiTenantIsolationAndPublicCatalogs() {
        var superAdmin = seedSuperAdmin();
        var dvr = tenant();
        var suzan = tenant();
        fixture(dvr);
        fixture(suzan);
        var dvrCompanyEntity = companyRepository.findById(dvr.company()).orElseThrow();
        var dvrUser = TestAuthSupport.seedUserInCompany(
                appUserRepository, passwordEncoder, jwtService, dvrCompanyEntity,
                "Regular User", "user-" + UUID.randomUUID() + "@brindes.test", "Senha@123", UserRole.USER);

        // Configura domínios públicos independentes (CA-18)
        String dvrDomain = "dvr-" + UUID.randomUUID().toString().substring(0, 8) + ".test";
        String suzanDomain = "suzan-" + UUID.randomUUID().toString().substring(0, 8) + ".test";
        jdbc.update("update companies set public_domain = ? where id = ?", dvrDomain, dvr.company());
        jdbc.update("update companies set public_domain = ? where id = ?", suzanDomain, suzan.company());

        long dvrSupplier = manualSupplier(dvr.user().token());
        long suzanSupplier = manualSupplier(suzan.user().token());

        // Produto exclusivo na DVR (CA-17) e produto que será compartilhado
        var exclusive = call(dvr.user().token(), HttpMethod.POST, "/api/products/editor", Map.of(
                "reference", "EXCL-DVR-1",
                "name", "Produto Exclusivo DVR",
                "description", "Apenas DVR",
                "newCategoryName", "Exclusivos",
                "supplierId", dvrSupplier,
                "salePrice", new BigDecimal("50.00"),
                "imageUrls", List.of(),
                "variants", List.of()
        )).getBody();
        long exclusiveId = exclusive.path("id").asLong();

        var shared = call(dvr.user().token(), HttpMethod.POST, "/api/products/editor", Map.of(
                "reference", "SHAR-DVR-1",
                "name", "Produto Compartilhado",
                "description", "Compartilhado com Suzan",
                "newCategoryName", "Compartilhados",
                "supplierId", dvrSupplier,
                "salePrice", new BigDecimal("70.00"),
                "imageUrls", List.of(),
                "variants", List.of()
        )).getBody();
        long sharedId = shared.path("id").asLong();

        // CA-20: ADMIN e USER não podem chamar endpoints de compartilhamento nem acessar outra empresa via companyId (C01)
        var sharePayload = Map.of(
                "sourceCompanyId", dvr.company(),
                "productIds", List.of(sharedId),
                "targets", List.of(Map.of("companyId", suzan.company(), "supplierId", suzanSupplier, "categoryStrategy", "MATCH_OR_CREATE"))
        );
        assertThat(call(dvr.user().token(), HttpMethod.POST, "/api/catalog/shares", sharePayload).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(dvrUser.token(), HttpMethod.POST, "/api/catalog/shares", sharePayload).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(dvr.user().token(), HttpMethod.GET, "/api/catalog/shares/companies", null).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(dvr.user().token(), HttpMethod.GET, "/api/catalog?companyId=" + suzan.company(), null).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(dvrUser.token(), HttpMethod.GET, "/api/catalog?companyId=" + suzan.company(), null).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(dvr.user().token(), HttpMethod.GET, "/api/categories?companyId=" + suzan.company(), null).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(dvr.user().token(), HttpMethod.GET, "/api/suppliers?companyId=" + suzan.company(), null).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // SUPER_ADMIN consegue listar catálogo da DVR via companyId (C01) e compartilhar
        assertThat(call(superAdmin.token(), HttpMethod.GET, "/api/catalog?companyId=" + dvr.company(), null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(call(superAdmin.token(), HttpMethod.POST, "/api/catalog/shares", sharePayload).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // CA-20: ADMIN não pode editar núcleo central (editTarget=CORE) de produto compartilhado
        var suzanEditor = call(suzan.user().token(), HttpMethod.GET, "/api/products/editor/" + sharedId, null).getBody();
        assertThat(call(suzan.user().token(), HttpMethod.PUT, "/api/products/editor/" + sharedId, Map.ofEntries(
                Map.entry("reference", suzanEditor.path("reference").asText()),
                Map.entry("name", "Tentativa Hack Central"),
                Map.entry("description", "Hack"),
                Map.entry("categoryId", suzanEditor.path("categoryId").asLong()),
                Map.entry("supplierId", suzanSupplier),
                Map.entry("salePrice", new BigDecimal("70.00")),
                Map.entry("imageUrls", List.of()),
                Map.entry("revision", suzanEditor.path("revision").asText()),
                Map.entry("variants", List.of()),
                Map.entry("editTarget", "CORE")
        )).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // CA-16: linkedCompanies só aparece para SUPER_ADMIN; nunca para ADMIN ou USER
        JsonNode superCatalog = call(superAdmin.token(), HttpMethod.GET, "/api/catalog?companyId=" + dvr.company(), null).getBody();
        JsonNode superSharedItem = findById(superCatalog.path("items"), sharedId);
        assertThat(superSharedItem.path("linkedCompanies").size()).isEqualTo(2);

        JsonNode adminCatalog = call(dvr.user().token(), HttpMethod.GET, "/api/catalog", null).getBody();
        JsonNode adminSharedItem = findById(adminCatalog.path("items"), sharedId);
        assertThat(adminSharedItem.path("linkedCompanies").size()).isZero();

        // CA-17: Produto exclusivo da DVR permanece invisível para Suzan
        JsonNode suzanCatalog = call(suzan.user().token(), HttpMethod.GET, "/api/catalog", null).getBody();
        assertThat(suzanCatalog.path("items").toString()).contains("SHAR-DVR-1").doesNotContain("EXCL-DVR-1");

        // CA-18: Catálogos públicos por domínio isolados (publica exclusivo e compartilhado na DVR; apenas compartilhado na Suzan com outro preço)
        assertThat(call(dvr.user().token(), HttpMethod.POST, "/api/catalog/" + exclusiveId + "/site-proprio/publicar", Map.of()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(call(dvr.user().token(), HttpMethod.POST, "/api/catalog/" + sharedId + "/site-proprio/publicar", Map.of()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(call(suzan.user().token(), HttpMethod.POST, "/api/catalog/" + sharedId + "/site-proprio/publicar",
                Map.of("salePrice", new BigDecimal("95.00"), "updatePrice", true)).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        JsonNode dvrPublic = callPublic(dvrDomain, "/api/public/catalog/products");
        JsonNode suzanPublic = callPublic(suzanDomain, "/api/public/catalog/products");

        assertThat(dvrPublic.path("items").toString()).contains("EXCL-DVR-1", "SHAR-DVR-1");
        assertThat(suzanPublic.path("items").toString()).contains("SHAR-DVR-1").doesNotContain("EXCL-DVR-1");
        assertThat(findById(dvrPublic.path("items"), sharedId).path("estimatedPrice").decimalValue()).isEqualByComparingTo("70.00");
        assertThat(findById(suzanPublic.path("items"), sharedId).path("estimatedPrice").decimalValue()).isEqualByComparingTo("95.00");
    }

    private JsonNode callPublic(String domain, String path) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Catalog-Domain", domain);
        var resp = http.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return resp.getBody();
    }

    private JsonNode findById(JsonNode items, long id) {
        for (JsonNode item : items) {
            if (item.path("id").asLong() == id) {
                return item;
            }
        }
        throw new AssertionError("Produto não encontrado: " + id);
    }
}
