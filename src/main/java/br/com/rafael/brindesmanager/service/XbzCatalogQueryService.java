package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.repository.XbzCatalogQueryRepository;
import br.com.rafael.brindesmanager.repository.XbzCatalogQueryRepository.Variant;
import br.com.rafael.brindesmanager.repository.XbzCatalogSyncRepository;
import br.com.rafael.brindesmanager.repository.XbzCatalogSyncRepository.Summary;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

@Service
@RequiredArgsConstructor
public class XbzCatalogQueryService {
    public record Item(String codigoAmigavel, String name, List<Variant> variants) {}
    public record Page(List<Item> items, int page, int size, long totalItems, Summary lastSync) {}

    private final XbzCatalogQueryRepository catalog;
    private final XbzCatalogSyncRepository sync;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page read(long company, int page, int size, String query) {
        String search = query.strip();
        long total = catalog.count(company, search);
        var groups = catalog.groups(company, search, size, (long) page * size);
        var variants = new HashMap<String, List<Variant>>();
        for (var result : catalog.variants(company, groups)) {
            variants.computeIfAbsent(result.reference(), ignored -> new ArrayList<>()).add(result.variant());
        }
        var items = groups.stream().map(group -> new Item(group.codigoAmigavel(), group.name(),
                variants.getOrDefault(group.codigoAmigavel(), List.of()))).toList();
        return new Page(items, page, size, total, sync.summary(company));
    }
}
