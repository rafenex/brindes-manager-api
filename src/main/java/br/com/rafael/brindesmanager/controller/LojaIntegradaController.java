package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.exception.ApiErrorResponse;
import br.com.rafael.brindesmanager.service.LojaIntegradaImportService;
import br.com.rafael.brindesmanager.service.LojaIntegradaService;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@RestController
@RequestMapping("/api/integrations/loja-integrada")
@RequiredArgsConstructor
public class LojaIntegradaController {
    private final LojaIntegradaService service;
    private final LojaIntegradaImportService imports;

    public record SettingsRequest(@JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String token,
                                  LocalDate expiresOn) {
        @Override
        public String toString() {
            return "Loja Integrada settings request";
        }
    }

    public record ImportRequest(Long supplierId) {}

    @GetMapping
    public ResponseEntity<LojaIntegradaService.Status> read() {
        return status(service.read());
    }

    @PutMapping
    public ResponseEntity<LojaIntegradaService.Status> save(@RequestBody SettingsRequest request) {
        return status(service.save(request.token(), request.expiresOn()));
    }

    @DeleteMapping
    public ResponseEntity<Void> remove() {
        service.remove();
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/test")
    public ResponseEntity<LojaIntegradaService.Status> test() {
        return status(service.test());
    }

    @PostMapping("/import")
    public ResponseEntity<LojaIntegradaImportService.Result> importProducts(@RequestBody ImportRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(imports.importProducts(request.supplierId()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiErrorResponse> failure(ResponseStatusException exception) {
        int code = exception.getStatusCode().value();
        String message = code == 503 ? "Proteção das credenciais indisponível" : exception.getReason();
        return ResponseEntity.status(code).cacheControl(CacheControl.noStore())
                .body(new ApiErrorResponse(LocalDateTime.now(), code, "Loja Integrada", List.of(message)));
    }

    private ResponseEntity<LojaIntegradaService.Status> status(LojaIntegradaService.Status value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
