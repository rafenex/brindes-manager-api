package br.com.rafael.brindesmanager.service;

import br.com.rafael.brindesmanager.dto.request.InstagramPostScenarioRequest;
import br.com.rafael.brindesmanager.entity.InstagramPostScenario;
import br.com.rafael.brindesmanager.exception.NotFoundException;
import br.com.rafael.brindesmanager.repository.InstagramPostScenarioRepository;
import br.com.rafael.brindesmanager.security.CurrentUserService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class InstagramPostScenarioServiceTest {

    @Mock
    private InstagramPostScenarioRepository scenarioRepository;

    @Mock
    private CurrentUserService currentUserService;

    @InjectMocks
    private InstagramPostScenarioService scenarioService;

    @Test
    void createsCustomScenarioLinkedToCurrentCompany() {
        when(currentUserService.getCurrentCompanyId()).thenReturn(10L);
        when(currentUserService.getCurrentUserId()).thenReturn(5L);
        when(scenarioRepository.save(any())).thenAnswer(inv -> {
            InstagramPostScenario s = inv.getArgument(0);
            s.setId(42L);
            return s;
        });

        var created = scenarioService.create(new InstagramPostScenarioRequest(
                "  Clínica · Kit Paciente  ",
                "  Recepcionista entregando o brinde personalizado ao paciente.  "
        ));

        assertThat(created.id()).isEqualTo(42L);
        assertThat(created.name()).isEqualTo("Clínica · Kit Paciente");
        assertThat(created.isDefault()).isFalse();
    }

    @Test
    void blocksEditAndDeleteOnDefaultScenarios() {
        when(currentUserService.getCurrentCompanyId()).thenReturn(10L);
        InstagramPostScenario defaultScenario = InstagramPostScenario.builder()
                .id(1L)
                .companyId(null)
                .name("Imobiliária · Entrega de chaves")
                .description("Descrição padrão")
                .defaultScenario(true)
                .build();
        when(scenarioRepository.findAvailableByIdForCompany(1L, 10L)).thenReturn(Optional.of(defaultScenario));

        assertThatThrownBy(() -> scenarioService.update(1L, new InstagramPostScenarioRequest("Novo", "Nova descrição válida")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> scenarioService.delete(1L))
                .isInstanceOf(AccessDeniedException.class);
        verify(scenarioRepository, never()).delete(any());
    }

    @Test
    void rejectsAccessToAnotherCompanyScenario() {
        when(currentUserService.getCurrentCompanyId()).thenReturn(20L);
        when(scenarioRepository.findAvailableByIdForCompany(55L, 20L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> scenarioService.update(55L, new InstagramPostScenarioRequest("Novo", "Descrição válida")))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> scenarioService.delete(55L))
                .isInstanceOf(NotFoundException.class);
    }
}
