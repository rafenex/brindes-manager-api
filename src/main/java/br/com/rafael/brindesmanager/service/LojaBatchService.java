package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.CatalogQueryRepository;
import br.com.rafael.brindesmanager.repository.LojaPublicationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LojaBatchService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CatalogQueryRepository catalog;
    private final CatalogPricingService pricing;
    private final LojaIntegradaPublicationService publication;
    private final LojaPublicationRepository links;

    @Value("${app.loja.batch.enabled:true}")
    private boolean workerEnabled;

    public enum Operation { PUBLISH, UPDATE, WITHDRAW }

    public record Preview(int total, long eligible, long alreadyPublished, long invalid, long unpriced,
                          List<PriceLine> prices, List<Issue> issues, List<ProductLine> products, List<ProductLine> unconfirmedStock) {}
    public record ProductLine(long productId, String reference) {}
    public record PriceLine(long productId, String reference, BigDecimal salePrice) {}
    public record History(long id, String state, OffsetDateTime createdAt, Operation operation) {}
    public record Issue(long productId, String reference, String reason) {}
    public record Progress(long id, String state, int total, int pending, int published,
                           int skipped, int failed, int canceled, List<Issue> issues, Operation operation, List<Issue> warnings) {}
    private record Item(long productId, String reference, String reason, boolean published, boolean unpriced, BigDecimal price, boolean unconfirmedStock) {}
    private record BatchCounts(String state, int total, int pending, int published, int skipped, int failed,
                               int canceled, Operation operation) {}
    private record BatchMessage(Issue issue, boolean warning) {}
    private record Claim(long job, long company, long product, UUID token, Operation operation) {}

    public List<Long> selection(long company, String query, String source, Boolean priced, Long supplier, Long category) {
        return catalog.selection(company, query, source, priced, supplier, category);
    }

    private List<Long> checkedIds(long company, List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BusinessException("Selecione os produtos.");
        }
        var available = new HashSet<>(selection(company, null, null, null, null, null));
        if (!available.containsAll(ids)) throw new NotFoundException("Produto fora do catálogo da empresa.");
        return ids.stream().distinct().toList();
    }

    private List<Item> items(long company, List<Long> ids, BigDecimal markup, Operation operation) {
        if (markup != null) CatalogPricingService.validateMarkup(markup);
        var selected = checkedIds(company, ids);
        var groups = catalog.selectedGroups(company, selected);
        if (groups.size() != selected.size()) throw new NotFoundException("A seleção mudou. Revise os produtos.");
        var states = links.statuses(company, selected);
        var variants = catalog.variants(company, groups).stream().collect(Collectors.groupingBy(
                CatalogQueryRepository.GroupVariant::productId,
                Collectors.mapping(CatalogQueryRepository.GroupVariant::variant, Collectors.toList())));
        return groups.stream().map(group -> {
            var productVariants = variants.getOrDefault(group.id(), List.of());
            boolean unconfirmedStock = operation != Operation.WITHDRAW
                    && productVariants.stream().anyMatch(variant -> "UNCONFIRMED".equals(variant.confirmationStatus()));
            var state = states.get(group.id());
            boolean published = state != null && state.canWithdraw();
            if (operation != Operation.PUBLISH) {
                String reason = !published ? "Produto não publicado." :
                        operation == Operation.UPDATE ? LojaIntegradaPublicationService.updateBlockReason(
                                group, productVariants) : null;
                if (reason == null && links.link(company, group.id(), null).externalId() == null) {
                    reason = "Produto sem vínculo externo.";
                }
                return new Item(group.id(), group.reference(), reason, false, false, null, unconfirmedStock);
            }
            String reason = published ? "Produto já publicado." : LojaIntegradaPublicationService.publicationBlockReason(
                    group, productVariants, group.salePrice() != null);
            boolean unpriced = group.salePrice() == null;
            BigDecimal price = null;
            if (reason == null && unpriced) {
                try {
                    BigDecimal calculated = pricing.previewUnpriced(company, group.id(), markup == null ? BigDecimal.ZERO : markup);
                    if (markup != null) price = calculated;
                    if (calculated == null) throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "O preço mudou. Atualize a prévia.");
                } catch (BusinessException | NotFoundException failure) {
                    reason = failure.getMessage();
                }
            }
            return new Item(group.id(), group.reference(), reason, published, unpriced, price, unconfirmedStock);
        }).toList();
    }

    public Preview preview(long company, List<Long> ids, BigDecimal markup) {
        return preview(company, ids, markup, Operation.PUBLISH);
    }

    public Preview preview(long company, List<Long> ids, BigDecimal markup, Operation operation) {
        var selection = items(company, ids, operation == Operation.PUBLISH ? markup : null, operation);
        return new Preview(selection.size(), selection.stream().filter(i -> i.reason() == null && (!i.unpriced() || i.price() != null)).count(),
                selection.stream().filter(Item::published).count(),
                selection.stream().filter(i -> !i.published() && i.reason() != null).count(),
                selection.stream().filter(i -> i.unpriced() && i.reason() == null).count(),
                selection.stream().filter(i -> i.price() != null).map(i -> new PriceLine(i.productId(), i.reference(), i.price())).toList(),
                selection.stream().filter(i -> i.reason() != null)
                        .map(i -> new Issue(i.productId(), i.reference(), i.reason())).toList(),
                operation == Operation.PUBLISH ? List.of() : selection.stream().filter(i -> i.reason() == null)
                        .map(i -> new ProductLine(i.productId(), i.reference())).toList(),
                selection.stream().filter(i -> i.reason() == null && i.unconfirmedStock())
                        .map(i -> new ProductLine(i.productId(), i.reference())).toList());
    }

    public List<History> history(long company) {
        return jdbc.query("""
                select id,state,created_at,operation from loja_batch_jobs where company_id=? order by id desc
                """, (row, n) -> new History(row.getLong(1), row.getString(2), row.getObject(3, OffsetDateTime.class), Operation.valueOf(row.getString(4))),
                company);
    }

    @Transactional
    public Progress start(long company, List<Long> ids, BigDecimal markup) {
        return start(company, ids, markup, Operation.PUBLISH);
    }

    @Transactional
    public Progress start(long company, List<Long> ids, BigDecimal markup, Operation operation) {
        pricing.lockCompany(company);
        var selection = items(company, ids, operation == Operation.PUBLISH ? markup : null, operation);
        if (markup == null && selection.stream().anyMatch(i -> i.unpriced() && i.reason() == null)) {
            throw new BusinessException("Informe o acréscimo para os produtos sem preço.");
        }
        long job;
        try {
            job = jdbc.queryForObject("""
                    insert into loja_batch_jobs(company_id,state,operation) values (?,?,?) returning id
                    """, Long.class, company, selection.stream().anyMatch(i -> i.reason() == null) ? "ACTIVE" : "DONE", operation.name());
        } catch (DuplicateKeyException error) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Já existe um lote em aberto para a empresa.");
        }
        for (var item : selection) {
            if (item.price() != null) pricing.priceIfMissing(company, item.productId(), markup);
        }
        jdbc.batchUpdate("""
                insert into loja_batch_items(job_id,product_id,reference,state,reason) values (?,?,?,?,?)
                """, selection, 250, (statement, item) -> {
            statement.setLong(1, job);
            statement.setLong(2, item.productId());
            statement.setString(3, item.reference());
            statement.setString(4, item.reason() == null ? "PENDING" : "SKIPPED");
            statement.setString(5, item.reason());
        });
        return progress(company, job);
    }

    public Progress latest(long company) {
        return jdbc.queryForList("""
                select id from loja_batch_jobs where company_id=?
                order by (state in ('ACTIVE','PAUSED')) desc, id desc limit 1
                """, Long.class, company).stream().findFirst().map(id -> progress(company, id)).orElse(null);
    }

    public Progress progress(long company, long job) {
        var counts = jdbc.query("""
                select j.state,count(i.product_id),
                       count(*) filter (where i.state in ('PENDING','RUNNING')),
                       count(*) filter (where i.state='PUBLISHED'), count(*) filter (where i.state='SKIPPED'),
                       count(*) filter (where i.state='FAILED'), count(*) filter (where i.state='CANCELED'), j.operation
                from loja_batch_jobs j left join loja_batch_items i on i.job_id=j.id
                where j.company_id=? and j.id=? group by j.id
                """, (row, n) -> new BatchCounts(row.getString(1), row.getInt(2), row.getInt(3),
                row.getInt(4), row.getInt(5), row.getInt(6), row.getInt(7), Operation.valueOf(row.getString(8))),
                company, job).stream().findFirst().orElseThrow(() -> new NotFoundException("Lote não encontrado."));

        // Read messages after the counters so the final poll includes the last completed item's warnings.
        var messages = jdbc.query("""
                select i.product_id,i.reference,i.reason,i.state='PUBLISHED'
                from loja_batch_items i join loja_batch_jobs j on j.id=i.job_id
                where j.company_id=? and j.id=? and i.reason is not null
                  and i.state in ('FAILED','SKIPPED','PENDING','PUBLISHED') order by i.product_id
                """, (row, n) -> new BatchMessage(new Issue(row.getLong(1), row.getString(2), row.getString(3)),
                row.getBoolean(4)), company, job).stream().collect(Collectors.partitioningBy(
                BatchMessage::warning, Collectors.mapping(BatchMessage::issue, Collectors.toList())));
        return new Progress(job, counts.state(), counts.total(), counts.pending(), counts.published(), counts.skipped(),
                counts.failed(), counts.canceled(), messages.get(false), counts.operation(), messages.get(true));
    }

    @Transactional
    public Progress control(long company, long job, String action) {
        var current = progress(company, job);
        String state = switch (action) {
            case "pause" -> current.state().equals("ACTIVE") ? "PAUSED" : null;
            case "resume" -> current.state().equals("PAUSED") ? "ACTIVE" : null;
            case "cancel" -> List.of("ACTIVE", "PAUSED").contains(current.state()) ? "CANCELED" : null;
            case "retry" -> List.of("DONE", "CANCELED").contains(current.state()) && current.pending() == 0
                    && current.failed() > 0 ? "ACTIVE" : null;
            default -> null;
        };
        if (state == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Ação indisponível no estado do lote.");
        try {
            if (jdbc.update("update loja_batch_jobs set state=? where company_id=? and id=? and state=?",
                    state, company, job, current.state()) != 1) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "O estado do lote mudou.");
            }
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Já existe outro lote em aberto.");
        }
        if ("cancel".equals(action)) {
            jdbc.update("update loja_batch_items set state='CANCELED' where job_id=? and state='PENDING'", job);
        }
        if ("retry".equals(action)) {
            jdbc.update("""
                    update loja_batch_items set state='PENDING',reason=null,next_attempt=now()
                    where job_id=? and state='FAILED'
                    """, job);
        }
        return progress(company, job);
    }

    @Scheduled(fixedDelayString = "${app.loja.batch.poll-ms:1000}")
    public void tick() {
        if (!workerEnabled) return;
        processNext();
    }

    void processNext() {
        jdbc.update("""
                update loja_batch_items i set state='CANCELED',claim=null,lease_until=null
                from loja_batch_jobs j where j.id=i.job_id and j.state='CANCELED'
                  and i.state='RUNNING' and i.lease_until <= clock_timestamp()
                """);
        UUID token = UUID.randomUUID();
        var claimed = jdbc.query("""
                with job as (
                    select j.id,j.company_id,j.operation from loja_batch_jobs j where j.state='ACTIVE'
                    and exists(select 1 from loja_batch_items i where i.job_id=j.id and
                        ((i.state='PENDING' and i.next_attempt<=clock_timestamp()) or
                         (i.state='RUNNING' and i.lease_until<=clock_timestamp())))
                    and not exists(select 1 from loja_batch_items i where i.job_id=j.id and
                        i.state='RUNNING' and i.lease_until>clock_timestamp())
                    order by j.id limit 1 for update skip locked
                ), item as (
                    select i.job_id,i.product_id from loja_batch_items i join job j on j.id=i.job_id
                    where (i.state='PENDING' and i.next_attempt<=clock_timestamp())
                       or (i.state='RUNNING' and i.lease_until<=clock_timestamp())
                    order by i.product_id limit 1
                )
                update loja_batch_items i set state='RUNNING',claim=?,lease_until=clock_timestamp()+interval '2 minutes'
                from item,job where i.job_id=item.job_id and i.product_id=item.product_id
                returning i.job_id,job.company_id,i.product_id,job.operation
                """, (row, n) -> new Claim(row.getLong(1), row.getLong(2), row.getLong(3), token, Operation.valueOf(row.getString(4))), token);
        if (claimed.isEmpty()) return;
        var claim = claimed.getFirst();
        try {
            if (claim.operation() != Operation.PUBLISH) {
                if (!publication.isPublished(claim.company(), claim.product())) {
                    // A recovered withdrawal may already have committed its local status.
                    var status = links.statuses(claim.company(), List.of(claim.product())).get(claim.product());
                    boolean withdrawn = claim.operation() == Operation.WITHDRAW
                            && status != null && "WITHDRAWN".equals(status.state());
                    complete(claim, withdrawn ? "PUBLISHED" : "SKIPPED", withdrawn ? null : "Produto não publicado.", 0);
                    return;
                }
                var result = claim.operation() == Operation.UPDATE
                        ? publication.update(claim.company(), claim.product(), () -> renew(claim))
                        : publication.withdraw(claim.company(), claim.product(), () -> renew(claim));
                complete(claim, result == null ? "SKIPPED" : "PUBLISHED",
                        result == null ? "Produto não publicado." : warningReason(result), 0);
                return;
            }
            if (publication.isPublished(claim.company(), claim.product())) {
                complete(claim, "SKIPPED", "Produto já publicado.", 0);
                return;
            }
            String reason = publication.blockReason(claim.company(), claim.product());
            if (reason != null) {
                complete(claim, "SKIPPED", reason, 0);
                return;
            }
            var result = publication.publish(claim.company(), claim.product(), true, () -> renew(claim));
            complete(claim, result == null ? "SKIPPED" : "PUBLISHED",
                    result == null ? "Produto já publicado." : warningReason(result), 0);
        } catch (LojaRequestGate.Limited limited) {
            complete(claim, "PENDING", limited.getReason(), limited.seconds());
        } catch (ResponseStatusException failure) {
            if (failure.getStatusCode().value() == 429) complete(claim, "PENDING", failure.getReason(), 60);
            else complete(claim, "FAILED", failure.getReason(), 0);
        } catch (BusinessException failure) {
            complete(claim, "FAILED", failure.getMessage(), 0);
        } catch (NotFoundException failure) {
            complete(claim, "SKIPPED", "Produto não está mais no catálogo.", 0);
        } catch (RuntimeException failure) {
            complete(claim, "FAILED", "Não foi possível concluir a operação.", 0);
        }
    }

    private String warningReason(LojaPublicationRepository.Status result) {
        return result.warnings().isEmpty() ? null : String.join("\n", result.warnings());
    }

    private void renew(Claim claim) {
        if (jdbc.update("""
                update loja_batch_items set lease_until=clock_timestamp()+interval '2 minutes'
                where job_id=? and product_id=? and claim=? and lease_until>clock_timestamp()
                """, claim.job(), claim.product(), claim.token()) != 1) {
            throw new IllegalStateException("Concessão do lote expirada.");
        }
    }

    private void complete(Claim claim, String state, String reason, long delay) {
        transactions.executeWithoutResult(transaction -> {
            String jobState = jdbc.queryForObject("select state from loja_batch_jobs where id=? for update",
                    String.class, claim.job());
            jdbc.update("""
                    update loja_batch_items set state=?,reason=?,lease_until=null,claim=null,
                        next_attempt=clock_timestamp()+(? * interval '1 second')
                    where job_id=? and product_id=? and claim=?
                    """, "CANCELED".equals(jobState) && "PENDING".equals(state) ? "CANCELED" : state,
                    reason, delay, claim.job(), claim.product(), claim.token());
            jdbc.update("""
                    update loja_batch_jobs j set state='DONE' where id=? and state in ('ACTIVE','PAUSED')
                    and not exists(select 1 from loja_batch_items i where i.job_id=j.id and i.state in ('PENDING','RUNNING'))
                    """, claim.job());
        });
    }
}
