package br.com.rafael.brindesmanager.service.pdf;

import br.com.rafael.brindesmanager.entity.Company;
import br.com.rafael.brindesmanager.entity.Customer;
import br.com.rafael.brindesmanager.entity.CustomerOrder;
import br.com.rafael.brindesmanager.entity.OrderItem;
import br.com.rafael.brindesmanager.entity.OrderItemOption;
import br.com.rafael.brindesmanager.enums.OrderStatus;
import br.com.rafael.brindesmanager.service.CustomerOrderService;
import br.com.rafael.brindesmanager.service.ObjectStorageClient;
import com.lowagie.text.*;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class OrderPdfService {

    private final CustomerOrderService customerOrderService;
    private final ObjectStorageClient objectStorageClient;

    public OrderPdfService(CustomerOrderService customerOrderService) {
        this(customerOrderService, null);
    }

    @Autowired
    public OrderPdfService(CustomerOrderService customerOrderService, ObjectStorageClient objectStorageClient) {
        this.customerOrderService = customerOrderService;
        this.objectStorageClient = objectStorageClient;
    }

    private static final Locale PT_BR = new Locale("pt", "BR");
    private static final DateTimeFormatter DATE_TIME_FORMATTER =
            DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    public byte[] generateOrderPdf(Long orderId) {
        CustomerOrder order = customerOrderService.findActiveOrderByIdAndCurrentUser(orderId);

        try (ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            Document document = new Document(PageSize.A4, 36, 36, 36, 36);
            PdfWriter.getInstance(document, outputStream);

            document.open();

            addHeader(document, order);
            addCustomerDetails(document, order.getCustomer());
            addItemsTable(document, order);
            addTotals(document, order);
            addNotes(document, order);
            addFooter(document);

            document.close();

            return outputStream.toByteArray();
        } catch (Exception ex) {
            throw new RuntimeException("Erro ao gerar PDF do pedido", ex);
        }
    }

    private void addHeader(Document document, CustomerOrder order) throws DocumentException, IOException {
        Company company = order.getCompany();
        PdfPCell branding = new PdfPCell();
        branding.setBorder(Rectangle.NO_BORDER);
        branding.setPaddingRight(8);
        byte[] logo = resolveCompanyLogoBytes(company);
        if (logo != null && logo.length > 0) {
            Image logoImage = Image.getInstance(logo);
            logoImage.scaleToFit(120, 60);
            logoImage.setSpacingAfter(8);
            logoImage.setAlignment(Element.ALIGN_LEFT);
            branding.addElement(logoImage);
        }

        Font titleFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 18);
        Font subtitleFont = FontFactory.getFont(FontFactory.HELVETICA, 10);

        Paragraph title = new Paragraph(company.getName(), titleFont);
        branding.addElement(title);

        Paragraph subtitle = new Paragraph("Pedido / Orçamento de Brindes", subtitleFont);
        branding.addElement(subtitle);

        PdfPTable orderInfo = createInfoTable();
        if (company.getPhone() != null && !company.getPhone().isBlank()) {
            addInfoRow(orderInfo, "Telefone", company.getPhone());
        }
        addInfoRow(orderInfo, "Vendedor", order.getUser().getName());
        addInfoRow(orderInfo, "Data", order.getCreatedAt().format(DATE_TIME_FORMATTER));
        addInfoRow(orderInfo, "Pedido", order.getCode());
        addInfoRow(orderInfo, "Status", order.getStatus().getDescription());

        PdfPTable header = new PdfPTable(2);
        header.setWidthPercentage(100);
        header.setSpacingAfter(10);
        header.addCell(branding);
        header.addCell(infoColumn(orderInfo));
        document.add(header);
    }

    private byte[] resolveCompanyLogoBytes(Company company) {
        if (company.getLogoUrl() != null && !company.getLogoUrl().isBlank()) {
            byte[] downloaded = downloadImageBytes(company.getLogoUrl());
            if (downloaded != null && downloaded.length > 0) {
                return downloaded;
            }
        }
        return company.getLogo();
    }

    protected byte[] downloadImageBytes(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        if (objectStorageClient != null) {
            var managed = objectStorageClient.readManagedObject(rawUrl);
            if (managed.isPresent() && managed.get().length > 0) {
                return managed.get();
            }
        }
        try {
            var client = java.net.http.HttpClient.newBuilder()
                    .connectTimeout(java.time.Duration.ofSeconds(5))
                    .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
                    .build();
            var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(rawUrl.trim()))
                    .timeout(java.time.Duration.ofSeconds(5))
                    .GET()
                    .build();
            var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() >= 200 && response.statusCode() < 300
                    && response.body() != null && response.body().length > 0) {
                return response.body();
            }
        } catch (Exception ignored) {
            // Keep PDF generation resilient if an external image URL is temporarily unreachable
        }
        return null;
    }

    private void addCustomerDetails(Document document, Customer customer) throws DocumentException {
        PdfPTable customerInfo = createInfoTable();
        addInfoRow(customerInfo, "Empresa", customer.getCompanyName());
        addInfoRow(customerInfo, "Nome", customer.getName());
        addInfoRow(customerInfo, "Endereço", formatCustomerAddress(customer));
        PdfPTable contactInfo = createInfoTable();
        addInfoRow(contactInfo, "Documento", customer.getDocument());
        addInfoRow(contactInfo, "E-mail", customer.getEmail());
        addInfoRow(contactInfo, "Telefone", customer.getPhone());

        PdfPTable details = new PdfPTable(new float[]{3, 2});
        details.setWidthPercentage(100);
        PdfPCell heading = new PdfPCell(new Phrase("Dados do Cliente",
                FontFactory.getFont(FontFactory.HELVETICA_BOLD, 11)));
        heading.setColspan(2);
        heading.setBorder(Rectangle.NO_BORDER);
        heading.setPaddingBottom(5);
        details.addCell(heading);
        PdfPCell customerColumn = infoColumn(customerInfo);
        customerColumn.setPaddingRight(8);
        details.addCell(customerColumn);
        details.addCell(infoColumn(contactInfo));
        document.add(details);
    }

    private PdfPTable createInfoTable() {
        return new PdfPTable(new float[]{1.2f, 3});
    }

    private PdfPCell infoColumn(PdfPTable table) {
        PdfPCell cell = new PdfPCell(table);
        cell.setBorder(Rectangle.NO_BORDER);
        return cell;
    }

    private void addItemsTable(Document document, CustomerOrder order) throws DocumentException {
        Font sectionFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 12);

        Paragraph section = new Paragraph("Itens do Pedido", sectionFont);
        section.setSpacingBefore(16);
        section.setSpacingAfter(8);
        document.add(section);

        PdfPTable table = new PdfPTable(7);
        table.setWidthPercentage(100);
        table.setWidths(new float[]{1.3f, 1.75f, 2.0f, 1.6f, 1.25f, 1.25f, 1.25f});

        addHeaderCell(table, "Foto");
        addHeaderCell(table, "Ref.");
        addHeaderCell(table, "Produto");
        addHeaderCell(table, "Descrição");
        addHeaderCell(table, "Qtd");
        addHeaderCell(table, "Vl. Unit.");
        addHeaderCell(table, "Total");

        Map<Long, String> variantImages = resolveVariantImagesForPdf(order);

        for (OrderItem item : order.getItems()) {
            String imageUrl = resolveItemImageUrl(item, variantImages);
            if (item.hasMultipleOptions() && order.getStatus() == OrderStatus.BUDGET) {
                List<OrderItemOption> options = item.getQuantityOptions();
                int rowspan = options.size();
                addImageCell(table, imageUrl, rowspan);
                addBodyCell(table, valueOrDash(item.getProductReference()), rowspan);
                addBodyCell(table, valueOrDash(item.getProductName()), rowspan);
                addBodyCell(table, valueOrDash(item.getCustomDescription()), rowspan);

                for (OrderItemOption option : options) {
                    boolean highlighted = option.isSelectedOption();
                    String qtyLabel = highlighted
                            ? option.getQuantity() + "\n(Escolhida)"
                            : String.valueOf(option.getQuantity());
                    addOptionCell(table, qtyLabel, highlighted);
                    addOptionCell(table, formatCurrency(option.getUnitPrice()), highlighted);
                    addOptionCell(table, formatCurrency(option.getTotalPrice()), highlighted);
                }
            } else if (item.hasMultipleOptions()) {
                OrderItemOption chosen = item.findSelectedOption().orElse(null);
                Integer qty = chosen != null ? chosen.getQuantity() : item.getQuantity();
                BigDecimal unitPrice = chosen != null ? chosen.getUnitPrice() : item.getUnitPrice();
                BigDecimal totalPrice = chosen != null ? chosen.getTotalPrice() : item.getTotalPrice();

                addImageCell(table, imageUrl, 1);
                addBodyCell(table, valueOrDash(item.getProductReference()), 1);
                addBodyCell(table, valueOrDash(item.getProductName()), 1);
                addBodyCell(table, valueOrDash(item.getCustomDescription()), 1);
                addBodyCell(table, String.valueOf(qty), 1);
                addBodyCell(table, formatCurrency(unitPrice), 1);
                addBodyCell(table, formatCurrency(totalPrice), 1);
            } else {
                addImageCell(table, imageUrl, 1);
                addBodyCell(table, valueOrDash(item.getProductReference()), 1);
                addBodyCell(table, valueOrDash(item.getProductName()), 1);
                addBodyCell(table, valueOrDash(item.getCustomDescription()), 1);
                addBodyCell(table, String.valueOf(item.getQuantity()), 1);
                addBodyCell(table, formatCurrency(item.getUnitPrice()), 1);
                addBodyCell(table, formatCurrency(item.getTotalPrice()), 1);
            }
        }

        document.add(table);
    }

    private Map<Long, String> resolveVariantImagesForPdf(CustomerOrder order) {
        if (order.getCompany() == null || order.getCompany().getId() == null || order.getItems().isEmpty()) {
            return Map.of();
        }
        List<Long> variantIds = order.getItems().stream()
                .map(item -> item.getCatalogVariant() != null ? item.getCatalogVariant().getId() : null)
                .filter(Objects::nonNull)
                .toList();
        if (variantIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> resolved = customerOrderService.resolveVariantImageUrls(
                order.getCompany().getId(), variantIds);
        return resolved != null ? resolved : Map.of();
    }

    private String resolveItemImageUrl(OrderItem item, Map<Long, String> variantImages) {
        if (item.getComposedImageUrl() != null && !item.getComposedImageUrl().isBlank()) {
            return item.getComposedImageUrl().trim();
        }
        if (item.getCatalogVariant() != null) {
            Long variantId = item.getCatalogVariant().getId();
            if (variantId != null && variantImages.containsKey(variantId)) {
                return variantImages.get(variantId);
            }
            if (item.getCatalogVariant().getImageUrl() != null && !item.getCatalogVariant().getImageUrl().isBlank()) {
                return item.getCatalogVariant().getImageUrl().trim();
            }
        }
        return null;
    }

    private void addImageCell(PdfPTable table, String imageUrl, int rowspan) {
        PdfPCell cell = new PdfPCell();
        if (rowspan > 1) {
            cell.setRowspan(rowspan);
        }
        cell.setPadding(4);
        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
        cell.setVerticalAlignment(Element.ALIGN_MIDDLE);
        if (imageUrl != null && !imageUrl.isBlank()) {
            byte[] bytes = downloadImageBytes(imageUrl);
            if (bytes != null && bytes.length > 0) {
                try {
                    Image image = Image.getInstance(bytes);
                    image.scaleToFit(54, 54);
                    image.setAlignment(Element.ALIGN_CENTER);
                    cell.addElement(image);
                } catch (Exception ignored) {
                    // Keep PDF generation resilient if image bytes cannot be decoded
                }
            }
        }
        table.addCell(cell);
    }

    private void addTotals(Document document, CustomerOrder order) throws DocumentException {
        Font totalFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 13);

        Paragraph total = new Paragraph("Total: " + formatCurrency(order.getTotalAmount()), totalFont);
        total.setAlignment(Element.ALIGN_RIGHT);
        total.setSpacingBefore(16);
        document.add(total);
    }

    private void addNotes(Document document, CustomerOrder order) throws DocumentException {
        if (order.getNotes() == null || order.getNotes().isBlank()) {
            return;
        }

        Font sectionFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 12);
        Font bodyFont = FontFactory.getFont(FontFactory.HELVETICA, 10);

        Paragraph section = new Paragraph("Observações", sectionFont);
        section.setSpacingBefore(18);
        section.setSpacingAfter(8);
        document.add(section);

        Paragraph notes = new Paragraph(order.getNotes(), bodyFont);
        notes.setAlignment(Element.ALIGN_JUSTIFIED);
        document.add(notes);
    }

    private void addFooter(Document document) throws DocumentException {
        Font footerFont = FontFactory.getFont(FontFactory.HELVETICA_OBLIQUE, 9);

        Paragraph footer = new Paragraph(
                "Documento gerado automaticamente pelo Brindes Manager.",
                footerFont
        );
        footer.setSpacingBefore(24);
        footer.setAlignment(Element.ALIGN_CENTER);

        document.add(footer);
    }

    private void addInfoRow(PdfPTable table, String label, String value) {
        Font labelFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 9);
        Font valueFont = FontFactory.getFont(FontFactory.HELVETICA, 9);

        PdfPCell labelCell = new PdfPCell(new Phrase(label, labelFont));
        labelCell.setPadding(4);
        labelCell.setBackgroundColor(new Color(240, 240, 240));

        PdfPCell valueCell = new PdfPCell(new Phrase(valueOrDash(value), valueFont));
        valueCell.setPadding(4);

        table.addCell(labelCell);
        table.addCell(valueCell);
    }

    private void addHeaderCell(PdfPTable table, String value) {
        Font font = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 9);

        PdfPCell cell = new PdfPCell(new Phrase(value, font));
        cell.setPadding(6);
        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
        cell.setBackgroundColor(new Color(220, 220, 220));

        table.addCell(cell);
    }

    private void addBodyCell(PdfPTable table, String value, int rowspan) {
        Font font = FontFactory.getFont(FontFactory.HELVETICA, 9);

        PdfPCell cell = new PdfPCell(new Phrase(value, font));
        if (rowspan > 1) {
            cell.setRowspan(rowspan);
        }
        cell.setPadding(5);
        cell.setVerticalAlignment(Element.ALIGN_MIDDLE);

        table.addCell(cell);
    }

    private void addOptionCell(PdfPTable table, String value, boolean highlighted) {
        Font font = FontFactory.getFont(highlighted ? FontFactory.HELVETICA_BOLD : FontFactory.HELVETICA, 9);

        PdfPCell cell = new PdfPCell(new Phrase(value, font));
        cell.setPadding(5);
        cell.setVerticalAlignment(Element.ALIGN_MIDDLE);
        if (highlighted) {
            cell.setBackgroundColor(new Color(239, 246, 255));
        }

        table.addCell(cell);
    }

    private String formatCurrency(BigDecimal value) {
        if (value == null) {
            return "";
        }

        return NumberFormat.getCurrencyInstance(PT_BR).format(value);
    }

    private String formatCustomerAddress(Customer customer) {
        List<String> parts = new ArrayList<>();
        String street = text(customer.getStreet());
        String number = text(customer.getNumber());
        addPart(parts, street.isEmpty() ? number : number.isEmpty() ? street : street + ", " + number);
        addPart(parts, text(customer.getComplement()));
        addPart(parts, text(customer.getNeighborhood()));
        String city = text(customer.getCity());
        String state = text(customer.getState());
        addPart(parts, city.isEmpty() ? state : state.isEmpty() ? city : city + "/" + state);
        String postalCode = text(customer.getPostalCode());
        if (postalCode.matches("[0-9]{8}")) {
            postalCode = postalCode.substring(0, 5) + "-" + postalCode.substring(5);
        }
        if (!postalCode.isEmpty()) {
            parts.add("CEP " + postalCode);
        }
        return valueOrDash(String.join(" — ", parts));
    }

    private void addPart(List<String> parts, String value) {
        if (!value.isEmpty()) {
            parts.add(value);
        }
    }

    private String text(String value) {
        return value == null || value.isBlank() ? "" : value;
    }

    private String valueOrDash(String value) {
        return value == null || value.isBlank() ? "-" : value;
    }
}
