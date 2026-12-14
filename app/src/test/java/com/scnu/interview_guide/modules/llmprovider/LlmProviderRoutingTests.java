package com.scnu.interview_guide.modules.llmprovider;

import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.common.ai.EmbeddingAccess;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseVectorEnqueueService;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseVectorizationProperties;
import com.scnu.interview_guide.modules.llmprovider.dto.ProviderDTO.RoutingSettings;
import com.scnu.interview_guide.modules.llmprovider.service.LlmProviderConfigService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class LlmProviderRoutingTests {
    @Test void readsAndClearsOptionalRoutingWithoutChangingDefaultModel() {
        var python = mock(PythonAiClient.class);
        var service = new LlmProviderConfigService(python, mock(EmbeddingAccess.class),
                mock(KnowledgeBaseVectorEnqueueService.class), new KnowledgeBaseVectorizationProperties());
        var empty = new RoutingSettings(null, null);
        when(python.providerRequest(HttpMethod.GET, "/routing", null, RoutingSettings.class)).thenReturn(empty);
        assertThat(service.getRoutingSettings()).isEqualTo(empty);
        service.saveRoutingSettings(empty);
        verify(python).providerRequest(HttpMethod.GET, "/routing", null, RoutingSettings.class);
        verify(python).providerRequest(HttpMethod.PUT, "/routing", empty, Void.class);
        verifyNoMoreInteractions(python);
    }
}
