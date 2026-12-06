package br.com.rafael.brindesmanager.service.pdf;

import br.com.rafael.brindesmanager.entity.Company;
import br.com.rafael.brindesmanager.entity.Customer;
import br.com.rafael.brindesmanager.entity.CustomerOrder;
import br.com.rafael.brindesmanager.entity.OrderItem;
import br.com.rafael.brindesmanager.service.CustomerOrderService;
import com.lowagie.text.*;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import lombok.RequiredArgsConstructor;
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

@Service
@RequiredArgsConstructor
public class OrderPdfService {

    private final CustomerOrderService customerOrderService;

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
            try {
                var client = java.net.http.HttpClient.newBuilder()
                        .connectTimeout(java.time.Duration.ofSeconds(5))
                        .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
                        .build();
                var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(company.getLogoUrl().trim()))
                        .timeout(java.time.Duration.ofSeconds(5))
                        .GET()
                        .build();
                var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() >= 200 && response.statusCode() < 300 && response.body() != null && response.body().length > 0) {
                    return response.body();
                }
            } catch (Exception ignored) {
                // Keep PDF generation resilient if external logo URL is temporarily unreachable
            }
        }
        return company.getLogo();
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

        PdfPTable table = new PdfPTable(6);
        table.setWidthPercentage(100);
        table.setWidths(new float[]{1.6f, 2.5f, 2.6f, 0.8f, 1.4f, 1.4f});

        addHeaderCell(table, "Ref.");
        addHeaderCell(table, "Produto");
        addHeaderCell(table, "Descrição");
        addHeaderCell(table, "Qtd");
        addHeaderCell(table, "Vl. Unit.");
        addHeaderCell(table, "Total");

        for (OrderItem item : order.getItems()) {
            addBodyCell(table, valueOrDash(item.getProductReference()));
            addBodyCell(table, valueOrDash(item.getProductName()));
            addBodyCell(table, valueOrDash(item.getCustomDescription()));
            addBodyCell(table, String.valueOf(item.getQuantity()));
            addBodyCell(table, formatCurrency(item.getUnitPrice()));
            addBodyCell(table, formatCurrency(item.getTotalPrice()));
        }

        document.add(table);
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

    private void addBodyCell(PdfPTable table, String value) {
        Font font = FontFactory.getFont(FontFactory.HELVETICA, 9);

        PdfPCell cell = new PdfPCell(new Phrase(value, font));
        cell.setPadding(5);
        cell.setVerticalAlignment(Element.ALIGN_MIDDLE);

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
