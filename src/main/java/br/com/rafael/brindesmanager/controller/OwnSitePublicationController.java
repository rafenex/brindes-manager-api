package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.OwnSitePublicationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class OwnSitePublicationController {

    private final CurrentUserService currentUser;
    private final OwnSitePublicationService ownSitePublicationService;

    @PostMapping("/api/catalog/{productId}/site-proprio/publicar")
    public ResponseEntity<OwnSitePublicationService.Response> publish(
            @PathVariable long productId,
            @RequestBody(required = false) OwnSitePublicationService.PublishRequest request) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ownSitePublicationService.publish(currentUser.getCurrentCompanyId(), productId, request));
    }

    @PostMapping("/api/catalog/{productId}/site-proprio/retirar")
    public ResponseEntity<OwnSitePublicationService.Response> withdraw(@PathVariable long productId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ownSitePublicationService.withdraw(currentUser.getCurrentCompanyId(), productId));
    }
}
