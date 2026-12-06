package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.CustomerOrderRequest;
import br.com.rafael.brindesmanager.dto.request.CreateCustomerOrderRequest;
import br.com.rafael.brindesmanager.dto.request.UpdateOrderStatusRequest;
import br.com.rafael.brindesmanager.dto.response.CustomerOrderResponse;
import br.com.rafael.brindesmanager.dto.response.OrderItemResponse;
import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.entity.CatalogVariant;
import br.com.rafael.brindesmanager.entity.Category;
import br.com.rafael.brindesmanager.entity.Customer;
import br.com.rafael.brindesmanager.entity.CustomerOrder;
import br.com.rafael.brindesmanager.entity.OrderItem;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.CategoryNameConflictException;
import br.com.rafael.brindesmanager.exception.ProductReferenceConflictException;
import br.com.rafael.brindesmanager.repository.CatalogVariantRepository;
import br.com.rafael.brindesmanager.repository.CustomerOrderRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
public class CustomerOrderService {

    private record Snapshot(String reference, String name) {}

    private final CustomerOrderRepository customerOrderRepository;
    private final CurrentUserService currentUserService;
    private final CustomerService customerService;
    private final ManualProductService manualProductService;
    private final CategoryService categoryService;
    private final CatalogVariantRepository variants;
    private final CatalogPricingService pricing;
    private final JdbcTemplate jdbc;

    @Transactional
    public CustomerOrderResponse create(CreateCustomerOrderRequest request) {
        return create(request, currentUserService.getCurrentUser(), false, null);
    }

    CustomerOrderResponse createFromQuote(CreateCustomerOrderRequest request, AppUser user, long sourceQuoteId) {
        return create(request, user, true, sourceQuoteId);
    }

    private CustomerOrderResponse create(CreateCustomerOrderRequest request, AppUser user, boolean imported, Long sourceQuoteId) {
        long company = user.getCompany().getId();
        Customer customer = request.customerDraft() != null
                ? customerService.createCustomer(request.customerDraft(), user)
                : customerService.findActiveCustomerByIdAndCompany(request.customerId(), company);

        CustomerOrder order = CustomerOrder.builder()
                .code(nextOrderCode(company))
                .origin(imported ? "LOJA_INTEGRADA" : "MANUAL")
                .unread(false)
                .sourceQuoteId(sourceQuoteId)
                .customer(customer)
                .user(user)
                .company(user.getCompany())
                .notes(request.notes())
                .build();

        if (!imported && request.items().stream().anyMatch(item -> item.unitPrice() != null)) {
            pricing.lockCompany(company);
        }
        Map<String, ManualProductService.ResolvedVariant> products =
                createCatalog(request.items(), request.productDrafts(), request.categoryDrafts());
        for (var item : request.items()) {
            ManualProductService.ResolvedVariant product = item.productId() == null
                    ? products.get(item.productDraftKey())
                    : resolveVariant(company, item.productId(), true);
            if (!imported) pricing.initializeFromOrder(company, product.variant(), item.unitPrice());
            addItem(order, product, item.quantity(), item.unitPrice(), item.customDescription(),
                    product.reference(), product.name());
        }
        return saveOrder(order);
    }

    private Map<String, ManualProductService.ResolvedVariant> createCatalog(
            List<CreateCustomerOrderRequest.Item> items,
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
        Map<String, ManualProductService.ResolvedVariant> createdProducts = new HashMap<>();
        for (var entry : products.entrySet()) {
            var draft = entry.getValue();
            Category category = draft.categoryId() != null
                    ? categoryService.lockActiveCategory(draft.categoryId())
                    : createdCategories.computeIfAbsent(draft.categoryDraftKey(),
                            key -> createCategory(categories.get(key).name()));
            try {
                createdProducts.put(entry.getKey(), manualProductService.createForOrder(
                        draft.reference(), draft.name(), draft.description(), draft.basePrice(), draft.supplierId(), category));
            } catch (DataIntegrityViolationException ex) {
                if (isConstraint(ex, "uk_catalog_products_manual_reference")
                        || isConstraint(ex, "uk_catalog_variants_manual_reference")) {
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

        String message = "LOJA_INTEGRADA".equals(order.getOrigin()) ? jdbc.query("""
                select nullif(btrim(draft->>'message'),'') from store_quotes where company_id=? and order_id=?
                """, (row, n) -> row.getString(1), order.getCompany().getId(), id)
                .stream().filter(Objects::nonNull).findFirst().orElse(null) : null;
        return toResponse(order, message);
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

        long company = currentUserService.getCurrentCompanyId();
        if (request.items().stream().anyMatch(item -> item.unitPrice() != null)) {
            pricing.lockCompany(company);
        }
        Map<String, ManualProductService.ResolvedVariant> products =
                createCatalog(request.items(), request.productDrafts(), request.categoryDrafts());
        Map<Long, Deque<Snapshot>> previous = snapshotsByVariant(order.getItems());
        order.setCustomer(customer);
        order.setNotes(request.notes());
        order.setUpdatedAt(LocalDateTime.now());

        order.clearItems();

        for (var item : request.items()) {
            ManualProductService.ResolvedVariant product = item.productId() == null
                    ? products.get(item.productDraftKey())
                    : resolveVariant(company, item.productId(),
                            !previous.containsKey(item.productId()));
            Snapshot snapshot = nextSnapshot(previous, product);
            if ("MANUAL".equals(order.getOrigin())) pricing.initializeFromOrder(company, product.variant(), item.unitPrice());
            addItem(order, product, item.quantity(), item.unitPrice(), item.customDescription(),
                    snapshot.reference(), snapshot.name());
        }
        return saveOrder(order);
    }

    private ManualProductService.ResolvedVariant resolveVariant(long company, long id, boolean activeOnly) {
        CatalogVariant variant = variants.findForOrder(company, id, activeOnly)
                .orElseThrow(() -> new NotFoundException("Produto não encontrado"));
        var label = variants.orderLabel(company, id);
        return new ManualProductService.ResolvedVariant(variant, label.getReference(), label.getName());
    }

    private Map<Long, Deque<Snapshot>> snapshotsByVariant(List<OrderItem> items) {
        Map<Long, Deque<Snapshot>> snapshots = new HashMap<>();
        for (OrderItem item : items) {
            snapshots.computeIfAbsent(item.getCatalogVariant().getId(), key -> new ArrayDeque<>())
                    .addLast(new Snapshot(item.getProductReference(), item.getProductName()));
        }
        return snapshots;
    }

    private Snapshot nextSnapshot(Map<Long, Deque<Snapshot>> snapshots,
                                  ManualProductService.ResolvedVariant product) {
        Deque<Snapshot> queue = snapshots.get(product.variant().getId());
        if (queue == null || queue.isEmpty()) {
            return new Snapshot(product.reference(), product.name());
        }
        Snapshot previous = queue.removeFirst();
        if (queue.isEmpty()) {
            snapshots.remove(product.variant().getId());
        }
        return new Snapshot(
                previous.reference() != null ? previous.reference() : product.reference(),
                previous.name() != null ? previous.name() : product.name());
    }

    private void addItem(CustomerOrder order, ManualProductService.ResolvedVariant product, Integer quantity,
                         BigDecimal unitPrice, String description, String reference, String name) {
        order.addItem(OrderItem.builder()
                .catalogVariant(product.variant())
                .productReference(reference)
                .productName(name)
                .quantity(quantity)
                .unitPrice(unitPrice)
                .totalPrice(calculateItemTotal(quantity, unitPrice))
                .customDescription(description)
                .build());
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
        jdbc.update("""
                update store_quotes set order_id = null, status = 'PENDING'
                where company_id = ? and order_id = ?
                """, order.getCompany().getId(), order.getId());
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

    private String nextOrderCode(long companyId) {
        Long nextNumber = jdbc.queryForObject("""
                insert into company_order_sequences (company_id, last_number)
                values (?, 1)
                on conflict (company_id) do update
                set last_number = company_order_sequences.last_number + 1
                returning last_number
                """, Long.class, companyId);
        return String.format("%06d", nextNumber);
    }

    private CustomerOrderResponse toResponse(CustomerOrder order) {
        return toResponse(order, null);
    }

    private CustomerOrderResponse toResponse(CustomerOrder order, String customerMessage) {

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
                order.getOrigin(),
                order.isUnread(),
                order.getTotalAmount(),
                order.getNotes(),
                customerMessage,
                order.getActive(),
                order.getCreatedAt(),
                order.getUpdatedAt(),
                items
        );
    }

    private OrderItemResponse toItemResponse(OrderItem item) {
        CatalogVariant variant = item.getCatalogVariant();
        return new OrderItemResponse(
                item.getId(),
                variant.getId(),
                item.getProductReference(),
                item.getProductName(),
                item.getQuantity(),
                item.getUnitPrice(),
                item.getTotalPrice(),
                item.getCustomDescription()
        );
    }
}
