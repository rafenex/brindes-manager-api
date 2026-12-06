package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.request.GenerateInstagramPostRequest;
import br.com.rafael.brindesmanager.dto.request.SaveInstagramPostRequest;
import br.com.rafael.brindesmanager.dto.response.InstagramPostContextResponse;
import br.com.rafael.brindesmanager.dto.response.InstagramPostGenerateResponse;
import br.com.rafael.brindesmanager.dto.response.InstagramPostRegenerateImageResponse;
import br.com.rafael.brindesmanager.dto.response.ProductInstagramPostResponse;
import br.com.rafael.brindesmanager.service.InstagramPostService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/products/{productId}/instagram-posts")
@RequiredArgsConstructor
public class ProductInstagramPostController {

    private final InstagramPostService instagramPostService;

    @GetMapping("/context")
    public InstagramPostContextResponse getContext(@PathVariable long productId) {
        return instagramPostService.getContext(productId);
    }

    @PostMapping("/generate")
    public InstagramPostGenerateResponse generate(
            @PathVariable long productId,
            @Valid @RequestBody GenerateInstagramPostRequest request) {
        return instagramPostService.generate(productId, request);
    }

    @PostMapping("/regenerate-image")
    public InstagramPostRegenerateImageResponse regenerateImage(
            @PathVariable long productId,
            @Valid @RequestBody GenerateInstagramPostRequest request) {
        return instagramPostService.regenerateImage(productId, request);
    }

    @GetMapping
    public List<ProductInstagramPostResponse> listSavedPosts(@PathVariable long productId) {
        return instagramPostService.listSavedPosts(productId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ProductInstagramPostResponse savePost(
            @PathVariable long productId,
            @Valid @RequestBody SaveInstagramPostRequest request) {
        return instagramPostService.savePost(productId, request);
    }

    @DeleteMapping("/{postId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSavedPost(@PathVariable long productId, @PathVariable long postId) {
        instagramPostService.deleteSavedPost(productId, postId);
    }
}
