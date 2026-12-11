package br.com.rafael.brindesmanager.service.pdf;

import br.com.rafael.brindesmanager.entity.AppUser;
import br.com.rafael.brindesmanager.entity.Company;
import br.com.rafael.brindesmanager.entity.Customer;
import br.com.rafael.brindesmanager.entity.CustomerOrder;
import br.com.rafael.brindesmanager.entity.CatalogProduct;
import br.com.rafael.brindesmanager.entity.CatalogVariant;
import br.com.rafael.brindesmanager.entity.OrderItem;
import br.com.rafael.brindesmanager.enums.OrderStatus;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.service.CustomerOrderService;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderPdfServiceTest {
    @ParameterizedTest
    @CsvSource({"PAID,Pago", "BUDGET,Orçamento", "APPROVED,Aprovado",
            "IN_PRODUCTION,Em produção", "DELIVERED,Entregue", "CANCELED,Cancelado"})
    void presentsTheCurrentStatusInThePdf(OrderStatus status, String label) throws Exception {
        order.setStatus(status);
        assertThat(generatedText().replaceAll("\\s+", " ")).contains("Status " + label);
    }

    @Mock CustomerOrderService orders;
    private OrderPdfService service;
    private Customer customer;
    private CustomerOrder order;

    @BeforeEach
    void setUp() {
        service = new OrderPdfService(orders);
        customer = Customer.builder().companyName("Cliente").build();
        order = CustomerOrder.builder().id(8L).code("PED-8").status(OrderStatus.BUDGET)
                .createdAt(LocalDateTime.of(2026, 11, 14, 10, 0))
                .company(Company.builder().name("Empresa").address("company-only-address").build())
                .user(AppUser.builder().name("Vendedor").build()).customer(customer)
                .totalAmount(BigDecimal.TEN).build();
    }

    @Test
    void presentsCompanyAndCustomerPhonesInTheirOwnSections() throws Exception {
        order.getCompany().setPhone("11 3333-4444");
        customer.setPhone("21 5555-6666");
        customer.setName("Comprador");
        customer.setEmail("comprador@example.test");
        customer.setDocument("123456789");

        String text = generatedText().replaceAll("\\s+", " ");
        assertThat(text).containsSubsequence("11 3333-4444", "Dados do Cliente",
                "21 5555-6666", "Ref.")
                .contains("Vendedor", "14/11/2026 10:00", "PED-8", "Comprador",
                        "comprador@example.test", "123456789")
                .doesNotContain("Dados do Pedido");
    }

    @Test
    void keepsCompanyIdentificationWithoutLogoOrPhone() throws Exception {
        String text = generatedText().replaceAll("\\s+", " ");
        assertThat(text.substring(0, text.indexOf("Dados do Cliente")))
                .contains("Empresa", "Vendedor", "14/11/2026 10:00", "PED-8")
                .doesNotContain("Telefone");
    }

    @Test
    void generatedPdfUsesAllSevenFieldsAndPreservesOrderPresentation() throws Exception {
        customer.setPostalCode("01001000"); customer.setStreet("Rua X"); customer.setNumber("12");
        customer.setComplement("Sala 2"); customer.setNeighborhood("Centro");
        customer.setCity("Cidade"); customer.setState("SP");
        String text = generatedText().replaceAll("\\s+", " ");
        assertThat(text).contains("Rua X, 12 — Sala 2 — Centro — Cidade/SP — CEP 01001-000");
        assertThat(text).contains("PED-8", "Vendedor", "Cliente", "Total:");
        assertThat(text).doesNotContain("company-only-address");
        assertThat(order.getTotalAmount()).isEqualByComparingTo(BigDecimal.TEN);
        assertThat(order.getCustomer()).isSameAs(customer);
        verify(orders).findActiveOrderByIdAndCurrentUser(8L);
    }

    @Test
    void numberAloneAndStateAloneHaveNoOrphanSeparators() throws Exception {
        customer.setNumber("S/N");
        assertThat(generatedText()).contains("S/N").doesNotContain("—", "CEP ");
        customer.setNumber(null); customer.setState("SP");
        assertThat(generatedText()).contains("SP").doesNotContain("/SP", "—", "CEP ");
    }

    @Test
    void emptyAddressUsesExistingPlaceholderWithoutRecoveringAnyLegacyText() throws Exception {
        String text = generatedText().replaceAll("\\s+", " ");
        assertThat(text).contains("Endereço -", "Documento -");
        assertThat(text).doesNotContain("CEP ", "—", "null");
    }

    @Test
    void manualInvalidCepAndAccentedLongTextAreStillPresentedAsPlainText() throws Exception {
        customer.setPostalCode("abc-12");
        customer.setStreet("Praça São João ".repeat(40));
        customer.setComplement("<b>Manual</b>");
        String text = generatedText().replaceAll("\\s+", " ");
        assertThat(text).contains("Praça São João", "<b>Manual</b>", "CEP abc-12");
    }

    @Test
    void displaysPendingPriceAndTotalsAlongsideKnownValues() throws Exception {
        CatalogProduct product = CatalogProduct.builder().name("Caneca").reference("CAN").source("MANUAL").build();
        CatalogVariant variant = CatalogVariant.builder().product(product).name("Caneca").reference("CAN").build();
        order.addItem(OrderItem.builder().catalogVariant(variant).productReference("CAN").productName("Caneca").quantity(1).build());
        order.addItem(OrderItem.builder().catalogVariant(variant).productReference("CAN").productName("Caneca").quantity(2)
                .unitPrice(BigDecimal.TEN).totalPrice(BigDecimal.valueOf(20)).build());
        order.setTotalAmount(null);

        String text = generatedText().replaceAll("\\s+", " ");
        assertThat(text).contains("CAN Caneca - 1 CAN Caneca - 2", "10,00", "20,00", "Total:")
                .doesNotContain("Pendente", "Total: -", "Total: R$");
    }

    @Test
    void forbiddenOrMissingOrderNeverGeneratesPdf() {
        when(orders.findActiveOrderByIdAndCurrentUser(8L)).thenThrow(new NotFoundException("Pedido não encontrado"));
        assertThatThrownBy(() -> service.generateOrderPdf(8L)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void embedsComposedImageWhenLogoAppliedAndFallsBackToVariantPhotoOtherwise() throws Exception {
        byte[] composedPng = createSolidPng(java.awt.Color.RED);
        byte[] variantPng = createSolidPng(java.awt.Color.BLUE);
        java.util.List<String> requestedUrls = new java.util.ArrayList<>();

        OrderPdfService pdfService = new OrderPdfService(orders) {
            @Override
            protected byte[] downloadImageBytes(String rawUrl) {
                requestedUrls.add(rawUrl);
                if ("https://cdn.example.test/composed-pen.png".equals(rawUrl)) {
                    return composedPng;
                }
                if ("https://cdn.example.test/blue-pen.png".equals(rawUrl)) {
                    return variantPng;
                }
                return null;
            }
        };

        CatalogProduct product = CatalogProduct.builder().name("Caneta Azul").reference("PEN-AZ").source("MANUAL").build();
        CatalogVariant variant = CatalogVariant.builder()
                .id(42L)
                .product(product)
                .name("Caneta Azul")
                .reference("PEN-AZ")
                .imageUrl("https://cdn.example.test/blue-pen.png")
                .build();

        order.addItem(OrderItem.builder()
                .catalogVariant(variant)
                .productReference("PEN-AZ")
                .productName("Caneta Azul")
                .quantity(100)
                .unitPrice(BigDecimal.valueOf(5))
                .totalPrice(BigDecimal.valueOf(500))
                .composedImageUrl("https://cdn.example.test/composed-pen.png")
                .logoImageUrl("https://cdn.example.test/logo.png")
                .logoPosX(0.5)
                .logoPosY(0.5)
                .logoScale(0.35)
                .logoRotation(15.0)
                .logoRemoveWhiteBg(true)
                .build());

        order.addItem(OrderItem.builder()
                .catalogVariant(variant)
                .productReference("PEN-AZ")
                .productName("Caneta Azul")
                .quantity(50)
                .unitPrice(BigDecimal.valueOf(5))
                .totalPrice(BigDecimal.valueOf(250))
                .build());

        when(orders.findActiveOrderByIdAndCurrentUser(8L)).thenReturn(order);
        byte[] pdfBytes = pdfService.generateOrderPdf(8L);

        assertThat(pdfBytes).isNotEmpty();
        assertThat(requestedUrls).containsExactly(
                "https://cdn.example.test/composed-pen.png",
                "https://cdn.example.test/blue-pen.png"
        );
        try (PdfReader reader = new PdfReader(pdfBytes)) {
            String text = new PdfTextExtractor(reader).getTextFromPage(1).replaceAll("\\s+", " ");
            assertThat(text).contains("Foto Ref. Produto");
        }
    }

    @Test
    void rendersGroupedAlternativeQuantitiesInBudgetPdfAndOnlyChosenOptionInApprovedPdf() throws Exception {
        byte[] composedPng = createSolidPng(java.awt.Color.BLUE);
        java.util.List<String> requestedUrls = new java.util.ArrayList<>();

        OrderPdfService pdfService = new OrderPdfService(orders) {
            @Override
            protected byte[] downloadImageBytes(String rawUrl) {
                requestedUrls.add(rawUrl);
                return composedPng;
            }
        };

        CatalogProduct product = CatalogProduct.builder().name("Caneta Azul").reference("PEN-AZ").source("MANUAL").build();
        CatalogVariant variant = CatalogVariant.builder().id(99L).product(product).name("Caneta Azul").reference("PEN-AZ").build();

        OrderItem item = OrderItem.builder()
                .catalogVariant(variant)
                .productReference("PEN-AZ")
                .productName("Caneta Azul")
                .customDescription("Laser 1 lado")
                .quantity(100)
                .composedImageUrl("https://r2.example.test/caneta-com-logo.png")
                .build();
        item.addQuantityOption(br.com.rafael.brindesmanager.entity.OrderItemOption.builder()
                .quantity(100).unitPrice(new BigDecimal("6.00")).totalPrice(new BigDecimal("600.00"))
                .selected(false).sortOrder(0).build());
        item.addQuantityOption(br.com.rafael.brindesmanager.entity.OrderItemOption.builder()
                .quantity(300).unitPrice(new BigDecimal("5.20")).totalPrice(new BigDecimal("1560.00"))
                .selected(true).sortOrder(1).build());
        item.addQuantityOption(br.com.rafael.brindesmanager.entity.OrderItemOption.builder()
                .quantity(500).unitPrice(new BigDecimal("4.50")).totalPrice(new BigDecimal("2250.00"))
                .selected(false).sortOrder(2).build());

        order.addItem(item);
        order.setStatus(OrderStatus.BUDGET);
        order.setTotalAmount(new BigDecimal("1560.00"));
        when(orders.findActiveOrderByIdAndCurrentUser(8L)).thenReturn(order);

        byte[] budgetPdf = pdfService.generateOrderPdf(8L);
        assertThat(requestedUrls).containsExactly("https://r2.example.test/caneta-com-logo.png");
        try (PdfReader reader = new PdfReader(budgetPdf)) {
            String text = new PdfTextExtractor(reader).getTextFromPage(1).replaceAll("\\s+", " ");
            assertThat(text).contains("100", "6,00", "600,00", "300 (Escolhida)", "5,20", "1.560,00", "500", "4,50", "2.250,00");
        }

        // Approved status: PDF renders only the chosen option as a single order row
        requestedUrls.clear();
        order.setStatus(OrderStatus.APPROVED);
        byte[] approvedPdf = pdfService.generateOrderPdf(8L);
        assertThat(requestedUrls).containsExactly("https://r2.example.test/caneta-com-logo.png");
        try (PdfReader reader = new PdfReader(approvedPdf)) {
            String text = new PdfTextExtractor(reader).getTextFromPage(1).replaceAll("\\s+", " ");
            assertThat(text).contains("300", "5,20", "1.560,00")
                    .doesNotContain("600,00", "2.250,00", "(Escolhida)");
        }
    }

    private static byte[] createSolidPng(java.awt.Color color) throws Exception {
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(12, 12, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = image.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, 12, 12);
        g.dispose();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private String generatedText() throws Exception {
        when(orders.findActiveOrderByIdAndCurrentUser(8L)).thenReturn(order);
        PdfReader reader = new PdfReader(service.generateOrderPdf(8L));
        try {
            PdfTextExtractor extractor = new PdfTextExtractor(reader);
            StringBuilder text = new StringBuilder();
            for (int page = 1; page <= reader.getNumberOfPages(); page++) {
                text.append(extractor.getTextFromPage(page)).append('\n');
            }
            return text.toString();
        } finally {
            reader.close();
        }
    }
}
