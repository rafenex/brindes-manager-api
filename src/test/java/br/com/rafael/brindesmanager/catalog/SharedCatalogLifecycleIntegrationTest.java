package br.com.rafael.brindesmanager.catalog;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import br.com.rafael.brindesmanager.TestAuthSupport;
import br.com.rafael.brindesmanager.dto.response.AuthResponse;
import br.com.rafael.brindesmanager.entity.StoredImage;
import br.com.rafael.brindesmanager.enums.UserRole;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import br.com.rafael.brindesmanager.repository.StoredImageRepository;
import br.com.rafael.brindesmanager.security.JwtService;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Cobre CA-13 (desvinculação segura), CA-14 (proteção de imagens compartilhadas) e CA-15 (preservação de pedidos históricos).
 */
class SharedCatalogLifecycleIntegrationTest extends CatalogIntegrationSupport {

    @Autowired
    private CompanyRepository companyRepository;
    @Autowired
    private AppUserRepository appUserRepository;
    @Autowired
    private StoredImageRepository storedImageRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JwtService jwtService;

    private AuthResponse seedSuperAdmin() {
        return TestAuthSupport.seedCompanyAndUser(
                companyRepository, appUserRepository, passwordEncoder, jwtService,
                "Super Admin", "Plataforma " + UUID.randomUUID(),
                "super-life-" + UUID.randomUUID() + "@brindes.test", "Senha@123", UserRole.SUPER_ADMIN);
    }

    @Test
    void safeUnlinkPreservesOtherCompaniesSharedImagesAndOrderHistory() {
        var superAdmin = seedSuperAdmin();
        var dvr = tenant();
        var suzan = tenant();
        var dvrFix = fixture(dvr);
        fixture(suzan);

        long dvrSupplier = manualSupplier(dvr.user().token());
        long suzanSupplier = manualSupplier(suzan.user().token());

        String sharedUrl = "https://cdn.example.com/companies/" + dvr.company() + "/2026/12/" + UUID.randomUUID() + ".webp";
        StoredImage savedImage = storedImageRepository.save(StoredImage.builder()
                .companyId(dvr.company())
                .objectKey("companies/" + dvr.company() + "/2026/12/" + UUID.randomUUID() + ".webp")
                .publicUrl(sharedUrl)
                .contentType("image/webp")
                .originalFilename("garrafa.webp")
                .sizeBytes(1024L)
                .width(800)
                .height(800)
                .shared(false)
                .build());

        var created = call(dvr.user().token(), HttpMethod.POST, "/api/products/editor", Map.of(
                "reference", "GAR-LIFE-1",
                "name", "Garrafa Inox",
                "description", "Garrafa 500ml",
                "newCategoryName", "Garrafas",
                "supplierId", dvrSupplier,
                "salePrice", new BigDecimal("60.00"),
                "sourcePrice", new BigDecimal("30.00"),
                "imageUrls", List.of(sharedUrl),
                "variants", List.of()
        ));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long productId = created.getBody().path("id").asLong();
        long variantId = created.getBody().path("simpleVariant").path("id").asLong();

        // Compartilha com Suzan e publica na Suzan
        var shareResp = call(superAdmin.token(), HttpMethod.POST, "/api/catalog/shares", Map.of(
                "sourceCompanyId", dvr.company(),
                "productIds", List.of(productId),
                "targets", List.of(Map.of("companyId", suzan.company(), "supplierId", suzanSupplier, "categoryStrategy", "MATCH_OR_CREATE"))
        ));
        assertThat(shareResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(call(suzan.user().token(), HttpMethod.POST, "/api/catalog/" + productId + "/site-proprio/publicar", Map.of())
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        // Imagem promovida foi marcada como shared = true
        assertThat(storedImageRepository.findById(savedImage.getId()).orElseThrow().getShared()).isTrue();

        // Cria pedido histórico na DVR com o produto compartilhado (CA-15)
        var orderResp = call(dvr.user().token(), HttpMethod.POST, "/api/orders", Map.of(
                "customerId", dvrFix.customer(),
                "items", List.of(Map.of("productId", variantId, "quantity", 10, "unitPrice", new BigDecimal("60.00")))
        ));
        assertThat(orderResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long orderId = orderResp.getBody().path("id").asLong();

        // CA-14: ADMIN não pode excluir imagem compartilhada (403) e SUPER_ADMIN recebe 409 enquanto referenciada
        assertThat(call(dvr.user().token(), HttpMethod.DELETE, "/api/images/" + savedImage.getId(), null)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(superAdmin.token(), HttpMethod.DELETE, "/api/images/" + savedImage.getId(), null)
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // CA-13: DVR exclui/desvincula o produto — deve afetar somente a DVR
        assertThat(call(dvr.user().token(), HttpMethod.DELETE, "/api/products/" + variantId, null)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        // DVR não lista mais o produto, mas Suzan mantém ativo e publicado com a mesma imagem
        var dvrCatalog = call(dvr.user().token(), HttpMethod.GET, "/api/catalog?size=50", null).getBody().path("items");
        assertThat(dvrCatalog.toString()).doesNotContain("GAR-LIFE-1");

        var suzanCatalog = call(suzan.user().token(), HttpMethod.GET, "/api/catalog?size=50", null).getBody().path("items");
        assertThat(suzanCatalog.toString()).contains("GAR-LIFE-1");
        assertThat(suzanCatalog.get(0).path("ownSitePublished").asBoolean()).isTrue();
        assertThat(suzanCatalog.get(0).path("imageUrls").get(0).asText()).isEqualTo(sharedUrl);

        // CA-15: Pedido histórico da DVR continua íntegro
        var orderGet = call(dvr.user().token(), HttpMethod.GET, "/api/orders/" + orderId, null);
        assertThat(orderGet.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(orderGet.getBody().path("items").get(0).path("productName").asText()).isEqualTo("Garrafa Inox");
        assertThat(orderGet.getBody().path("items").get(0).path("unitPrice").decimalValue()).isEqualByComparingTo("60.00");

        // Exclusão definitiva do produto central bloqueada enquanto Suzan vinculada (409)
        assertThat(call(superAdmin.token(), HttpMethod.DELETE, "/api/catalog/shares/central/" + productId, null)
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // SUPER_ADMIN desvincula Suzan em lote
        var unlinkResp = call(superAdmin.token(), HttpMethod.POST, "/api/catalog/shares/unlink", Map.of(
                "productIds", List.of(productId),
                "targetCompanyIds", List.of(suzan.company())
        ));
        assertThat(unlinkResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(unlinkResp.getBody().path("unlinkedCount").asInt()).isEqualTo(1);

        // Mesmo sem vínculos ativos, exclusão central continua bloqueada (409) pois existe pedido histórico dependente
        assertThat(call(superAdmin.token(), HttpMethod.DELETE, "/api/catalog/shares/central/" + productId, null)
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // Limpa imagem de teste do banco
        storedImageRepository.deleteById(savedImage.getId());
    }
}
