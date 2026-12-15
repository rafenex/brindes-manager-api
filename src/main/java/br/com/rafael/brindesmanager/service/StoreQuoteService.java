package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.CreateCustomerOrderRequest;
import br.com.rafael.brindesmanager.dto.request.CustomerRequest;
import br.com.rafael.brindesmanager.dto.response.CustomerOrderResponse;
import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.service.GmailQuoteParser.Draft;
import br.com.rafael.brindesmanager.service.GmailQuoteParser.Line;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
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
    private final NotificationService notifications;

    public record Summary(long id, String subject, OffsetDateTime receivedAt, String status, Long orderId, String pendingReason) {}
    public record Quote(long id, String subject, String sender, String origin, OffsetDateTime receivedAt, String status,
                        Long orderId, String original, Draft draft, Long matchedCustomerId, String pendingReason) {
        @Override public String toString() { return "Store quote #" + id; }
    }
    public record PublicSiteQuoteCreated(long quoteId, String protocol, OffsetDateTime receivedAt) {}

    public record QuoteSummary(
            long id,
            String subject,
            String sender,
            String origin,
            String customerName,
            String customerEmail,
            String customerPhone,
            BigDecimal total,
            int itemsCount,
            OffsetDateTime receivedAt,
            boolean unread,
            String status,
            Long orderId,
            String orderCode,
            String pendingReason
    ) {}
    public record QuoteDetail(
            long id,
            String subject,
            String sender,
            String origin,
            OffsetDateTime receivedAt,
            boolean unread,
            String status,
            Long orderId,
            String orderCode,
            String original,
            Draft draft,
            String pendingReason
    ) {}
    public record QuoteCounts(long unreadCount, long totalCount) {}

    private record Candidate(long id, String parent, String reference, boolean simple) {}
    private record CustomerMatch(long id, boolean active, String document) {}

    public boolean exists(long company, String mailbox, String id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(
                    select 1 from store_quotes where company_id=? and mailbox=? and message_id=?
                    union all
                    select 1 from gmail_ignored_messages where company_id=? and mailbox=? and message_id=?
                )
                """, Boolean.class, company, mailbox, id, company, mailbox, id));
    }

    public boolean importMessage(long company, String mailbox, String expectedSender, String id, JsonNode message) {
        if (message == null || !message.has("payload")) throw new GmailClient.Failure(false);
        if (exists(company, mailbox, id)) return false;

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

        List<Long> insertedIds = jdbc.query("""
                insert into store_quotes(company_id,mailbox,message_id,subject,sender,received_at,original,draft,unread)
                values (?,?,?,?,?,?,?,?::jsonb,true)
                on conflict (company_id,mailbox,message_id) do nothing
                returning id
                """, (rs, rowNum) -> rs.getLong(1),
                company, mailbox, id, subject, sender, received,
                content.html().isBlank() ? content.original() : content.html(),
                mapper.valueToTree(resolved).toString());

        if (insertedIds.isEmpty()) {
            return false;
        }
        long quoteId = insertedIds.getFirst();
        if (notifications != null) {
            notifications.notifyNewQuoteReceived(company, quoteId, resolved.name());
        }
        return true;
    }

    /**
     * Orçamentos recebidos permanecem imutáveis em store_quotes e não são mais convertidos
     * automaticamente em pedidos; o usuário aciona explicitamente Criar pedido.
     */
    void reconcile(long company) {
        // Intencionalmente sem conversão automática após separação de Orçamentos e Pedidos (036).
    }

    @Transactional
    public PublicSiteQuoteCreated createFromPublicSite(
            long companyId,
            String customerName,
            String customerEmail,
            String customerPhone,
            String customerCompany,
            String customerDocument,
            String notes,
            List<Line> lines,
            BigDecimal estimatedTotal) {
        String displayName = (customerCompany != null && !customerCompany.isBlank())
                ? customerName.trim() + " (" + customerCompany.trim() + ")"
                : customerName.trim();
        String message = (notes == null || notes.isBlank()) ? null : notes.trim();
        Draft draft = new Draft(
                displayName,
                (customerDocument == null || customerDocument.isBlank()) ? null : customerDocument.trim(),
                customerEmail.trim(),
                customerPhone.trim(),
                null,
                message,
                estimatedTotal,
                lines
        );

        StringBuilder originalText = new StringBuilder();
        originalText.append("Origem: Site próprio\n");
        originalText.append("Cliente: ").append(displayName).append("\n");
        originalText.append("E-mail: ").append(customerEmail.trim()).append("\n");
        originalText.append("Telefone/WhatsApp: ").append(customerPhone.trim()).append("\n");
        if (customerDocument != null && !customerDocument.isBlank()) {
            originalText.append("Documento: ").append(customerDocument.trim()).append("\n");
        }
        if (message != null) {
            originalText.append("Observações: ").append(message).append("\n");
        }
        originalText.append("\nItens solicitados:\n");
        for (Line line : lines) {
            originalText.append("- ").append(line.quantity()).append("x ").append(line.name());
            if (line.sku() != null && !line.sku().isBlank()) {
                originalText.append(" (Ref. ").append(line.sku()).append(")");
            }
            if (line.variation() != null && !line.variation().isBlank()) {
                originalText.append(" [").append(line.variation()).append("]");
            }
            originalText.append(line.unitPrice() != null ? " — Valor estimado: R$ " + line.unitPrice() : " — Sob consulta");
            if (line.composedImageUrl() != null || line.logoImageUrl() != null
                    || (line.customTexts() != null && !line.customTexts().isEmpty())) {
                originalText.append(" [Personalizado]");
            }
            originalText.append("\n");
        }

        OffsetDateTime receivedAt = OffsetDateTime.now(ZoneOffset.UTC);
        String messageId = "site-" + java.util.UUID.randomUUID();
        String subject = "Solicitação pelo Site Próprio — " + customerName.trim();

        Long quoteId = jdbc.queryForObject("""
                insert into store_quotes(company_id, mailbox, message_id, origin, subject, sender, received_at, original, draft, unread)
                values (?, 'site-proprio', ?, 'SITE_PROPRIO', ?, ?, ?, ?, ?::jsonb, true)
                returning id
                """, Long.class,
                companyId,
                messageId,
                subject,
                customerEmail.trim(),
                receivedAt,
                originalText.toString(),
                mapper.valueToTree(draft).toString());

        long id = Objects.requireNonNull(quoteId);
        if (notifications != null) {
            notifications.notifyNewQuoteReceived(companyId, id, displayName);
        }
        return new PublicSiteQuoteCreated(id, "ORC-" + id, receivedAt);
    }

    public List<QuoteSummary> listQuotes(long company, boolean unreadOnly, int page) {
        return jdbc.query("""
                select q.id, q.subject, q.sender, q.origin, q.received_at, q.unread, q.status, q.order_id,
                       o.code as order_code, q.pending_reason, q.draft
                from store_quotes q
                left join customer_orders o on o.id = q.order_id and o.company_id = q.company_id and o.active
                where q.company_id = ?
                  and (? = false or q.unread = true)
                order by q.received_at desc, q.id desc
                limit 50 offset ?
                """, (rs, n) -> toQuoteSummary(rs), company, unreadOnly, 50L * Math.max(0, page));
    }

    public QuoteCounts unreadCount(long company) {
        return jdbc.queryForObject("""
                select
                    coalesce(sum(case when unread then 1 else 0 end), 0) as unread_count,
                    count(*) as total_count
                from store_quotes
                where company_id = ?
                """, (rs, n) -> new QuoteCounts(rs.getLong("unread_count"), rs.getLong("total_count")), company);
    }

    public QuoteDetail getQuoteDetail(long company, long id) {
        return jdbc.query("""
                select q.id, q.subject, q.sender, q.origin, q.received_at, q.unread, q.status, q.order_id,
                       o.code as order_code, q.original, q.draft, q.pending_reason
                from store_quotes q
                left join customer_orders o on o.id = q.order_id and o.company_id = q.company_id and o.active
                where q.company_id = ? and q.id = ?
                """, (rs, n) -> toQuoteDetail(rs), company, id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new NotFoundException("Orçamento não encontrado."));
    }

    @Transactional
    public void setUnread(long company, long id, boolean unread) {
        int updated = jdbc.update("""
                update store_quotes set unread = ? where company_id = ? and id = ?
                """, unread, company, id);
        if (updated == 0) {
            throw new NotFoundException("Orçamento não encontrado.");
        }
    }

    @Transactional
    public CustomerOrderResponse createOrderFromQuote(long company, long id, AppUser actor) {
        // Serializa criação de pedido e matching de cliente para esta empresa
        jdbc.query("select pg_advisory_xact_lock(?,?)", rs -> {}, 29002, Long.hashCode(company));

        Quote quote = get(company, id, true);
        if (quote.orderId() != null) {
            throw conflict("Este orçamento já possui um pedido gerado.");
        }

        Draft draft = resolvedDraftInMemory(quote, company);
        if (draft.items().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "O orçamento não possui itens válidos para gerar pedido.");
        }

        var missingVariant = draft.items().stream()
                .filter(item -> item.variantId() == null)
                .findFirst();
        if (missingVariant.isPresent()) {
            String label = prefer(missingVariant.get().sku(), prefer(missingVariant.get().name(), "sem identificação"));
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "O item '" + label + "' do orçamento não foi encontrado no catálogo da empresa.");
        }

        var invalidQty = draft.items().stream()
                .filter(item -> item.quantity() == null || item.quantity() < 1)
                .findFirst();
        if (invalidQty.isPresent()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Há itens com quantidade inválida no orçamento.");
        }

        var matches = customerMatches(company, draft);
        String document = digits(draft.document());
        Long customerId = null;
        if (matches.size() == 1 && matches.getFirst().active()
                && (document.isBlank() || matches.getFirst().document().isBlank()
                || document.equals(matches.getFirst().document()))) {
            customerId = matches.getFirst().id();
        } else if (matches.size() > 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Os dados do cliente correspondem a mais de um cadastro existente.");
        }

        String fallbackName = prefer(draft.name(), prefer(draft.email(), prefer(quote.sender(), "Cliente do Orçamento #" + id)));
        CustomerRequest customerDraft = customerId == null
                ? new CustomerRequest(
                truncate(fallbackName, 120),
                truncate(fallbackName, 150),
                draft.postalCode(),
                null, null, null, null, null, null,
                draft.document(),
                draft.email(),
                draft.phone())
                : null;

        var items = draft.items().stream().map(item -> {
            BigDecimal unitPrice = (item.unitPrice() != null && item.unitPrice().signum() >= 0)
                    ? item.unitPrice() : null;
            return new CreateCustomerOrderRequest.Item(
                    item.variantId(),
                    null,
                    item.quantity(),
                    unitPrice,
                    item.variation(),
                    item.composedImageUrl(),
                    item.logoImageUrl(),
                    item.logoPosX(),
                    item.logoPosY(),
                    item.logoScale(),
                    item.logoRotation(),
                    item.logoRemoveWhiteBg(),
                    item.logoWhiteBgMode(),
                    item.customTexts(),
                    item.productRotation(),
                    item.customizationElements()
            );
        }).toList();

        var request = new CreateCustomerOrderRequest(customerId, customerDraft, null, items, List.of(), List.of());
        if (!validator.validate(request).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Os dados obrigatórios do cliente ou dos itens do orçamento estão incompletos.");
        }

        String orderOrigin = "SITE_PROPRIO".equalsIgnoreCase(quote.origin())
                ? "SITE_PROPRIO"
                : "LOJA_INTEGRADA";
        CustomerOrderResponse order = orders.createFromQuote(request, actor, id, orderOrigin);
        jdbc.update("""
                update store_quotes
                set status = 'CONVERTED', order_id = ?, unread = false, pending_reason = null
                where company_id = ? and id = ?
                """, order.id(), company, id);

        return order;
    }

    public List<Summary> list(long company, int page) {
        return jdbc.query("""
                select id,subject,received_at,status,order_id,pending_reason from store_quotes
                where company_id=?
                order by received_at desc,id desc limit 50 offset ?
                """, (r, n) -> new Summary(r.getLong("id"), r.getString("subject"),
                r.getObject("received_at", OffsetDateTime.class),
                r.getString("status"), r.getObject("order_id", Long.class), r.getString("pending_reason")),
                company, 50L * Math.max(0, page));
    }

    public Quote read(long company, long id) {
        return get(company, id, false);
    }

    public Quote edit(long company, long id, Draft draft) {
        throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "Orçamentos recebidos são somente leitura e não podem ser editados."
        );
    }

    public String orderOriginal(long company, long order) {
        return jdbc.query("""
                select original from store_quotes where company_id=? and order_id=?
                """, (r, n) -> GmailQuoteParser.displayOriginal(r.getString(1)), company, order)
                .stream().findFirst().orElseThrow(() -> new NotFoundException("Mensagem original não encontrada."));
    }

    private QuoteSummary toQuoteSummary(ResultSet rs) throws SQLException {
        Draft draft = parseDraft(rs.getString("draft"));
        int itemsCount = draft.items() == null ? 0 : draft.items().size();
        return new QuoteSummary(
                rs.getLong("id"),
                rs.getString("subject"),
                rs.getString("sender"),
                rs.getString("origin"),
                draft.name(),
                draft.email(),
                draft.phone(),
                draft.total(),
                itemsCount,
                rs.getObject("received_at", OffsetDateTime.class),
                rs.getBoolean("unread"),
                rs.getString("status"),
                rs.getObject("order_id", Long.class),
                rs.getString("order_code"),
                rs.getString("pending_reason")
        );
    }

    private QuoteDetail toQuoteDetail(ResultSet rs) throws SQLException {
        Draft draft = parseDraft(rs.getString("draft"));
        return new QuoteDetail(
                rs.getLong("id"),
                rs.getString("subject"),
                rs.getString("sender"),
                rs.getString("origin"),
                rs.getObject("received_at", OffsetDateTime.class),
                rs.getBoolean("unread"),
                rs.getString("status"),
                rs.getObject("order_id", Long.class),
                rs.getString("order_code"),
                GmailQuoteParser.displayOriginal(rs.getString("original")),
                draft,
                rs.getString("pending_reason")
        );
    }

    private Draft resolvedDraftInMemory(Quote quote, long company) {
        Draft saved = quote.draft();
        Draft source = GmailQuoteParser.parseStored(quote.original());
        var input = (saved.items() == null || saved.items().isEmpty()) ? source.items() : saved.items();
        var candidates = input.stream().anyMatch(item -> item.variantId() == null) ? linkedVariants(company) : List.<Candidate>of();
        var lines = input.stream().map(GmailQuoteParser::recoverVariation).map(item -> {
            var match = source.items().stream().filter(original -> !blank(item.sku())
                    && item.sku().equalsIgnoreCase(original.sku())).findFirst().orElse(null);
            return new Line(
                    item.name(),
                    item.sku(),
                    prefer(item.variation(), match == null ? null : match.variation()),
                    item.quantity(),
                    item.unitPrice(),
                    item.total(),
                    item.variantId() == null ? matchSku(candidates, item.sku()) : item.variantId(),
                    item.composedImageUrl(),
                    item.logoImageUrl(),
                    item.logoPosX(),
                    item.logoPosY(),
                    item.logoScale(),
                    item.logoRotation(),
                    item.logoRemoveWhiteBg(),
                    item.logoWhiteBgMode(),
                    item.customTexts(),
                    item.productRotation(),
                    item.customizationElements()
            );
        }).toList();
        return new Draft(prefer(source.email() != null && saved.name() != null && saved.name().contains(source.email())
                ? source.name() : saved.name(), source.name()), prefer(saved.document(), source.document()),
                prefer(saved.email(), source.email()), prefer(saved.phone(), source.phone()),
                prefer(saved.postalCode(), source.postalCode()), prefer(saved.message(), source.message()),
                saved.total() == null ? source.total() : saved.total(), lines);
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

    private Quote get(long company, long id, boolean lock) {
        var quote = jdbc.query("select * from store_quotes where company_id=? and id=?" + (lock ? " for update" : ""),
                this::row, company, id).stream().findFirst().orElseThrow(() -> new NotFoundException("Orçamento não encontrado."));
        if (lock) return quote;
        return new Quote(id, quote.subject(), quote.sender(), quote.origin(), quote.receivedAt(), quote.status(), quote.orderId(),
                GmailQuoteParser.displayOriginal(quote.original()), quote.draft(), matchCustomer(company, quote.draft()),
                quote.pendingReason());
    }

    private Quote row(ResultSet row, int n) throws SQLException {
        return new Quote(row.getLong("id"), row.getString("subject"), row.getString("sender"),
                row.getString("origin"),
                row.getObject("received_at", OffsetDateTime.class), row.getString("status"),
                row.getObject("order_id", Long.class), row.getString("original"),
                parseDraft(row.getString("draft")), null, row.getString("pending_reason"));
    }

    private Draft parseDraft(String json) {
        try {
            return mapper.readValue(json, Draft.class);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("O orçamento armazenado não pôde ser lido.", invalid);
        }
    }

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
    private static String truncate(String value, int max) {
        if (value == null) return "";
        String trimmed = value.strip();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private static ResponseStatusException conflict(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }
}
