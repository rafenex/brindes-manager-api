package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.repository.LojaPublicationRepository.Status;
import br.com.rafael.brindesmanager.service.LojaIntegradaPublicationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/catalog/{id}/loja-integrada")
@RequiredArgsConstructor
public class LojaPublicationController {
    private final LojaIntegradaPublicationService publication;

    @PostMapping("/publicar")
    public ResponseEntity<Status> publish(@PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(publication.publish(id));
    }

    @PostMapping("/retirar")
    public ResponseEntity<Status> withdraw(@PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(publication.withdraw(id));
    }
}
