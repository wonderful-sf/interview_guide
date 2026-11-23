package com.scnu.interview_guide.testsupport;

import com.scnu.interview_guide.infrastructure.ai.ChatModelConnection;
import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.function.BiFunction;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public final class PythonAiStub {
    private PythonAiStub() {}

    /** 模拟 Python 内部接口，并使用实际 DTO 反序列化响应。 */
    public static PythonAiClient responses(BiFunction<String, Map<String, ?>, String> response) {
        var client = mock(PythonAiClient.class);
        var mapper = JsonMapper.builder().build();
        when(client.generate(anyString(), anyMap(), nullable(ChatModelConnection.class), any()))
                .thenAnswer(call -> {
                    String json = response.apply(call.getArgument(0), call.getArgument(1));
                    return json == null ? null : mapper.readValue(json, (Class<?>) call.getArgument(3));
                });
        return client;
    }
}
