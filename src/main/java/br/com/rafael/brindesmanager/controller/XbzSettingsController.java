package br.com.rafael.brindesmanager.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import br.com.rafael.brindesmanager.exception.ApiErrorResponse;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import br.com.rafael.brindesmanager.service.XbzRequestService;
import br.com.rafael.brindesmanager.service.XbzSettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;

@RestController
@RequestMapping("/api/suppliers/{id}/xbz")
@RequiredArgsConstructor
public class XbzSettingsController {

    public record UpdateSettings(String authenticationCnpj, String token) {
        @Override
        public String toString() {
            return "XBZ settings update";
        }
    }

    private final CurrentUserService currentUser;
    private final XbzSettingsService settings;
    private final XbzRequestService requests;
    private final ObjectMapper json;

    @GetMapping
    public ResponseEntity<XbzSettingsService.Settings> read(@PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings.read(currentUser.getCurrentCompanyId(), id));
    }

    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<XbzSettingsService.Settings> save(@PathVariable long id, @RequestBody byte[] payload) {
        UpdateSettings input = readCredentials(payload);
        var result = settings.save(currentUser.getCurrentCompanyId(), id, input.authenticationCnpj(), input.token());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    private UpdateSettings readCredentials(byte[] payload) {
        try {
            UpdateSettings input = json.readValue(payload, UpdateSettings.class);
            if (input != null) {
                return input;
            }
        } catch (IOException exception) {
            // Parsing errors can include fragments of the credentials.
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Configuração XBZ inválida");
    }

    @PostMapping("/test")
    public ResponseEntity<XbzRequestService.Result> test(@PathVariable long id) {
        var result = requests.test(currentUser.getCurrentCompanyId(), id);
        HttpStatus status = result.outcome() == null ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.OK;
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(result);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiErrorResponse> operationError(ResponseStatusException exception) {
        return error(HttpStatus.valueOf(exception.getStatusCode().value()), exception.getReason());
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    ResponseEntity<ApiErrorResponse> invalidBody() {
        return error(HttpStatus.BAD_REQUEST, "Configuração XBZ inválida");
    }

    private static ResponseEntity<ApiErrorResponse> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(
                new ApiErrorResponse(LocalDateTime.now(), status.value(), status.getReasonPhrase(), List.of(message)));
    }
}
