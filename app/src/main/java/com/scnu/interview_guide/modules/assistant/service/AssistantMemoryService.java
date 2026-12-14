package com.scnu.interview_guide.modules.assistant.service;

import com.scnu.interview_guide.infrastructure.ai.PythonAiClient;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.assistant.dto.AssistantMemoryDTO;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AssistantMemoryService {
    private final PythonAiClient pythonAi;

    /** 查询当前账号可见的长期记忆。 */
    public AssistantMemoryDTO list(Long accountId, AccountRole role) {
        return pythonAi.internalRequest(HttpMethod.GET, path(accountId, role), null, AssistantMemoryDTO.class);
    }

    /** 删除当前账号自己的指定记忆。 */
    public void delete(Long accountId, AccountRole role, String key) {
        pythonAi.internalRequest(HttpMethod.DELETE, path(accountId, role) + "/" + safeKey(key), null, Void.class);
    }

    private String path(Long id, AccountRole role) {
        if (id == null || id <= 0 || (role != AccountRole.HR && role != AccountRole.CANDIDATE)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return "/internal/v1/ai/memories/" + (role == AccountRole.HR ? "hr" : "candidate") + "/" + id;
    }

    private String safeKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9-]{1,64}")) throw new BusinessException(ErrorCode.BAD_REQUEST, "无效的记忆编号");
        return key;
    }
}
