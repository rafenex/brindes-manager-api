package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.CreateCustomerOrderRequest;
import br.com.rafael.brindesmanager.dto.request.CustomerRequest;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.service.GmailQuoteParser.Draft;
import br.com.rafael.brindesmanager.service.GmailQuoteParser.Line;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validator;
import br.com.rafael.brindesmanager.repository.AppUserRepository;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.PlatformTransactionManager;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class StoreQuoteService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Validator validator;
    private final CustomerOrderService orders;
    private final AppUserRepository users;
    private final PlatformTransactionManager transactionManager;
    private final NotificationService notifications;

    public record Summary(long id, String subject, OffsetDateTime receivedAt, String status, Long orderId, String pendingReason) {}
    public record Quote(long id, String subject, String sender, OffsetDateTime receivedAt, String status,
                        Long orderId, String original, Draft draft, Long matchedCustomerId, String pendingReason) {
        @Override public String toString() { return "Store quote #" + id; }
    }
    private record Candidate(long id, String parent, String reference, boolean simple) {}

    boolean exists(long company, String mailbox, String id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from store_quotes where company_id=? and mailbox=? and message_id=?)
                """, Boolean.class, company, mailbox, id));
    }

    boolean importMessage(long company, String mailbox, String expectedSender, String id, JsonNode message) {
        if (message == null || !message.has("payload")) throw new GmailClient.Failure(false);
        String subject = GmailQuoteParser.header(message, "Subject");
        String sender = GmailQuoteParser.header(message, "From");
        int start = sender.lastIndexOf('<');
        String address = start >= 0 && sender.strip().endsWith(">")
                ? sender.strip().substring(start + 1, sender.strip().length() - 1).strip() : sender.strip();
        if (!expectedSender.equalsIgnoreCase(address) || !GmailQuoteParser.normalize(subject).contains("orcamento")) return false;
        GmailQuoteParser.Content content;
        try {
            content = GmailQuoteParser.content(message);
        } catch (IllegalArgumentException invalidBody) {
            content = new GmailQuoteParser.Content(message.path("payload").toString(), "", "");
        }
        var draft = GmailQuoteParser.parse(content);
        var candidates = draft.items().isEmpty() ? List.<Candidate>of() : linkedVariants(company);
        var linked = draft.items().stream().map(item -> new Line(item.name(), item.sku(), item.variation(),
                item.quantity(), item.unitPrice(), item.total(), matchSku(candidates, item.sku()))).toList();
        var resolved = new Draft(draft.name(), draft.document(), draft.email(), draft.phone(), draft.postalCode(),
                draft.message(), draft.total(), linked);
        long timestamp = message.path("internalDate").asLong(0);
        var received = timestamp > 0 ? Instant.ofEpochMilli(timestamp).atOffset(ZoneOffset.UTC) : OffsetDateTime.now();
        return jdbc.update("""
                insert into store_quotes(company_id,mailbox,message_id,subject,sender,received_at,original,draft)
                values (?,?,?,?,?,?,?,?::jsonb) on conflict (company_id,mailbox,message_id) do nothing
                """, company, mailbox, id, subject, sender, received, content.html().isBlank() ? content.original() : content.html(), mapper.valueToTree(resolved).toString()) == 1;
    }

    private List<Candidate> linkedVariants(long company) {
        return jdbc.query("""
                select distinct v.id,coalesce(cp.display_reference,p.reference) parent,
                    case when cv.simple then coalesce(cp.display_reference,p.reference)
                         when cv.edited then coalesce(cv.display_reference,cp.display_reference,p.reference)
                         else v.reference end reference,
                    cv.simple or coalesce(lv.external_id,v.loja_integrada_id)=lp.external_id as simple
                from catalog_company_variants cv
                join catalog_variants v on v.id=cv.variant_id
                join catalog_products p on p.id=v.product_id
                join catalog_company_products cp on cp.company_id=cv.company_id and cp.product_id=p.id
                left join loja_publications lp on lp.company_id=cv.company_id and lp.product_id=p.id
                left join loja_publication_variants lv on lv.company_id=cv.company_id and lv.product_id=p.id and lv.variant_id=v.id
                where cv.company_id=? and (lv.external_id is not null or (p.owner_company_id=cv.company_id and v.loja_integrada_id is not null))
                """, (r, n) -> new Candidate(r.getLong(1), r.getString(2), r.getString(3), r.getBoolean(4)), company);
    }

    private static Long matchSku(List<Candidate> candidates, String sku) {
        if (sku == null || sku.isBlank()) return null;
        var matches = candidates.stream().filter(candidate -> {
            String parent = candidate.parent().strip();
            String reference = Objects.toString(candidate.reference(), "").strip();
            if (candidate.simple()) reference = parent;
            else if (reference.isEmpty() || reference.equalsIgnoreCase(parent)) reference = parent + "-" + candidate.id();
            try {
                return sku.strip().equalsIgnoreCase(LojaIntegradaPublicationService.normalizeSku(reference));
            } catch (ResponseStatusException malformed) {
                return false;
            }
        }).map(Candidate::id).distinct().limit(2).toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    public List<Summary> list(long company, int page) {
        return jdbc.query("""
                select id,subject,received_at,status,order_id,pending_reason from store_quotes where company_id=? and order_id is null and status<>'CONVERTED'
                order by received_at desc,id desc limit 50 offset ?
                """, (r, n) -> new Summary(r.getLong("id"), r.getString("subject"), r.getObject("received_at", OffsetDateTime.class),
                r.getString("status"), r.getObject("order_id", Long.class), r.getString("pending_reason")), company, 50L * Math.max(0, page));
    }

    public Quote read(long company, long id) {
        return get(company, id, false);
    }

    public Quote edit(long company, long id, Draft draft) {
        var tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> saveDraft(company, id, draft));
        promote(company, id);
        return read(company, id);
    }

    private void saveDraft(long company, long id, Draft draft) {
        var quote = get(company, id, true);
        editable(quote);
        if (draft.items() == null || draft.items().size() > 500 || draft.items().stream().anyMatch(Objects::isNull)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Revise a lista de itens.");
        }
        for (var item : draft.items()) {
            if (item.variantId() != null && !Boolean.TRUE.equals(jdbc.queryForObject("""
                    select exists(select 1 from catalog_company_variants where company_id=? and variant_id=? and not hidden)
                    """, Boolean.class, company, item.variantId()))) {
                throw new NotFoundException("Variação não encontrada no catálogo da empresa.");
            }
        }
        jdbc.update("update store_quotes set draft=?::jsonb,status='PENDING',pending_reason=null where company_id=? and id=?",
                mapper.valueToTree(draft).toString(), company, id);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverLocalQuotes() {
        var companies = jdbc.queryForList("""
                select distinct company_id from store_quotes where order_id is null and status in ('PENDING','ACCEPTED')
                """, Long.class);
        companies.forEach(this::reconcile);
        recoverImportedVariations();
        recoverCustomerMessages();
    }

    private void recoverCustomerMessages() {
        var tx = new TransactionTemplate(transactionManager);
        var ids = jdbc.queryForList("""
                select q.id from store_quotes q left join customer_orders o on o.id=q.order_id and o.company_id=q.company_id
                where nullif(btrim(q.draft->>'message'),'') is null
                   or (o.origin='LOJA_INTEGRADA' and o.updated_at is null and o.notes=q.draft->>'message')
                """, Long.class);
        for (long id : ids) {
            tx.executeWithoutResult(status -> jdbc.query("""
                    select company_id,original,draft->>'message' as message,order_id
                    from store_quotes where id=? for update
                    """, (org.springframework.jdbc.core.RowCallbackHandler) row -> {
                long company = row.getLong("company_id");
                String previous = row.getString("message");
                Long order = row.getObject("order_id", Long.class);
                if (blank(previous)) {
                    String message = GmailQuoteParser.parseStored(row.getString("original")).message();
                    if (!blank(message)) {
                        jdbc.update("""
                                update store_quotes set draft=jsonb_set(draft,'{message}',to_jsonb(?::text))
                                where company_id=? and id=?
                                """, message, company, id);
                    }
                } else if (order != null) {
                    jdbc.update("""
                            update customer_orders set notes=null where id=? and company_id=? and origin='LOJA_INTEGRADA'
                              and updated_at is null and notes=?
                            """, order, company, previous);
                }
            }, id));
        }
    }

    private void recoverImportedVariations() {
        var tx = new TransactionTemplate(transactionManager);
        var requests = jdbc.query("""
                select q.company_id,q.id from store_quotes q join customer_orders o on o.id=q.order_id
                where o.company_id=q.company_id and o.origin='LOJA_INTEGRADA' and o.status='BUDGET' and o.updated_at is null
                  and exists(select 1 from jsonb_array_elements(q.draft->'items') item
                      where nullif(item->>'variation','') is null and item->>'name' ~* ' - (cor|tamanho|variação):')
                """, (r, n) -> java.util.Map.entry(r.getLong(1), r.getLong(2)));
        for (var request : requests) {
            tx.executeWithoutResult(status -> {
                var quote = get(request.getKey(), request.getValue(), true);
                var draft = recoveredDraft(quote, request.getKey());
                for (var item : draft.items()) {
                    if (item.variantId() == null || blank(item.variation())
                            || draft.items().stream().filter(line -> Objects.equals(line.variantId(), item.variantId())).count() != 1) continue;
                    jdbc.update("""
                            update order_items i set custom_description=? from customer_orders o
                            where i.order_id=o.id and o.id=? and o.company_id=? and o.updated_at is null
                              and o.origin='LOJA_INTEGRADA' and o.status='BUDGET' and i.catalog_variant_id=?
                              and nullif(btrim(i.custom_description),'') is null
                            """, item.variation(), quote.orderId(), request.getKey(), item.variantId());
                }
                jdbc.update("update store_quotes set draft=?::jsonb where company_id=? and id=?",
                        mapper.valueToTree(draft).toString(), request.getKey(), request.getValue());
            });
        }
    }

    void reconcile(long company) {
        var ids = jdbc.queryForList("""
                select id from store_quotes where company_id=? and order_id is null and status in ('PENDING','ACCEPTED')
                order by received_at,id
                """, Long.class, company);
        ids.forEach(id -> promote(company, id));
    }

    private void promote(long company, long id) {
        var tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        try {
            tx.executeWithoutResult(status -> createBudget(company, id));
        } catch (NotFoundException | ResponseStatusException | org.springframework.dao.DataIntegrityViolationException error) {
            tx.executeWithoutResult(status -> pending(company, id, "Revise os vínculos e dados cadastrais antes de importar."));
        }
    }

    private void createBudget(long company, long id) {
        // Serialize customer matching and creation across messages from this company.
        jdbc.query("select pg_advisory_xact_lock(?,?)", rs -> {}, 29002, Long.hashCode(company));
        var quote = get(company, id, true);
        if (quote.orderId() != null || "CONVERTED".equals(quote.status()) || "REJECTED".equals(quote.status())) return;
        Draft draft = recoveredDraft(quote, company);
        jdbc.update("update store_quotes set draft=?::jsonb where company_id=? and id=?",
                mapper.valueToTree(draft).toString(), company, id);
        if (draft.items().isEmpty() || draft.items().stream().anyMatch(item -> item.variantId() == null
                || item.quantity() == null || item.quantity() < 1 || item.unitPrice() == null || item.unitPrice().signum() <= 0)) {
            pending(company, id, "Há itens sem vínculo, quantidade ou preço unitário válido.");
            return;
        }
        var matches = customerMatches(company, draft);
        String document = digits(draft.document());
        if (matches.size() > 1 || matches.size() == 1 && (!matches.getFirst().active()
                || !document.isBlank() && !matches.getFirst().document().isBlank()
                && !document.equals(matches.getFirst().document()))) {
            pending(company, id, "Os dados do cliente são ambíguos ou pertencem a um cadastro inativo.");
            return;
        }
        Long customerId = matches.isEmpty() ? null : matches.getFirst().id();
        if (customerId == null && digits(draft.document()).isBlank()
                && blank(draft.email()) && digits(draft.phone()).isBlank()) {
            pending(company, id, "Informe CPF/CNPJ, e-mail ou telefone para cadastrar o cliente.");
            return;
        }
        CustomerRequest customer = customerId == null ? new CustomerRequest(draft.name(), draft.name(), draft.postalCode(),
                null, null, null, null, null, null, draft.document(), draft.email(), draft.phone()) : null;
        var items = draft.items().stream().map(item -> new CreateCustomerOrderRequest.Item(
                item.variantId(), null, item.quantity(), item.unitPrice(), item.variation())).toList();
        var request = new CreateCustomerOrderRequest(customerId, customer, null, items, List.of(), List.of());
        if (!validator.validate(request).isEmpty()) {
            pending(company, id, "Revise os dados obrigatórios do cliente, dos itens ou da mensagem.");
            return;
        }
        var administrators = jdbc.queryForList("""
                select id from app_users where company_id=? and active and deleted_at is null and role='ADMIN'
                order by id limit 1
                """, Long.class, company);
        var actor = administrators.isEmpty() ? null : users.findByIdAndActiveTrue(administrators.getFirst()).orElse(null);
        if (actor == null) {
            pending(company, id, "A empresa precisa de um administrador ativo.");
            return;
        }
        var order = orders.createStoreBudget(request, actor);
        jdbc.update("""
                update store_quotes set status='CONVERTED',order_id=?,pending_reason=null where company_id=? and id=?
                """, order.id(), company, id);
        if (notifications != null) {
            notifications.notifyNewQuoteOrder(company, id, order.id(), draft.name());
        }
    }

    private Draft recoveredDraft(Quote quote, long company) {
        Draft saved = quote.draft();
        Draft source = GmailQuoteParser.parseStored(quote.original());
        var input = saved.items().isEmpty() ? source.items() : saved.items();
        var candidates = input.stream().anyMatch(item -> item.variantId() == null) ? linkedVariants(company) : List.<Candidate>of();
        var lines = input.stream().map(GmailQuoteParser::recoverVariation).map(item -> {
            var match = source.items().stream().filter(original -> !blank(item.sku())
                    && item.sku().equalsIgnoreCase(original.sku())).findFirst().orElse(null);
            return new Line(item.name(), item.sku(), prefer(item.variation(), match == null ? null : match.variation()),
                    item.quantity(), item.unitPrice(), item.total(),
                    item.variantId() == null ? matchSku(candidates, item.sku()) : item.variantId());
        }).toList();
        return new Draft(prefer(source.email() != null && saved.name() != null && saved.name().contains(source.email())
                ? source.name() : saved.name(), source.name()), prefer(saved.document(), source.document()),
                prefer(saved.email(), source.email()), prefer(saved.phone(), source.phone()),
                prefer(saved.postalCode(), source.postalCode()), prefer(saved.message(), source.message()),
                saved.total() == null ? source.total() : saved.total(), lines);
    }

    private void pending(long company, long id, String reason) {
        int updated = jdbc.update("update store_quotes set pending_reason=? where company_id=? and id=? and order_id is null",
                reason, company, id);
        if (updated > 0 && notifications != null) {
            String customerName = jdbc.query(
                    "select draft->>'name' from store_quotes where company_id=? and id=?",
                    (r, n) -> r.getString(1), company, id
            ).stream().findFirst().orElse(null);
            notifications.notifyNewQuotePending(company, id, customerName, reason);
        }
    }

    public String orderOriginal(long company, long order) {
        return jdbc.query("""
                select original from store_quotes where company_id=? and order_id=?
                """, (r, n) -> GmailQuoteParser.displayOriginal(r.getString(1)), company, order)
                .stream().findFirst().orElseThrow(() -> new NotFoundException("Mensagem original não encontrada."));
    }

    private Quote get(long company, long id, boolean lock) {
        var quote = jdbc.query("select * from store_quotes where company_id=? and id=?" + (lock ? " for update" : ""),
                this::row, company, id).stream().findFirst().orElseThrow(() -> new NotFoundException("Orçamento não encontrado."));
        if (lock) return quote;
        return new Quote(id, quote.subject(), quote.sender(), quote.receivedAt(), quote.status(), quote.orderId(),
                GmailQuoteParser.displayOriginal(quote.original()), quote.draft(), matchCustomer(company, quote.draft()),
                quote.pendingReason());
    }

    private Quote row(ResultSet row, int n) throws SQLException {
        try {
            return new Quote(row.getLong("id"), row.getString("subject"), row.getString("sender"),
                    row.getObject("received_at", OffsetDateTime.class), row.getString("status"),
                    row.getObject("order_id", Long.class), row.getString("original"),
                    mapper.readValue(row.getString("draft"), Draft.class), null, row.getString("pending_reason"));
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("O orçamento armazenado não pôde ser lido.", invalid);
        }
    }

    private record CustomerMatch(long id, boolean active, String document) {}

    private Long matchCustomer(long company, Draft draft) {
        var matches = customerMatches(company, draft);
        return matches.size() == 1 && matches.getFirst().active() ? matches.getFirst().id() : null;
    }

    private List<CustomerMatch> customerMatches(long company, Draft draft) {
        String document = digits(draft.document());
        String email = Objects.toString(draft.email(), "").strip();
        String phone = digits(draft.phone());
        if (document.isEmpty() && email.isEmpty() && phone.isEmpty()) return List.of();
        return jdbc.query("""
                select id,active,document from customers where company_id=?
                  and ((?<>'' and regexp_replace(coalesce(document,''),'[^0-9]','','g')=?)
                       or (?<>'' and lower(email)=lower(?))
                       or (?<>'' and regexp_replace(coalesce(phone,''),'[^0-9]','','g')=?)) limit 2
                """, (r, n) -> new CustomerMatch(r.getLong("id"), r.getBoolean("active"), digits(r.getString("document"))),
                company, document, document, email, email, phone, phone);
    }

    private static String digits(String value) { return Objects.toString(value, "").replaceAll("[^0-9]", ""); }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static String prefer(String value, String fallback) { return blank(value) ? fallback : value; }

    private static void editable(Quote quote) {
        if ("CONVERTED".equals(quote.status())) throw conflict("Este orçamento já foi convertido.");
    }

    private static ResponseStatusException conflict(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }
}
