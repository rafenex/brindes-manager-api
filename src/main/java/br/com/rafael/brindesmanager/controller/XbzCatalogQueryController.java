package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.repository.CatalogQueryRepository.Variant;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.CatalogQueryService;
import br.com.rafael.brindesmanager.repository.XbzCatalogSyncRepository.Summary;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class XbzCatalogQueryController {
    private final CurrentUserService currentUser;
    private final CatalogQueryService catalog;

    @GetMapping("/api/xbz/catalog")
    public ResponseEntity<CompatiblePage> read(@RequestParam(defaultValue = "0") int page,
                                                          @RequestParam(defaultValue = "20") int size,
                                                          @RequestParam(required = false) String q) {
        var result = catalog.read(currentUser.getCurrentCompanyId(), page, size, q, CatalogQueryService.XBZ);
        var items = result.items().stream().map(CompatibleItem::new).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new CompatiblePage(items, result.page(), result.size(), result.totalItems(), result.lastSync()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<Void> invalidParameter() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).build();
    }

    public record CompatiblePage(List<CompatibleItem> items, int page, int size, long totalItems, Summary lastSync) {}

    public record CompatibleItem(Long id, String source, String reference, String codigoAmigavel, String name,
                                 String description, String categoryName, Boolean active,
                                 java.math.BigDecimal marginPercent, List<CompatibleVariant> variants) {
        CompatibleItem(CatalogQueryService.Item item) {
            this(item.id(), item.source(), item.reference(), item.reference(), item.name(), item.description(),
                    item.categoryName(), item.active(), item.marginPercent(),
                    item.variants().stream().map(CompatibleVariant::new).toList());
        }
    }

    public record CompatibleVariant(@JsonUnwrapped Variant variant, String externalCode, String codigoXbz, String category,
                                     String subcategory) {
        CompatibleVariant(Variant variant) {
            this(variant, variant.externalCode(), variant.externalCode(), variant.sourceCategory(), variant.sourceSubcategory());
        }
    }
}
