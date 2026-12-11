package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.repository.CatalogQueryRepository;
import br.com.rafael.brindesmanager.repository.CatalogQueryRepository.Variant;
import br.com.rafael.brindesmanager.repository.LojaPublicationRepository;
import br.com.rafael.brindesmanager.repository.XbzCatalogSyncRepository.Summary;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class CatalogQueryService {
    public record Item(Long id, String source, String reference, String name, String description,
                       Boolean active, Long categoryId, String categoryName,
                       BigDecimal markupPercent, List<String> imageUrls, List<Variant> variants,
                       String publicationStatus, String publicationError, boolean canWithdraw,
                       String publicationBlockReason, boolean ownSitePublished) {}

    public record Page(List<Item> items, int page, int size, long totalItems, Summary lastSync) {}

    public static final String MANUAL = "MANUAL";
    public static final String XBZ = "XBZ";
    public static final String LOJA_INTEGRADA = "LOJA_INTEGRADA";

    private final CatalogQueryRepository catalog;
    private final LojaPublicationRepository publications;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page read(long company, int page, int size, String query, String source) {
        return read(company, page, size, query, source, null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page read(long company, int page, int size, String query, String source, Boolean priced) {
        return read(company, page, size, query, source, priced, false, null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page read(long company, int page, int size, String query, String source, Boolean priced,
                     boolean orderSelection, Long supplierId) {
        return read(company, page, size, query, source, priced, orderSelection, supplierId, null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page read(long company, int page, int size, String query, String source, Boolean priced,
                     boolean orderSelection, Long supplierId, Long categoryId) {
        return read(company, page, size, query, source, priced, orderSelection, supplierId, categoryId,
                CatalogQueryRepository.Sort.DEFAULT);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page read(long company, int page, int size, String query, String source, Boolean priced,
                     boolean orderSelection, Long supplierId, Long categoryId, CatalogQueryRepository.Sort sort) {
        if (page < 0 || size < 1 || size > 100) {
            throw new BusinessException("Paginação inválida");
        }
        String normalizedSource = normalizeSource(source);
        String search = query == null ? "" : query.strip();
        long offset = (long) page * size;
        var groupPage = resolveGroups(company, search, normalizedSource, priced, size, offset,
                orderSelection, supplierId, categoryId, sort);
        var groups = groupPage.groups();
        var variants = new HashMap<Long, List<Variant>>();
        var matchingVariants = orderSelection || supplierId != null
                ? catalog.variants(company, groups, orderSelection, supplierId) : catalog.variants(company, groups);
        for (var result : matchingVariants) {
            variants.computeIfAbsent(result.productId(), ignored -> new ArrayList<>()).add(result.variant());
        }
        var states = publications.statuses(company, groups.stream().map(CatalogQueryRepository.Group::id).toList());
        var items = groups.stream().map(group -> {
            var state = states.get(group.id());
            var productVariants = variants.getOrDefault(group.id(), List.of());
            return new Item(group.id(), group.source(), group.reference(), group.name(), group.description(),
                    group.active(), group.categoryId(), group.categoryName(), group.markupPercent(), group.imageUrls(),
                    productVariants, state == null ? "NOT_PUBLISHED" : state.state(),
                    state == null ? null : state.error(), state != null && state.canWithdraw(),
                    LojaIntegradaPublicationService.publicationBlockReason(group, productVariants),
                    group.ownSitePublished());
        }).toList();
        return new Page(items, page, size, groupPage.total(), groupPage.lastSync());
    }

    private CatalogQueryRepository.GroupPage resolveGroups(long company, String search, String normalizedSource,
                                                         Boolean priced, int size, long offset,
                                                         boolean orderSelection, Long supplierId,
                                                         Long categoryId, CatalogQueryRepository.Sort sort) {
        if (!CatalogQueryRepository.Sort.DEFAULT.equals(sort)) {
            return catalog.groups(company, search, normalizedSource, priced, size, offset, orderSelection,
                    supplierId, categoryId, sort);
        }
        if (!orderSelection && supplierId == null && categoryId == null) {
            return priced == null
                    ? catalog.groups(company, search, normalizedSource, size, offset)
                    : catalog.groups(company, search, normalizedSource, priced, size, offset);
        }
        if (categoryId == null) {
            return catalog.groups(company, search, normalizedSource, priced, size, offset, orderSelection, supplierId);
        }
        return catalog.groups(company, search, normalizedSource, priced, size, offset,
                orderSelection, supplierId, categoryId);
    }

    private String normalizeSource(String source) {
        if (source == null || source.isBlank()) {
            return null;
        }
        String normalized = source.strip().toUpperCase(Locale.ROOT);
        if (!MANUAL.equals(normalized) && !XBZ.equals(normalized) && !LOJA_INTEGRADA.equals(normalized)) {
            throw new BusinessException("Origem inválida");
        }
        return normalized;
    }
}
