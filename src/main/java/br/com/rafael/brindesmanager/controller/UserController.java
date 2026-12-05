package br.com.rafael.brindesmanager.controller;

import br.com.rafael.brindesmanager.dto.request.CreateUserRequest;
import br.com.rafael.brindesmanager.dto.request.InviteUserRequest;
import br.com.rafael.brindesmanager.dto.request.UpdateUserRequest;
import br.com.rafael.brindesmanager.dto.response.InvitationResponse;
import br.com.rafael.brindesmanager.dto.response.UserResponse;
import br.com.rafael.brindesmanager.service.UserService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse create(
            @RequestBody(required = false) CreateUserRequest request
    ) {
        return userService.create(request);
    }

    @GetMapping("/invitations")
    public List<InvitationResponse> listInvitations() {
        return userService.listCompanyInvitations();
    }

    @PostMapping("/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    public InvitationResponse inviteUser(@RequestBody @Valid InviteUserRequest request) {
        return userService.inviteCommonUser(request);
    }

    @PostMapping("/invitations/{id}/resend")
    public InvitationResponse resendInvitation(@PathVariable Long id) {
        return userService.resendCompanyInvitation(id);
    }

    @GetMapping("/{id}")
    public UserResponse findForEdit(@PathVariable Long id) {
        return userService.findForEdit(id);
    }

    @PutMapping("/{id}")
    public UserResponse update(@PathVariable Long id, @Valid @RequestBody UpdateUserRequest request) {
        return userService.update(id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        userService.delete(id);
    }

    @GetMapping
    public List<UserResponse> findAll() {
        return userService.findAll();
    }
}
