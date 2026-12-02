package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.XbzCatalogQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequiredArgsConstructor
public class XbzCatalogQueryController {
    private final CurrentUserService currentUser;
    private final XbzCatalogQueryService catalog;

    @GetMapping("/api/xbz/catalog")
    public ResponseEntity<XbzCatalogQueryService.Page> read(@RequestParam(defaultValue = "0") int page,
                                                              @RequestParam(defaultValue = "20") int size,
                                                              @RequestParam(defaultValue = "") String q) {
        if (page < 0 || size < 1 || size > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Paginação inválida");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(catalog.read(currentUser.getCurrentCompanyId(), page, size, q));
    }

    @ExceptionHandler({ResponseStatusException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<Void> invalidPagination() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).build();
    }
}
