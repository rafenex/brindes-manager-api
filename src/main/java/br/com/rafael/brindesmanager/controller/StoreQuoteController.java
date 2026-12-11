package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.GmailQuoteParser.Draft;
import br.com.rafael.brindesmanager.service.StoreQuoteService;
import br.com.rafael.brindesmanager.service.StoreQuoteService.Quote;
import br.com.rafael.brindesmanager.service.StoreQuoteService.Summary;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/orders/imports")
@RequiredArgsConstructor
public class StoreQuoteController {
    private final CurrentUserService user;
    private final StoreQuoteService quotes;

    @GetMapping
    List<Summary> list(@RequestParam(defaultValue = "0") int page) {
        return quotes.list(user.getCurrentCompanyId(), page);
    }

    @GetMapping("/{id}")
    Quote read(@PathVariable long id) {
        return quotes.read(user.getCurrentCompanyId(), id);
    }

    @PutMapping("/{id}")
    Quote edit(@PathVariable long id, @RequestBody Draft draft) {
        return quotes.edit(user.getCurrentCompanyId(), id, draft);
    }

    @GetMapping("/original/{orderId}")
    java.util.Map<String, String> original(@PathVariable long orderId) {
        return java.util.Map.of("original", quotes.orderOriginal(user.getCurrentCompanyId(), orderId));
    }
}
