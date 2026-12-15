package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.MySiteService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/my-site")
@RequiredArgsConstructor
public class MySiteController {

    private final MySiteService mySiteService;
    private final CurrentUserService currentUserService;

    @GetMapping
    public MySiteService.MySiteConfigResponse getConfig() {
        return mySiteService.getConfig(currentUserService.getCurrentCompanyId());
    }

    @PutMapping("/appearance")
    public MySiteService.AppearanceSettings updateAppearance(
            @RequestBody MySiteService.UpdateAppearanceRequest request) {
        return mySiteService.updateAppearance(currentUserService.getCurrentCompanyId(), request);
    }

    @PutMapping("/banners")
    public List<MySiteService.BannerItem> updateBanners(
            @RequestBody MySiteService.UpdateBannersRequest request) {
        return mySiteService.updateBanners(currentUserService.getCurrentCompanyId(), request);
    }

    @PutMapping("/highlights")
    public MySiteService.MySiteConfigResponse updateHighlights(
            @RequestBody MySiteService.UpdateHighlightsRequest request) {
        return mySiteService.updateHighlights(currentUserService.getCurrentCompanyId(), request);
    }
}
