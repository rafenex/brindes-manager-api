package br.com.rafael.brindesmanager;

import br.com.rafael.brindesmanager.dto.OrderItemCustomizationElement;
import br.com.rafael.brindesmanager.dto.request.CreateCustomerOrderRequest;
import br.com.rafael.brindesmanager.dto.response.StoredImageResponse;
import br.com.rafael.brindesmanager.entity.Company;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import br.com.rafael.brindesmanager.repository.PublicCatalogRepository;
import br.com.rafael.brindesmanager.service.GmailQuoteParser;
import br.com.rafael.brindesmanager.service.ImageContentService;
import br.com.rafael.brindesmanager.service.ImageStorageService;
import br.com.rafael.brindesmanager.service.PublicCatalogService;
import br.com.rafael.brindesmanager.service.StoreQuoteService;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderItemCustomizationElementsUnitTest {

    private Validator validator;
    private CompanyRepository companyRepository;
    private PublicCatalogRepository publicCatalogRepository;
    private StoreQuoteService storeQuoteService;
    private ImageStorageService imageStorageService;
    private ImageContentService imageContentService;
    private PublicCatalogService publicCatalogService;

    @BeforeEach
    void setUp() {
        validator = Validation.buildDefaultValidatorFactory().getValidator();
        companyRepository = mock(CompanyRepository.class);
        publicCatalogRepository = mock(PublicCatalogRepository.class);
        storeQuoteService = mock(StoreQuoteService.class);
        imageStorageService = mock(ImageStorageService.class);
        imageContentService = mock(ImageContentService.class);
        publicCatalogService = new PublicCatalogService(
                companyRepository,
                publicCatalogRepository,
                storeQuoteService,
                imageStorageService,
                imageContentService
        );
    }

    @Test
    void validatesOrderItemCustomizationElementLimitsAndUrls() {
        List<OrderItemCustomizationElement> valid = List.of(
                new OrderItemCustomizationElement("img-1", "IMAGE", "https://cdn.test/1.png", "1.png", 0.5, 0.5, 0.35, 0.0, true, "BACKGROUND", null, null, null),
                new OrderItemCustomizationElement("txt-1", "TEXT", null, null, 0.5, 0.7, null, 0.0, null, null, "Texto 1", 0.05, "#111827"),
                new OrderItemCustomizationElement("img-2", "IMAGE", "https://cdn.test/2.png", "2.png", 0.4, 0.4, 0.25, 10.0, false, "NONE", null, null, null)
        );
        var validItem = new CreateCustomerOrderRequest.Item(
                10L, null, 100, new BigDecimal("12.50"), "Obs",
                "https://cdn.test/composed.png", "https://cdn.test/1.png",
                0.5, 0.5, 0.35, 0.0, true, "BACKGROUND", List.of(), 0, valid
        );
        assertThat(validator.validate(validItem)).isEmpty();

        List<OrderItemCustomizationElement> sixImages = List.of(
                new OrderItemCustomizationElement("i1", "IMAGE", "https://cdn.test/1.png", null, 0.5, 0.5, 0.3, 0.0, false, "NONE", null, null, null),
                new OrderItemCustomizationElement("i2", "IMAGE", "https://cdn.test/2.png", null, 0.5, 0.5, 0.3, 0.0, false, "NONE", null, null, null),
                new OrderItemCustomizationElement("i3", "IMAGE", "https://cdn.test/3.png", null, 0.5, 0.5, 0.3, 0.0, false, "NONE", null, null, null),
                new OrderItemCustomizationElement("i4", "IMAGE", "https://cdn.test/4.png", null, 0.5, 0.5, 0.3, 0.0, false, "NONE", null, null, null),
                new OrderItemCustomizationElement("i5", "IMAGE", "https://cdn.test/5.png", null, 0.5, 0.5, 0.3, 0.0, false, "NONE", null, null, null),
                new OrderItemCustomizationElement("i6", "IMAGE", "https://cdn.test/6.png", null, 0.5, 0.5, 0.3, 0.0, false, "NONE", null, null, null)
        );
        var invalidLimit = new CreateCustomerOrderRequest.Item(
                10L, null, 100, new BigDecimal("12.50"), "Obs",
                "https://cdn.test/composed.png", "https://cdn.test/1.png",
                0.5, 0.5, 0.35, 0.0, false, "NONE", List.of(), 0, sixImages
        );
        assertThat(validator.validate(invalidLimit)).isNotEmpty();

        var invalidUrl = new CreateCustomerOrderRequest.Item(
                10L, null, 100, new BigDecimal("12.50"), "Obs",
                "https://cdn.test/composed.png", null,
                null, null, null, null, null, null, List.of(), 0,
                List.of(new OrderItemCustomizationElement("i1", "IMAGE", "javascript:alert(1)", null, 0.5, 0.5, 0.3, 0.0, false, "NONE", null, null, null))
        );
        assertThat(validator.validate(invalidUrl)).isNotEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void publicQuotePreservesMultiElementLayerOrderIndividualWhiteBgAndRejectsOver5Images() {
        Company company = new Company();
        company.setId(42L);
        company.setName("Empresa Multi");
        company.setPublicDomain("multi.localhost");
        company.setActive(true);
        when(companyRepository.findByPublicDomainIgnoreCaseAndActiveTrue("multi.localhost"))
                .thenReturn(Optional.of(company));

        var variant = new PublicCatalogRepository.PublicVariant(
                99L, "REF-1", "Azul", "Azul", null, null, null, null, null, null,
                "https://cdn.test/base.png", List.of("https://cdn.test/base.png"), new BigDecimal("20.00")
        );
        var detail = new PublicCatalogRepository.PublicProductDetail(
                7L, "REF-1", "Caneta Multi", "Desc", 1L, "Canetas",
                "https://cdn.test/base.png", List.of("https://cdn.test/base.png"),
                new BigDecimal("20.00"), List.of(variant)
        );
        when(publicCatalogRepository.productDetail(42L, 7L)).thenReturn(Optional.of(detail));

        AtomicInteger uploadSeq = new AtomicInteger(0);
        when(imageStorageService.uploadPrivate(eq(42L), any(MultipartFile.class))).thenAnswer(inv -> {
            int n = uploadSeq.incrementAndGet();
            return new StoredImageResponse((long) n, "https://cdn.test/companies/42/private/file-" + n + ".png",
                    "image/png", 100L, 64, 64, OffsetDateTime.now());
        });
        when(storeQuoteService.createFromPublicSite(anyLong(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new StoreQuoteService.PublicSiteQuoteCreated(500L, "ORC-500", OffsetDateTime.now()));

        var elements = List.of(
                new OrderItemCustomizationElement("img-1", "IMAGE", null, "logo-a.png", 0.3, 0.4, 0.3, 0.0, true, "BACKGROUND", null, null, null),
                new OrderItemCustomizationElement("txt-1", "TEXT", null, null, 0.5, 0.6, null, 0.0, null, null, "Linha 1", 0.06, "#FFFFFF"),
                new OrderItemCustomizationElement("img-2", "IMAGE", null, "selo-b.png", 0.7, 0.7, 0.2, 15.0, false, "NONE", null, null, null)
        );
        var req = new PublicCatalogService.SubmitQuoteRequest(
                "João", "joao@test.com", "11999999999", null, null, null,
                List.of(new PublicCatalogService.SubmitQuoteItemRequest(
                        7L, 99L, 50,
                        new PublicCatalogService.SubmitQuoteItemCustomization(
                                null, null, null, null, null, null, null, 90, elements
                        )
                ))
        );

        MockMultipartFile f1 = new MockMultipartFile("elementImage_0_img-1", "logo-a.png", "image/png", new byte[]{1, 2, 3});
        MockMultipartFile f2 = new MockMultipartFile("elementImage_0_img-2", "selo-b.png", "image/png", new byte[]{4, 5, 6});
        MockMultipartFile comp = new MockMultipartFile("composed_0", "previa.png", "image/png", new byte[]{7, 8, 9});

        publicCatalogService.submitQuote(
                "multi.localhost",
                req,
                Map.of(),
                Map.of(0, comp),
                Map.of(0, Map.of("img-1", f1, "img-2", f2))
        );

        ArgumentCaptor<List<GmailQuoteParser.Line>> linesCaptor = ArgumentCaptor.forClass(List.class);
        verify(storeQuoteService).createFromPublicSite(
                eq(42L), eq("João"), eq("joao@test.com"), eq("11999999999"),
                any(), any(), any(), linesCaptor.capture(), any()
        );

        GmailQuoteParser.Line savedLine = linesCaptor.getValue().getFirst();
        assertThat(savedLine.productRotation()).isEqualTo(90);
        assertThat(savedLine.customizationElements()).hasSize(3);
        assertThat(savedLine.customizationElements().get(0).id()).isEqualTo("img-1");
        assertThat(savedLine.customizationElements().get(0).whiteBgMode()).isEqualTo("BACKGROUND");
        assertThat(savedLine.customizationElements().get(0).imageUrl()).contains("companies/42/");
        assertThat(savedLine.customizationElements().get(1).id()).isEqualTo("txt-1");
        assertThat(savedLine.customizationElements().get(1).type()).isEqualTo("TEXT");
        assertThat(savedLine.customizationElements().get(2).id()).isEqualTo("img-2");
        assertThat(savedLine.customizationElements().get(2).whiteBgMode()).isEqualTo("NONE");
        assertThat(savedLine.customizationElements().get(2).imageUrl()).contains("companies/42/");

        // Reject > 5 images
        List<OrderItemCustomizationElement> six = List.of(
                new OrderItemCustomizationElement("i1", "IMAGE", null, "1.png", 0.5, 0.5, 0.3, 0.0, false, "NONE", null, null, null),
                new OrderItemCustomizationElement("i2", "IMAGE", null, "2.png", 0.5, 0.5, 0.3, 0.0, false, "NONE", null, null, null),
                new OrderItemCustomizationElement("i3", "IMAGE", null, "3.png", 0.5, 0.5, 0.3, 0.0, false, "NONE", null, null, null),
                new OrderItemCustomizationElement("i4", "IMAGE", null, "4.png", 0.5, 0.5, 0.3, 0.0, false, "NONE", null, null, null),
                new OrderItemCustomizationElement("i5", "IMAGE", null, "5.png", 0.5, 0.5, 0.3, 0.0, false, "NONE", null, null, null),
                new OrderItemCustomizationElement("i6", "IMAGE", null, "6.png", 0.5, 0.5, 0.3, 0.0, false, "NONE", null, null, null)
        );
        var overReq = new PublicCatalogService.SubmitQuoteRequest(
                "João", "joao@test.com", "11999999999", null, null, null,
                List.of(new PublicCatalogService.SubmitQuoteItemRequest(
                        7L, 99L, 50,
                        new PublicCatalogService.SubmitQuoteItemCustomization(
                                null, null, null, null, null, null, null, 0, six
                        )
                ))
        );
        assertThatThrownBy(() -> publicCatalogService.submitQuote(
                "multi.localhost", overReq, Map.of(), Map.of(0, comp),
                Map.of(0, Map.of("i1", f1, "i2", f1, "i3", f1, "i4", f1, "i5", f1, "i6", f1))
        )).isInstanceOf(BusinessException.class)
                .hasMessageContaining("máximo 5 imagens");
    }
}
