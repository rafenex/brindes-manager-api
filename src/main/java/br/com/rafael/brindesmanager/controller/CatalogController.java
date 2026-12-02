package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.CatalogQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequiredArgsConstructor
public class CatalogController {
    private final CurrentUserService currentUser;
    private final CatalogQueryService catalog;

    @GetMapping("/api/catalog")
    public ResponseEntity<CatalogQueryService.Page> read(@RequestParam(defaultValue = "0") int page,
                                                          @RequestParam(defaultValue = "20") int size,
                                                          @RequestParam(required = false) String q,
                                                          @RequestParam(required = false) String source,
                                                          @RequestParam(required = false) Boolean priced,
                                                          @RequestParam(defaultValue = "false") boolean orderSelection,
                                                          @RequestParam(required = false) Long supplierId,
                                                          @RequestParam(required = false) Long categoryId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(orderSelection || supplierId != null || categoryId != null
                        ? catalog.read(currentUser.getCurrentCompanyId(), page, size, q, source, priced,
                                orderSelection, supplierId, categoryId)
                        : catalog.read(currentUser.getCurrentCompanyId(), page, size, q, source, priced));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<Void> invalidParameter() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).build();
    }
}
