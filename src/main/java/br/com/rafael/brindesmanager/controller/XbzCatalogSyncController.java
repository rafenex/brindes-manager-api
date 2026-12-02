package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.exception.ApiErrorResponse;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.XbzCatalogSyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

@RestController
@RequestMapping("/api/suppliers/{id}/xbz/catalog")
@RequiredArgsConstructor
public class XbzCatalogSyncController {
    private final CurrentUserService currentUser;
    private final XbzCatalogSyncService catalog;

    @PostMapping("/sync")
    public ResponseEntity<XbzCatalogSyncService.Result> sync(@PathVariable long id) {
        var result = catalog.sync(currentUser.getCurrentCompanyId(), id);
        return ResponseEntity.status(result.lastSync() == null ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.OK)
                .cacheControl(CacheControl.noStore()).body(result);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiErrorResponse> operationError(ResponseStatusException exception) {
        HttpStatus status = HttpStatus.valueOf(exception.getStatusCode().value());
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(new ApiErrorResponse(LocalDateTime.now(), status.value(), status.getReasonPhrase(),
                        List.of(exception.getReason())));
    }
}
