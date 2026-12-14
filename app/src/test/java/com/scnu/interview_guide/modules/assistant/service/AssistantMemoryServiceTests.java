package com.scnu.interview_guide.modules.assistant.service;

import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.modules.assistant.dto.AssistantMemoryDTO;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AssistantMemoryServiceTests {
    private final PythonAiClient client = mock(PythonAiClient.class);
    private final AssistantMemoryService service = new AssistantMemoryService(client);

    @Test void listsOnlyThePrincipalNamespace() {
        var result = new AssistantMemoryDTO(true, List.of());
        when(client.internalRequest(HttpMethod.GET, "/internal/v1/ai/memories/candidate/12", null,
                AssistantMemoryDTO.class)).thenReturn(result);
        assertThat(service.list(12L, AccountRole.CANDIDATE)).isSameAs(result);
        verify(client).internalRequest(HttpMethod.GET, "/internal/v1/ai/memories/candidate/12", null,
                AssistantMemoryDTO.class);
    }

    @Test void deletesOnlyTheHrPrincipalNamespace() {
        service.delete(23L, AccountRole.HR, "stored-key");
        verify(client).internalRequest(HttpMethod.DELETE, "/internal/v1/ai/memories/hr/23/stored-key", null,
                Void.class);
    }

    @Test void rejectsAdminAndPathTraversalBeforeUpstreamAccess() {
        assertThatThrownBy(() -> service.list(1L, AccountRole.ADMIN)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.delete(23L, AccountRole.HR, "../other")).isInstanceOf(BusinessException.class);
        verifyNoInteractions(client);
    }
}
