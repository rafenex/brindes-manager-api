package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.CustomerOrderRequest;
import br.com.rafael.brindesmanager.dto.request.CreateCustomerOrderRequest;
import br.com.rafael.brindesmanager.dto.request.UpdateOrderStatusRequest;
import br.com.rafael.brindesmanager.dto.response.CustomerOrderResponse;
import br.com.rafael.brindesmanager.dto.response.OrderItemResponse;
import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.entity.Category;
import br.com.rafael.brindesmanager.entity.Customer;
import br.com.rafael.brindesmanager.entity.CustomerOrder;
import br.com.rafael.brindesmanager.entity.OrderItem;
import br.com.rafael.brindesmanager.entity.Product;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.CategoryNameConflictException;
import br.com.rafael.brindesmanager.exception.ProductReferenceConflictException;
import br.com.rafael.brindesmanager.repository.CustomerOrderRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Objects;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
public class CustomerOrderService {

    private final CustomerOrderRepository customerOrderRepository;
    private final CurrentUserService currentUserService;
    private final CustomerService customerService;
    private final ProductService productService;
    private final CategoryService categoryService;

    @Transactional
    public CustomerOrderResponse create(CreateCustomerOrderRequest request) {
        AppUser user = currentUserService.getCurrentUser();

        Customer customer = request.customerDraft() != null
                ? customerService.createCustomer(request.customerDraft())
                : customerService.findActiveCustomerByIdAndCurrentUser(request.customerId());

        CustomerOrder order = CustomerOrder.builder()
                .code(generateOrderCode())
                .customer(customer)
                .user(user)
                .company(user.getCompany())
                .notes(request.notes())
                .build();

        Map<String, Product> products = createCatalog(request.items(), request.productDrafts(), request.categoryDrafts());
        for (var item : request.items()) {
            Product product = item.productId() == null ? products.get(item.productDraftKey())
                    : productService.findActiveProductById(item.productId());
            addItem(order, product, item.quantity(), item.unitPrice(), item.customDescription());
        }
        return saveOrder(order);
    }

    private Map<String, Product> createCatalog(List<CreateCustomerOrderRequest.Item> items,
            List<CreateCustomerOrderRequest.ProductDraft> productDrafts,
            List<CreateCustomerOrderRequest.CategoryDraft> categoryDrafts) {
        var products = indexDrafts(productDrafts, CreateCustomerOrderRequest.ProductDraft::key);
        var categories = indexDrafts(categoryDrafts, CreateCustomerOrderRequest.CategoryDraft::key);
        if (!products.keySet().equals(new HashSet<>(items.stream()
                .map(CreateCustomerOrderRequest.Item::productDraftKey).filter(Objects::nonNull).toList()))
                || !categories.keySet().equals(new HashSet<>(products.values().stream()
                .map(CreateCustomerOrderRequest.ProductDraft::categoryDraftKey).filter(Objects::nonNull).toList()))) {
            throw new BusinessException("Há rascunhos sem vínculo ou referências de rascunho inválidas");
        }

        Map<String, Category> createdCategories = new HashMap<>();
        Map<String, Product> createdProducts = new HashMap<>();
        for (var entry : products.entrySet()) {
            var draft = entry.getValue();
            Category category = draft.categoryId() != null
                    ? categoryService.findActiveCategoryById(draft.categoryId())
                    : createdCategories.computeIfAbsent(draft.categoryDraftKey(),
                            key -> createCategory(categories.get(key).name()));
            try {
                createdProducts.put(entry.getKey(), productService.createForOrder(
                        draft.reference(), draft.name(), draft.description(), draft.basePrice(), category));
            } catch (DataIntegrityViolationException ex) {
                if (isConstraint(ex, "uk_products_company_reference")) {
                    throw new ProductReferenceConflictException(draft.reference());
                }
                throw ex;
            }
        }
        return createdProducts;
    }

    private Category createCategory(String name) {
        try {
            return categoryService.createForProduct(name);
        } catch (CategoryNameConflictException ex) {
            throw new CategoryNameConflictException(name);
        } catch (DataIntegrityViolationException ex) {
            if (isConstraint(ex, "uk_categories_company_normalized_name")) {
                throw new CategoryNameConflictException(name);
            }
            throw ex;
        }
    }

    private boolean isConstraint(Throwable error, String name) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof org.hibernate.exception.ConstraintViolationException violation
                    && name.equals(violation.getConstraintName())) {
                return true;
            }
        }
        return false;
    }

    private <T> Map<String, T> indexDrafts(List<T> drafts, Function<T, String> key) {
        Map<String, T> indexed = new LinkedHashMap<>();
        for (T draft : drafts) {
            if (indexed.putIfAbsent(key.apply(draft), draft) != null) {
                throw new BusinessException("Há chaves de rascunho repetidas");
            }
        }
        return indexed;
    }

    @Transactional(readOnly = true)
    public List<CustomerOrderResponse> findAll() {
        Long companyId = currentUserService.getCurrentCompanyId();

        return customerOrderRepository
                .findAllByCompanyIdAndActiveTrueOrderByCreatedAtDesc(companyId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public CustomerOrderResponse findById(Long id) {
        CustomerOrder order = findActiveOrderByIdAndCurrentUser(id);

        return toResponse(order);
    }

    @Transactional
    public CustomerOrderResponse update(
            Long id,
            CustomerOrderRequest request
    ) {
        CustomerOrder order =
                findActiveOrderByIdAndCurrentUser(id);

        Customer customer =
                customerService.findCustomerByIdAndCurrentUser(
                        request.customerId()
                );

        Map<String, Product> products = createCatalog(request.items(), request.productDrafts(), request.categoryDrafts());
        order.setCustomer(customer);
        order.setNotes(request.notes());
        order.setUpdatedAt(LocalDateTime.now());

        order.clearItems();

        for (var item : request.items()) {
            Product product = item.productId() == null ? products.get(item.productDraftKey())
                    : productService.findByProductId(item.productId());
            addItem(order, product, item.quantity(), item.unitPrice(), item.customDescription());
        }
        return saveOrder(order);
    }

    private void addItem(CustomerOrder order, Product product, Integer quantity,
                         BigDecimal unitPrice, String description) {
        order.addItem(OrderItem.builder().product(product).quantity(quantity).unitPrice(unitPrice)
                .totalPrice(calculateItemTotal(quantity, unitPrice)).customDescription(description).build());
    }

    private CustomerOrderResponse saveOrder(CustomerOrder order) {
        order.setTotalAmount(
                calculateOrderTotal(order.getItems())
        );

        CustomerOrder updatedOrder =
                customerOrderRepository.save(order);

        return toResponse(updatedOrder);
    }

    @Transactional
    public CustomerOrderResponse updateStatus(
            Long id,
            UpdateOrderStatusRequest request
    ) {
        CustomerOrder order =
                findActiveOrderByIdAndCurrentUser(id);

        order.setStatus(request.status());
        order.setUpdatedAt(LocalDateTime.now());

        CustomerOrder updatedOrder =
                customerOrderRepository.save(order);

        return toResponse(updatedOrder);
    }

    @Transactional
    public void delete(Long id) {
        CustomerOrder order =
                findActiveOrderByIdAndCurrentUser(id);

        order.setActive(false);
        order.setUpdatedAt(LocalDateTime.now());

        customerOrderRepository.save(order);
    }

    public CustomerOrder findActiveOrderByIdAndCurrentUser(Long id) {
        Long companyId = currentUserService.getCurrentCompanyId();

        return customerOrderRepository
                .findByIdAndCompanyIdAndActiveTrue(id, companyId)
                .orElseThrow(() ->
                        new NotFoundException("Pedido não encontrado")
                );
    }

    private BigDecimal calculateItemTotal(
            Integer quantity,
            BigDecimal unitPrice
    ) {
        if (unitPrice == null) {
            return null;
        }
        return unitPrice.multiply(
                BigDecimal.valueOf(quantity)
        );
    }

    private BigDecimal calculateOrderTotal(List<OrderItem> items) {
        BigDecimal total = BigDecimal.ZERO;
        for (OrderItem item : items) {
            if (item.getTotalPrice() == null) {
                return null;
            }
            total = total.add(item.getTotalPrice());
        }
        return total;
    }

    private String generateOrderCode() {
        return "PED-" + System.currentTimeMillis();
    }

    private CustomerOrderResponse toResponse(CustomerOrder order) {

        List<OrderItemResponse> items = order.getItems()
                .stream()
                .map(this::toItemResponse)
                .toList();

        return new CustomerOrderResponse(
                order.getId(),
                order.getCode(),
                order.getCustomer().getId(),
                order.getCustomer().getName(),
                order.getCustomer().getCompanyName(),
                order.getUser().getId(),
                order.getStatus().name(),
                order.getTotalAmount(),
                order.getNotes(),
                order.getActive(),
                order.getCreatedAt(),
                order.getUpdatedAt(),
                items
        );
    }

    private OrderItemResponse toItemResponse(OrderItem item) {
        return new OrderItemResponse(
                item.getId(),
                item.getProduct().getId(),
                item.getProduct().getReference(),
                item.getProduct().getName(),
                item.getQuantity(),
                item.getUnitPrice(),
                item.getTotalPrice(),
                item.getCustomDescription()
        );
    }
}
