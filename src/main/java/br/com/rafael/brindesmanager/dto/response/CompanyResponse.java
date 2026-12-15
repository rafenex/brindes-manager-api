package br.com.rafael.brindesmanager.dto.response;

public record CompanyResponse(
        Long id,
        String name,
        String address,
        String email,
        String phone,
        Boolean hasLogo,
        String logoUrl,
        String publicDomain,
        String publicPrimaryColor,
        String publicTagline
) {
    public CompanyResponse(Long id, String name, String address, String email, String phone, Boolean hasLogo, String logoUrl) {
        this(id, name, address, email, phone, hasLogo, logoUrl, null, null, null);
    }
}
