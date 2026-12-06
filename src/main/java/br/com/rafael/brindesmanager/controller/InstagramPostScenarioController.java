package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.request.InstagramPostScenarioRequest;
import br.com.rafael.brindesmanager.dto.response.InstagramPostScenarioResponse;
import br.com.rafael.brindesmanager.service.InstagramPostScenarioService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/instagram-post-scenarios")
@RequiredArgsConstructor
public class InstagramPostScenarioController {

    private final InstagramPostScenarioService scenarioService;

    @GetMapping
    public List<InstagramPostScenarioResponse> list() {
        return scenarioService.listAvailable();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public InstagramPostScenarioResponse create(@Valid @RequestBody InstagramPostScenarioRequest request) {
        return scenarioService.create(request);
    }

    @PutMapping("/{scenarioId}")
    public InstagramPostScenarioResponse update(
            @PathVariable long scenarioId,
            @Valid @RequestBody InstagramPostScenarioRequest request) {
        return scenarioService.update(scenarioId, request);
    }

    @DeleteMapping("/{scenarioId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long scenarioId) {
        scenarioService.delete(scenarioId);
    }
}
