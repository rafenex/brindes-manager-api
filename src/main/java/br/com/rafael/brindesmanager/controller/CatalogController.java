package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.security.CatalogAccessResolver;
import br.com.rafael.brindesmanager.repository.CatalogQueryRepository.Sort;
import br.com.rafael.brindesmanager.repository.CatalogQueryRepository.SortField;
import br.com.rafael.brindesmanager.service.CatalogQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequiredArgsConstructor
public class CatalogController {
    private final CatalogAccessResolver accessResolver;
    private final CatalogQueryService catalog;

    @GetMapping("/api/catalog")
    public ResponseEntity<CatalogQueryService.Page> read(@RequestParam(defaultValue = "0") int page,
                                                          @RequestParam(defaultValue = "20") int size,
                                                          @RequestParam(required = false) String q,
                                                          @RequestParam(required = false) String source,
                                                          @RequestParam(required = false) Boolean priced,
                                                          @RequestParam(defaultValue = "false") boolean orderSelection,
                                                          @RequestParam(required = false) Long supplierId,
                                                          @RequestParam(required = false) Long categoryId,
                                                          @RequestParam(required = false) String sort,
                                                          @RequestParam(required = false) String direction,
                                                          @RequestParam(required = false) Long companyId) {
        long targetCompanyId = accessResolver.resolveCompanyId(companyId);
        boolean includeSharingDetails = accessResolver.isSuperAdmin();
        Sort resolvedSort = (sort != null || direction != null) ? catalogSort(sort, direction) : Sort.DEFAULT;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(catalog.read(targetCompanyId, page, size, q, source, priced,
                        orderSelection, supplierId, categoryId, resolvedSort, includeSharingDetails));
    }

    private Sort catalogSort(String sort, String direction) {
        var field = switch (sort == null ? "product" : sort) {
            case "product" -> SortField.PRODUCT;
            case "originPrice" -> SortField.ORIGIN_PRICE;
            case "salePrice" -> SortField.SALE_PRICE;
            case "stock" -> SortField.STOCK;
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Coluna de ordenação inválida.");
        };
        boolean descending = switch (direction == null ? "asc" : direction) {
            case "asc" -> false;
            case "desc" -> true;
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Direção de ordenação inválida.");
        };
        return new Sort(field, descending);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<Void> invalidParameter() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).build();
    }
}
