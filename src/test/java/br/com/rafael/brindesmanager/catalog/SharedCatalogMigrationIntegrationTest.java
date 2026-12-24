package br.com.rafael.brindesmanager.catalog;

import br.com.rafael.brindesmanager.CatalogIntegrationSupport;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Valida a estrutura criada pela migration V66__shared_product_catalog.sql
 * e a preservação integral da funcionalidade 050 (Remoção da Loja Integrada).
 */
class SharedCatalogMigrationIntegrationTest extends CatalogIntegrationSupport {

    @Test
    void migrationV66AddsSharedCatalogSchemaAndPreservesFeature050() {
        Boolean sharesTableExists = jdbc.queryForObject("""
                select exists(
                    select 1 from information_schema.tables
                    where table_schema = 'public' and table_name = 'catalog_product_shares'
                )
                """, Boolean.class);
        assertThat(sharesTableExists).isTrue();

        Long addedColumns = jdbc.queryForObject("""
                select count(*) from information_schema.columns
                where table_schema = 'public'
                  and (
                      (table_name = 'catalog_products' and column_name in ('sharing_scope', 'shared_name', 'shared_description', 'image_urls'))
                      or (table_name = 'catalog_variants' and column_name = 'image_urls')
                      or (table_name = 'catalog_company_products' and column_name in ('active', 'unlinked_at'))
                      or (table_name = 'stored_images' and column_name = 'shared')
                  )
                """, Long.class);
        assertThat(addedColumns).isEqualTo(8L);

        // Confirma preservação da funcionalidade 050: nenhuma tabela ou coluna da Loja Integrada foi reintroduzida
        Long lojaTables = jdbc.queryForObject("""
                select count(*) from information_schema.tables
                where table_schema = 'public' and table_name like 'loja_%'
                """, Long.class);
        assertThat(lojaTables).isZero();
    }
}
