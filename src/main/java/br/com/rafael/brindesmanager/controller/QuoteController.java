package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.response.CustomerOrderResponse;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.StoreQuoteService;
import br.com.rafael.brindesmanager.service.StoreQuoteService.QuoteCounts;
import br.com.rafael.brindesmanager.service.StoreQuoteService.QuoteDetail;
import br.com.rafael.brindesmanager.service.StoreQuoteService.QuoteSummary;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/quotes")
@RequiredArgsConstructor
public class QuoteController {

    private final CurrentUserService currentUserService;
    private final StoreQuoteService storeQuoteService;

    @GetMapping
    public List<QuoteSummary> list(
            @RequestParam(defaultValue = "false") boolean unreadOnly,
            @RequestParam(defaultValue = "0") int page) {
        return storeQuoteService.listQuotes(currentUserService.getCurrentCompanyId(), unreadOnly, page);
    }

    @GetMapping("/unread-count")
    public QuoteCounts unreadCount() {
        return storeQuoteService.unreadCount(currentUserService.getCurrentCompanyId());
    }

    @GetMapping("/{id}")
    public QuoteDetail findById(@PathVariable long id) {
        return storeQuoteService.getQuoteDetail(currentUserService.getCurrentCompanyId(), id);
    }

    @PatchMapping("/{id}/unread")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setUnread(@PathVariable long id, @RequestBody @Valid UnreadRequest request) {
        storeQuoteService.setUnread(currentUserService.getCurrentCompanyId(), id, request.unread());
    }

    @PostMapping("/{id}/create-order")
    @ResponseStatus(HttpStatus.CREATED)
    public CustomerOrderResponse createOrder(@PathVariable long id) {
        return storeQuoteService.createOrderFromQuote(
                currentUserService.getCurrentCompanyId(),
                id,
                currentUserService.getCurrentUser()
        );
    }

    public record UnreadRequest(@NotNull Boolean unread) {}
}
