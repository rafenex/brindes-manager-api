package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.request.CustomerOrderRequest;
import br.com.rafael.brindesmanager.dto.request.CreateCustomerOrderRequest;
import br.com.rafael.brindesmanager.dto.request.UpdateOrderFollowUpRequest;
import br.com.rafael.brindesmanager.dto.request.UpdateOrderStatusRequest;
import br.com.rafael.brindesmanager.dto.response.CustomerOrderResponse;
import br.com.rafael.brindesmanager.dto.response.OrderFollowUpSummaryResponse;
import br.com.rafael.brindesmanager.service.CustomerOrderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class CustomerOrderController {

    private final CustomerOrderService customerOrderService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CustomerOrderResponse create(@RequestBody @Valid CreateCustomerOrderRequest request) {
        return customerOrderService.create(request);
    }

    @GetMapping
    public List<CustomerOrderResponse> findAll() {
        return customerOrderService.findAll();
    }

    @GetMapping("/follow-ups")
    public OrderFollowUpSummaryResponse followUps() {
        return customerOrderService.listFollowUps();
    }

    @GetMapping("/{id}")
    public CustomerOrderResponse findById(@PathVariable Long id) {
        return customerOrderService.findById(id);
    }

    @PutMapping("/{id}")
    public CustomerOrderResponse update(
            @PathVariable Long id,
            @RequestBody @Valid CustomerOrderRequest request
    ) {
        return customerOrderService.update(id, request);
    }

    @PatchMapping("/{id}/status")
    public CustomerOrderResponse updateStatus(
            @PathVariable Long id,
            @RequestBody @Valid UpdateOrderStatusRequest request
    ) {
        return customerOrderService.updateStatus(id, request);
    }

    @PatchMapping("/{id}/follow-up")
    public CustomerOrderResponse updateFollowUp(
            @PathVariable Long id,
            @RequestBody @Valid UpdateOrderFollowUpRequest request
    ) {
        return customerOrderService.updateFollowUp(id, request);
    }

    @PostMapping("/{id}/follow-up/complete")
    public CustomerOrderResponse completeFollowUp(@PathVariable Long id) {
        return customerOrderService.completeFollowUp(id);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        customerOrderService.delete(id);
    }
}
