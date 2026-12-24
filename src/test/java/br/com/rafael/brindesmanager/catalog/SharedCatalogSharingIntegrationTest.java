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
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Cobre CA-01, CA-02, CA-03, CA-04, CA-05, CA-06, CA-07, CA-08, CA-09, CA-10, CA-11, CA-12, CA-19, C01 e C02.
 */
class SharedCatalogSharingIntegrationTest extends CatalogIntegrationSupport {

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
                "super-" + UUID.randomUUID() + "@brindes.test", "Senha@123", UserRole.SUPER_ADMIN);
    }

    @Test
    void sharesManualProductIndividuallyAndInBatchAcrossMultipleCompaniesWithCommercialIndependence() {
        var superAdmin = seedSuperAdmin();
        var dvr = tenant();
        var suzan = tenant();
        var empresaC = tenant();
        fixture(dvr);
        fixture(suzan);
        fixture(empresaC);

        long dvrSupplier = manualSupplier(dvr.user().token());
        long suzanSupplier = manualSupplier(suzan.user().token());
        long empresaCSupplier = manualSupplier(empresaC.user().token());

        // Cria 2 produtos MANUAL na DVR via editor com galeria de imagens e custo
        var p1Resp = call(dvr.user().token(), HttpMethod.POST, "/api/products/editor", Map.of(
                "reference", "CAN-SHARE-1",
                "name", "Caneta Executiva Compartilhada",
                "description", "Descrição central da caneta",
                "newCategoryName", "Escrita Premium",
                "supplierId", dvrSupplier,
                "salePrice", new BigDecimal("25.00"),
                "sourcePrice", new BigDecimal("10.00"),
                "imageUrls", List.of("https://cdn.example.com/companies/1/caneta-1.webp"),
                "variants", List.of()
        ));
        assertThat(p1Resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long p1Id = p1Resp.getBody().path("id").asLong();

        var p2Resp = call(dvr.user().token(), HttpMethod.POST, "/api/products/editor", Map.of(
                "reference", "COP-SHARE-2",
                "name", "Copo Térmico Compartilhado",
                "description", "Descrição central do copo",
                "newCategoryName", "Térmicos",
                "supplierId", dvrSupplier,
                "salePrice", new BigDecimal("80.00"),
                "sourcePrice", new BigDecimal("40.00"),
                "imageUrls", List.of("https://cdn.example.com/companies/1/copo-1.webp"),
                "variants", List.of()
        ));
        assertThat(p2Resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long p2Id = p2Resp.getBody().path("id").asLong();

        // CA-01, CA-03, CA-04, CA-05, CA-11, C01, C02: compartilhamento em lote para Suzan e Empresa C
        var shareResp = call(superAdmin.token(), HttpMethod.POST, "/api/catalog/shares", Map.of(
                "sourceCompanyId", dvr.company(),
                "productIds", List.of(p1Id, p2Id, 999999L),
                "promoteCuratedContent", true,
                "copySourcePrice", true,
                "copySalePrice", true,
                "copyMarkup", true,
                "targets", List.of(
                        Map.of("companyId", suzan.company(), "supplierId", suzanSupplier, "categoryStrategy", "MATCH_OR_CREATE"),
                        Map.of("companyId", empresaC.company(), "supplierId", empresaCSupplier, "categoryStrategy", "MATCH_OR_CREATE")
                )
        ));
        assertThat(shareResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode shareBody = shareResp.getBody();
        // 2 produtos x 2 empresas = 4 SHARED; 1 produto inexistente x 2 empresas = 2 ERROR (CA-19)
        assertThat(shareBody.path("sharedCount").asInt()).isEqualTo(4);
        assertThat(shareBody.path("ignoredCount").asInt()).isEqualTo(0);
        assertThat(shareBody.path("errorCount").asInt()).isEqualTo(2);

        // Sem duplicação do cadastro central
        Long centralCount = jdbc.queryForObject(
                "select count(*) from catalog_products where id in (?, ?)", Long.class, p1Id, p2Id);
        assertThat(centralCount).isEqualTo(2L);

        // Verifica na Suzan: ativo, não publicado (CA-07), categoria criada automaticamente (CA-11), imagens reutilizadas (CA-05)
        var suzanCatalog = call(suzan.user().token(), HttpMethod.GET, "/api/catalog?size=50", null).getBody();
        JsonNode suzanP1 = findById(suzanCatalog.path("items"), p1Id);
        assertThat(suzanP1).isNotNull();
        assertThat(suzanP1.path("ownSitePublished").asBoolean()).isFalse();
        assertThat(suzanP1.path("categoryName").asText()).isEqualTo("Escrita Premium");
        assertThat(suzanP1.path("imageUrls").get(0).asText()).isEqualTo("https://cdn.example.com/companies/1/caneta-1.webp");
        assertThat(suzanP1.path("variants").get(0).path("salePrice").decimalValue()).isEqualByComparingTo("25.00");
        assertThat(suzanP1.path("variants").get(0).path("sourcePrice").decimalValue()).isEqualByComparingTo("10.00");

        // CA-12: tentar compartilhar novamente para Suzan ignora sem sobrescrever
        var duplicateResp = call(superAdmin.token(), HttpMethod.POST, "/api/catalog/shares", Map.of(
                "sourceCompanyId", dvr.company(),
                "productIds", List.of(p1Id),
                "targets", List.of(Map.of("companyId", suzan.company(), "supplierId", suzanSupplier, "categoryStrategy", "MATCH_OR_CREATE"))
        ));
        assertThat(duplicateResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(duplicateResp.getBody().path("sharedCount").asInt()).isEqualTo(0);
        assertThat(duplicateResp.getBody().path("ignoredCount").asInt()).isEqualTo(1);

        // CA-06 & CA-08: Suzan edita preço e descrição local; DVR não é afetada
        var suzanEditLoad = call(suzan.user().token(), HttpMethod.GET, "/api/products/editor/" + p1Id, null).getBody();
        var suzanEditSave = call(suzan.user().token(), HttpMethod.PUT, "/api/products/editor/" + p1Id, Map.ofEntries(
                Map.entry("reference", suzanEditLoad.path("reference").asText()),
                Map.entry("name", "Caneta Exclusiva Suzan"),
                Map.entry("description", "Descrição local da Suzan"),
                Map.entry("categoryId", suzanEditLoad.path("categoryId").asLong()),
                Map.entry("supplierId", suzanSupplier),
                Map.entry("salePrice", new BigDecimal("39.90")),
                Map.entry("sourcePrice", new BigDecimal("12.00")),
                Map.entry("imageUrls", List.of("https://cdn.example.com/companies/2/suzan-local.webp")),
                Map.entry("revision", suzanEditLoad.path("revision").asText()),
                Map.entry("variants", List.of()),
                Map.entry("editTarget", "LOCAL")
        ));
        assertThat(suzanEditSave.getStatusCode()).isEqualTo(HttpStatus.OK);

        // DVR mantém preço 25.00 e descrição original
        var dvrAfterSuzanEdit = call(dvr.user().token(), HttpMethod.GET, "/api/products/editor/" + p1Id, null).getBody();
        assertThat(dvrAfterSuzanEdit.path("salePrice").decimalValue()).isEqualByComparingTo("25.00");
        assertThat(dvrAfterSuzanEdit.path("description").asText()).isEqualTo("Descrição central da caneta");

        // CA-07: publicar na DVR não publica na Suzan
        var pubDvr = call(dvr.user().token(), HttpMethod.POST, "/api/catalog/" + p1Id + "/site-proprio/publicar", Map.of());
        assertThat(pubDvr.getStatusCode()).isEqualTo(HttpStatus.OK);
        var suzanCheckPub = findById(call(suzan.user().token(), HttpMethod.GET, "/api/catalog?size=50", null).getBody().path("items"), p1Id);
        assertThat(suzanCheckPub.path("ownSitePublished").asBoolean()).isFalse();

        // CA-09: SUPER_ADMIN atualiza núcleo central (editTarget=CORE); Empresa C (sem override) reflete, Suzan (com override) preserva
        var superLoad = call(superAdmin.token(), HttpMethod.GET, "/api/products/editor/" + p1Id + "?companyId=" + dvr.company(), null).getBody();
        var coreUpdate = call(superAdmin.token(), HttpMethod.PUT, "/api/products/editor/" + p1Id + "?companyId=" + dvr.company(), Map.ofEntries(
                Map.entry("reference", superLoad.path("reference").asText()),
                Map.entry("name", "Caneta Central Atualizada"),
                Map.entry("description", "Descrição central atualizada pelo SuperAdmin"),
                Map.entry("categoryId", superLoad.path("categoryId").asLong()),
                Map.entry("supplierId", dvrSupplier),
                Map.entry("salePrice", new BigDecimal("25.00")),
                Map.entry("sourcePrice", new BigDecimal("10.00")),
                Map.entry("imageUrls", List.of("https://cdn.example.com/shared/caneta-v2.webp")),
                Map.entry("revision", superLoad.path("revision").asText()),
                Map.entry("variants", List.of()),
                Map.entry("editTarget", "CORE")
        ));
        assertThat(coreUpdate.getStatusCode()).isEqualTo(HttpStatus.OK);

        var empresaCCheck = call(empresaC.user().token(), HttpMethod.GET, "/api/products/editor/" + p1Id, null).getBody();
        assertThat(empresaCCheck.path("name").asText()).isEqualTo("Caneta Central Atualizada");
        assertThat(empresaCCheck.path("description").asText()).isEqualTo("Descrição central atualizada pelo SuperAdmin");
        assertThat(empresaCCheck.path("imageUrls").get(0).asText()).isEqualTo("https://cdn.example.com/shared/caneta-v2.webp");

        var suzanCheckOverride = call(suzan.user().token(), HttpMethod.GET, "/api/products/editor/" + p1Id, null).getBody();
        assertThat(suzanCheckOverride.path("name").asText()).isEqualTo("Caneta Exclusiva Suzan");
        assertThat(suzanCheckOverride.path("description").asText()).isEqualTo("Descrição local da Suzan");
    }

    @Test
    void sharesXbzProductAndPreservesCuratedCentralAndLocalContentAcrossXbzSync() {
        var superAdmin = seedSuperAdmin();
        var dvr = tenant();
        var suzan = tenant();
        fixture(dvr);
        fixture(suzan);

        simulator.body = """
                [{"CodigoXbz":"XBZ-SH-1","CodigoAmigavel":"GRP-SH-1","Nome":"Mochila XBZ Original","Descricao":"Desc XBZ original","PrecoVenda":50.00,"QuantidadeDisponivel":15,"ImageLink":"https://xbz.example.com/mochila.jpg"}]
                """;
        assertThat(sync(dvr).getStatusCode()).isEqualTo(HttpStatus.OK);

        var dvrCatalog = call(dvr.user().token(), HttpMethod.GET, "/api/catalog?source=XBZ", null).getBody();
        long xbzProductId = dvrCatalog.path("items").get(0).path("id").asLong();

        // CA-02: SUPER_ADMIN edita núcleo central do produto XBZ com curadoria e compartilha com Suzan (mesmo sem Suzan ter sync XBZ)
        long suzanSupplier = manualSupplier(suzan.user().token());
        var loadXbz = call(superAdmin.token(), HttpMethod.GET, "/api/products/editor/" + xbzProductId + "?companyId=" + dvr.company(), null).getBody();
        var curatePayload = new java.util.HashMap<String, Object>();
        curatePayload.put("reference", loadXbz.path("reference").asText());
        curatePayload.put("name", "Mochila Executiva Curada");
        curatePayload.put("description", "Descrição curada que XBZ não pode sobrescrever");
        if (!loadXbz.path("categoryId").isNull() && !loadXbz.path("categoryId").isMissingNode()) {
            curatePayload.put("categoryId", loadXbz.path("categoryId").asLong());
        }
        curatePayload.put("supplierId", loadXbz.path("supplierId").asLong());
        curatePayload.put("salePrice", new BigDecimal("120.00"));
        curatePayload.put("imageUrls", List.of("https://cdn.example.com/shared/mochila-curada.webp"));
        curatePayload.put("revision", loadXbz.path("revision").asText());
        curatePayload.put("variants", List.of());
        curatePayload.put("editTarget", "CORE");
        var curateResp = call(superAdmin.token(), HttpMethod.PUT, "/api/products/editor/" + xbzProductId + "?companyId=" + dvr.company(), curatePayload);
        assertThat(curateResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        var shareXbz = call(superAdmin.token(), HttpMethod.POST, "/api/catalog/shares", Map.of(
                "sourceCompanyId", dvr.company(),
                "productIds", List.of(xbzProductId),
                "copySourcePrice", true,
                "copySalePrice", true,
                "copyMarkup", true,
                "targets", List.of(Map.of("companyId", suzan.company(), "newSupplierName", "Fornecedor XBZ Compartilhado", "categoryStrategy", "MATCH_OR_CREATE"))
        ));
        assertThat(shareXbz.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(shareXbz.getBody().path("sharedCount").asInt()).isEqualTo(1);

        // CA-10: re-sync XBZ com novos nome/descrição de origem não sobrescreve curadoria central
        simulator.body = """
                [{"CodigoXbz":"XBZ-SH-1","CodigoAmigavel":"GRP-SH-1","Nome":"Mochila XBZ Mudou","Descricao":"Desc XBZ sobrescrita","PrecoVenda":55.00,"QuantidadeDisponivel":20,"ImageLink":"https://xbz.example.com/mochila-nova.jpg"}]
                """;
        assertThat(sync(dvr).getStatusCode()).isEqualTo(HttpStatus.OK);

        var suzanItem = findById(call(suzan.user().token(), HttpMethod.GET, "/api/catalog?size=50", null).getBody().path("items"), xbzProductId);
        assertThat(suzanItem).isNotNull();
        assertThat(suzanItem.path("name").asText()).isEqualTo("Mochila Executiva Curada");
        assertThat(suzanItem.path("description").asText()).isEqualTo("Descrição curada que XBZ não pode sobrescrever");
        assertThat(suzanItem.path("imageUrls").get(0).asText()).isEqualTo("https://cdn.example.com/shared/mochila-curada.webp");
    }

    private JsonNode findById(JsonNode items, long id) {
        for (JsonNode item : items) {
            if (item.path("id").asLong() == id) {
                return item;
            }
        }
        return null;
    }
}
