package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.exception.ApiErrorResponse;
import br.com.rafael.brindesmanager.service.CatalogPricingService;
import br.com.rafael.brindesmanager.service.CatalogPricingService.Pricing;
import br.com.rafael.brindesmanager.service.CatalogPricingService.Request;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/catalog/{id}/pricing")
public class CatalogPricingController {
    private final CurrentUserService user;
    private final CatalogPricingService pricing;

    @GetMapping
    public ResponseEntity<Pricing> read(@PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(pricing.read(user.getCurrentCompanyId(), id));
    }

    @PostMapping
    public Pricing preview(@PathVariable long id, @RequestBody Request request) {
        return pricing.preview(user.getCurrentCompanyId(), id, request);
    }

    @PutMapping
    public Pricing save(@PathVariable long id, @RequestBody Request request) {
        return pricing.save(user.getCurrentCompanyId(), id, request);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiErrorResponse> conflict(ResponseStatusException exception) {
        return ResponseEntity.status(exception.getStatusCode()).body(new ApiErrorResponse(
                LocalDateTime.now(), exception.getStatusCode().value(), "Conflict", List.of(exception.getReason())));
    }
}
