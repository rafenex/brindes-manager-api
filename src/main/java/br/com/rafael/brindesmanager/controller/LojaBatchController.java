package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.LojaBatchService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;

@RestController
@RequestMapping("/api/catalog/batch")
@RequiredArgsConstructor
public class LojaBatchController {
    private final CurrentUserService user;
    private final LojaBatchService batches;

    public record Selection(List<Long> ids, BigDecimal markupPercent) {}

    @GetMapping("/selection")
    List<Long> selection(@RequestParam(required=false) String q, @RequestParam(required=false) String source,
                         @RequestParam(required=false) Boolean priced, @RequestParam(required=false) Long supplierId,
                         @RequestParam(required=false) Long categoryId) {
        return batches.selection(user.getCurrentCompanyId(), q, source, priced, supplierId, categoryId);
    }

    @PostMapping("/preview")
    LojaBatchService.Preview preview(@RequestBody Selection request) {
        return batches.preview(user.getCurrentCompanyId(), request.ids(), request.markupPercent());
    }

    @PostMapping("/jobs")
    LojaBatchService.Progress start(@RequestBody Selection request) {
        return batches.start(user.getCurrentCompanyId(), request.ids(), request.markupPercent());
    }

    @GetMapping("/jobs/latest")
    LojaBatchService.Progress latest() {
        return batches.latest(user.getCurrentCompanyId());
    }

    @GetMapping("/jobs")
    List<LojaBatchService.History> history() {
        return batches.history(user.getCurrentCompanyId());
    }

    @GetMapping("/jobs/{id}")
    LojaBatchService.Progress progress(@PathVariable long id) {
        return batches.progress(user.getCurrentCompanyId(), id);
    }

    @PostMapping("/jobs/{id}/{action}")
    LojaBatchService.Progress control(@PathVariable long id, @PathVariable String action) {
        return batches.control(user.getCurrentCompanyId(), id, action);
    }
}
