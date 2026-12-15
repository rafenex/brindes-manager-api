package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.entity.Company;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.CompanyRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class MySiteService {

    private static final Pattern HEX_COLOR = Pattern.compile("^#[0-9A-Fa-f]{6}$");

    public record AppearanceSettings(
            String companyName,
            String publicDomain,
            String logoUrl,
            String primaryColor,
            String secondaryColor,
            String tagline,
            String phone,
            String email,
            String address,
            String businessHours,
            String whatsapp,
            String instagramUrl,
            String facebookUrl,
            String linkedinUrl,
            String websiteUrl
    ) {}

    public record BannerItem(
            Long id,
            String imageUrl,
            String title,
            String linkUrl,
            int sortOrder,
            boolean active
    ) {}

    public record CategoryHighlight(
            long id,
            String name,
            String imageUrl,
            long publishedProductCount,
            boolean featured,
            int sortOrder
    ) {}

    public record ProductHighlight(
            long productId,
            String reference,
            String name,
            String categoryName,
            String imageUrl,
            boolean featured,
            int featuredOrder
    ) {}

    public record MySiteConfigResponse(
            AppearanceSettings appearance,
            List<BannerItem> banners,
            List<CategoryHighlight> categories,
            List<ProductHighlight> products
    ) {}

    public record UpdateAppearanceRequest(
            String logoUrl,
            String primaryColor,
            String secondaryColor,
            String tagline,
            String phone,
            String email,
            String address,
            String businessHours,
            String whatsapp,
            String instagramUrl,
            String facebookUrl,
            String linkedinUrl,
            String websiteUrl
    ) {}

    public record BannerInput(
            String imageUrl,
            String title,
            String linkUrl,
            Boolean active
    ) {}

    public record UpdateBannersRequest(List<BannerInput> banners) {}

    public record HighlightOrderInput(
            long id,
            boolean featured,
            int sortOrder
    ) {}

    public record UpdateHighlightsRequest(
            List<HighlightOrderInput> categories,
            List<HighlightOrderInput> products
    ) {}

    private final CompanyRepository companyRepository;
    private final JdbcTemplate jdbc;
    private final ImageStorageService imageStorageService;

    @Transactional(readOnly = true)
    public MySiteConfigResponse getConfig(long companyId) {
        Company company = findCompany(companyId);
        return new MySiteConfigResponse(
                toAppearance(company),
                listBanners(companyId),
                listCategories(companyId),
                listPublishedProducts(companyId)
        );
    }

    @Transactional
    public AppearanceSettings updateAppearance(long companyId, UpdateAppearanceRequest req) {
        Company company = findCompany(companyId);
        if (req == null) {
            throw new BusinessException("Dados de aparência são obrigatórios.");
        }

        String primaryColor = normalizeColor(req.primaryColor(), "Cor principal");
        String secondaryColor = normalizeColor(req.secondaryColor(), "Cor secundária");
        String previousLogoUrl = company.getLogoUrl();
        String nextLogoUrl = normalizeOptionalHttpUrl(req.logoUrl(), "URL da logo", 2048);

        company.setLogoUrl(nextLogoUrl);
        if (nextLogoUrl == null) {
            company.setLogo(null);
            company.setLogoContentType(null);
        }
        company.setPublicPrimaryColor(primaryColor);
        company.setPublicSecondaryColor(secondaryColor);
        company.setPublicTagline(trimToNull(req.tagline(), 160));
        company.setPhone(trimToNull(req.phone(), 30));
        company.setEmail(trimToNull(req.email(), 160));
        company.setAddress(trimToNull(req.address(), 255));
        company.setPublicBusinessHours(trimToNull(req.businessHours(), 160));
        company.setPublicWhatsapp(trimToNull(req.whatsapp(), 30));
        company.setPublicInstagramUrl(normalizeOptionalHttpUrl(req.instagramUrl(), "Link do Instagram", 255));
        company.setPublicFacebookUrl(normalizeOptionalHttpUrl(req.facebookUrl(), "Link do Facebook", 255));
        company.setPublicLinkedinUrl(normalizeOptionalHttpUrl(req.linkedinUrl(), "Link do LinkedIn", 255));
        company.setPublicWebsiteUrl(normalizeOptionalHttpUrl(req.websiteUrl(), "Link do site", 255));

        companyRepository.save(company);

        if (previousLogoUrl != null && !previousLogoUrl.equals(nextLogoUrl)) {
            imageStorageService.scheduleCleanupAfterCommit(companyId, List.of(previousLogoUrl));
        }

        return toAppearance(company);
    }

    @Transactional
    public List<BannerItem> updateBanners(long companyId, UpdateBannersRequest req) {
        findCompany(companyId);
        List<BannerInput> inputs = req == null || req.banners() == null ? List.of() : req.banners();
        if (inputs.size() > 15) {
            throw new BusinessException("Limite máximo de 15 banners por empresa.");
        }

        List<String> previousUrls = jdbc.query(
                "select image_url from company_site_banners where company_id = ?",
                (rs, row) -> rs.getString("image_url"),
                companyId
        );

        List<BannerInput> validated = new ArrayList<>();
        for (BannerInput input : inputs) {
            if (input == null) {
                continue;
            }
            String imageUrl = normalizeOptionalHttpUrl(input.imageUrl(), "Imagem do banner", 2048);
            if (imageUrl == null) {
                throw new BusinessException("Todos os banners devem possuir uma imagem válida.");
            }
            String linkUrl = normalizeBannerLink(input.linkUrl());
            validated.add(new BannerInput(
                    imageUrl,
                    trimToNull(input.title(), 160),
                    linkUrl,
                    input.active() == null || input.active()
            ));
        }

        jdbc.update("delete from company_site_banners where company_id = ?", companyId);

        for (int i = 0; i < validated.size(); i++) {
            BannerInput b = validated.get(i);
            jdbc.update("""
                    insert into company_site_banners(company_id, image_url, title, link_url, sort_order, active)
                    values (?, ?, ?, ?, ?, ?)
                    """, companyId, b.imageUrl(), b.title(), b.linkUrl(), i, b.active());
        }

        List<String> keptUrls = validated.stream().map(BannerInput::imageUrl).toList();
        List<String> removedUrls = previousUrls.stream()
                .filter(oldUrl -> oldUrl != null && !keptUrls.contains(oldUrl))
                .toList();
        if (!removedUrls.isEmpty()) {
            imageStorageService.scheduleCleanupAfterCommit(companyId, removedUrls);
        }

        return listBanners(companyId);
    }

    @Transactional
    public MySiteConfigResponse updateHighlights(long companyId, UpdateHighlightsRequest req) {
        findCompany(companyId);
        if (req == null) {
            throw new BusinessException("Dados de destaques são obrigatórios.");
        }

        if (req.categories() != null) {
            for (HighlightOrderInput item : req.categories()) {
                jdbc.update("""
                        update categories
                        set public_featured = ?, public_sort_order = ?
                        where id = ? and company_id = ? and active = true
                        """, item.featured(), Math.max(0, item.sortOrder()), item.id(), companyId);
            }
        }

        if (req.products() != null) {
            for (HighlightOrderInput item : req.products()) {
                jdbc.update("""
                        update catalog_company_products
                        set own_site_featured = ?, own_site_featured_order = ?
                        where product_id = ? and company_id = ? and own_site_published = true
                        """, item.featured(), Math.max(0, item.sortOrder()), item.id(), companyId);
            }
        }

        return getConfig(companyId);
    }

    private List<BannerItem> listBanners(long companyId) {
        return jdbc.query("""
                select id, image_url, title, link_url, sort_order, active
                from company_site_banners
                where company_id = ?
                order by sort_order asc, id asc
                """, (rs, row) -> new BannerItem(
                rs.getLong("id"),
                rs.getString("image_url"),
                rs.getString("title"),
                rs.getString("link_url"),
                rs.getInt("sort_order"),
                rs.getBoolean("active")
        ), companyId);
    }

    private List<CategoryHighlight> listCategories(long companyId) {
        return jdbc.query("""
                select c.id,
                       c.name,
                       c.image_url,
                       c.public_featured,
                       c.public_sort_order,
                       (select count(*)
                        from catalog_company_products cp
                        join catalog_products p on p.id = cp.product_id
                        where cp.company_id = c.company_id
                          and cp.own_site_published = true
                          and p.active = true
                          and coalesce(cp.category_id, p.category_id) = c.id) as published_count
                from categories c
                where c.company_id = ?
                  and c.active = true
                order by c.public_featured desc, c.public_sort_order asc, lower(c.name) asc, c.id asc
                """, (rs, row) -> new CategoryHighlight(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("image_url"),
                rs.getLong("published_count"),
                rs.getBoolean("public_featured"),
                rs.getInt("public_sort_order")
        ), companyId);
    }

    private List<ProductHighlight> listPublishedProducts(long companyId) {
        return jdbc.query("""
                select p.id as product_id,
                       coalesce(cp.display_reference, p.reference) as reference,
                       coalesce(cp.display_name, p.name, p.reference) as display_name,
                       c.name as category_name,
                       coalesce(
                           (select elem from jsonb_array_elements_text(cp.image_urls) as elem
                            where nullif(btrim(elem), '') is not null limit 1),
                           (select coalesce(
                               (select ve from jsonb_array_elements_text(cv.image_urls) as ve
                                where nullif(btrim(ve), '') is not null limit 1),
                               nullif(btrim(v.image_url), '')
                            )
                            from catalog_variants v
                            join catalog_company_variants cv on cv.variant_id = v.id and cv.company_id = cp.company_id
                            where v.product_id = p.id and v.active and not cv.hidden
                              and (nullif(btrim(v.image_url), '') is not null or cv.image_urls is not null)
                            order by v.id limit 1)
                       ) as image_url,
                       cp.own_site_featured,
                       cp.own_site_featured_order
                from catalog_company_products cp
                join catalog_products p on p.id = cp.product_id
                left join categories c on c.id = coalesce(cp.category_id, p.category_id) and c.company_id = cp.company_id and c.active = true
                where cp.company_id = ?
                  and cp.own_site_published = true
                  and p.active = true
                  and (p.owner_company_id is null or p.owner_company_id = cp.company_id)
                order by cp.own_site_featured desc, cp.own_site_featured_order asc, lower(coalesce(cp.display_name, p.name, p.reference)) asc, p.id asc
                """, (rs, row) -> new ProductHighlight(
                rs.getLong("product_id"),
                rs.getString("reference"),
                rs.getString("display_name"),
                rs.getString("category_name"),
                rs.getString("image_url"),
                rs.getBoolean("own_site_featured"),
                rs.getInt("own_site_featured_order")
        ), companyId);
    }

    private Company findCompany(long companyId) {
        return companyRepository.findById(companyId)
                .filter(c -> Boolean.TRUE.equals(c.getActive()))
                .orElseThrow(() -> new NotFoundException("Empresa não encontrada."));
    }

    private AppearanceSettings toAppearance(Company c) {
        return new AppearanceSettings(
                c.getName(),
                c.getPublicDomain(),
                c.getLogoUrl(),
                c.getPublicPrimaryColor(),
                c.getPublicSecondaryColor(),
                c.getPublicTagline(),
                c.getPhone(),
                c.getEmail(),
                c.getAddress(),
                c.getPublicBusinessHours(),
                c.getPublicWhatsapp(),
                c.getPublicInstagramUrl(),
                c.getPublicFacebookUrl(),
                c.getPublicLinkedinUrl(),
                c.getPublicWebsiteUrl()
        );
    }

    private static String normalizeColor(String raw, String fieldLabel) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim().toUpperCase();
        if (!HEX_COLOR.matcher(trimmed).matches()) {
            throw new BusinessException(fieldLabel + " deve estar no formato hexadecimal #RRGGBB.");
        }
        return trimmed;
    }

    private static String normalizeOptionalHttpUrl(String raw, String fieldLabel, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() > maxLen) {
            throw new BusinessException(fieldLabel + " excede o tamanho máximo permitido.");
        }
        String lower = trimmed.toLowerCase();
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            throw new BusinessException(fieldLabel + " deve iniciar com http:// ou https://.");
        }
        return trimmed;
    }

    private static String normalizeBannerLink(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() > 500) {
            throw new BusinessException("Link do banner excede o limite de 500 caracteres.");
        }
        String lower = trimmed.toLowerCase();
        if (lower.startsWith("http://") || lower.startsWith("https://") || trimmed.startsWith("/")) {
            return trimmed;
        }
        throw new BusinessException("O link do banner deve começar com http://, https:// ou /.");
    }

    private static String trimToNull(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }
}
