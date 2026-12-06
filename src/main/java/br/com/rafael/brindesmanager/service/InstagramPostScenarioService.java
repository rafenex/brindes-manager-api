package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.InstagramPostScenarioRequest;
import br.com.rafael.brindesmanager.dto.response.InstagramPostScenarioResponse;
import br.com.rafael.brindesmanager.entity.InstagramPostScenario;
import br.com.rafael.brindesmanager.exception.BusinessException;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.InstagramPostScenarioRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class InstagramPostScenarioService {

    private final InstagramPostScenarioRepository scenarioRepository;
    private final CurrentUserService currentUserService;

    @Transactional(readOnly = true)
    public List<InstagramPostScenarioResponse> listAvailable() {
        return listAvailable(currentUserService.getCurrentCompanyId());
    }

    @Transactional(readOnly = true)
    public List<InstagramPostScenarioResponse> listAvailable(long companyId) {
        return scenarioRepository.findAllAvailableForCompany(companyId).stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public InstagramPostScenario requireAvailableForCompany(long scenarioId, long companyId) {
        return scenarioRepository.findAvailableByIdForCompany(scenarioId, companyId)
                .orElseThrow(() -> new NotFoundException("Cenário não encontrado."));
    }

    @Transactional
    public InstagramPostScenarioResponse create(InstagramPostScenarioRequest request) {
        long companyId = currentUserService.getCurrentCompanyId();
        long userId = currentUserService.getCurrentUserId();

        String name = normalizeRequired(request.name(), "Informe o nome do cenário.", 2, 120);
        String description = normalizeRequired(request.description(), "Informe a descrição da cena.", 5, 1000);

        InstagramPostScenario saved = scenarioRepository.save(InstagramPostScenario.builder()
                .companyId(companyId)
                .name(name)
                .description(description)
                .defaultScenario(false)
                .createdByUserId(userId)
                .build());
        return toResponse(saved);
    }

    @Transactional
    public InstagramPostScenarioResponse update(long scenarioId, InstagramPostScenarioRequest request) {
        long companyId = currentUserService.getCurrentCompanyId();
        InstagramPostScenario scenario = requireEditableCompanyScenario(scenarioId, companyId);

        scenario.setName(normalizeRequired(request.name(), "Informe o nome do cenário.", 2, 120));
        scenario.setDescription(normalizeRequired(request.description(), "Informe a descrição da cena.", 5, 1000));
        return toResponse(scenarioRepository.save(scenario));
    }

    @Transactional
    public void delete(long scenarioId) {
        long companyId = currentUserService.getCurrentCompanyId();
        InstagramPostScenario scenario = requireEditableCompanyScenario(scenarioId, companyId);
        scenarioRepository.delete(scenario);
    }

    private InstagramPostScenario requireEditableCompanyScenario(long scenarioId, long companyId) {
        InstagramPostScenario scenario = scenarioRepository.findAvailableByIdForCompany(scenarioId, companyId)
                .orElseThrow(() -> new NotFoundException("Cenário não encontrado."));
        if (scenario.isDefaultScenario()) {
            throw new AccessDeniedException("Cenários padrão do sistema são somente leitura e não podem ser alterados ou excluídos.");
        }
        if (scenario.getCompanyId() == null || !scenario.getCompanyId().equals(companyId)) {
            throw new NotFoundException("Cenário não encontrado.");
        }
        return scenario;
    }

    private String normalizeRequired(String value, String requiredMessage, int min, int max) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            throw new BusinessException(requiredMessage);
        }
        if (trimmed.length() < min || trimmed.length() > max) {
            throw new BusinessException(String.format("O campo deve ter entre %d e %d caracteres.", min, max));
        }
        return trimmed;
    }

    private InstagramPostScenarioResponse toResponse(InstagramPostScenario scenario) {
        return new InstagramPostScenarioResponse(
                scenario.getId(),
                scenario.getName(),
                scenario.getDescription(),
                scenario.isDefaultScenario()
        );
    }
}
