package com.scnu.interview_guide.modules.assistant.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** HR 助手代 HR 发起沟通的请求，招呼语为空时回退默认招呼语。 */
public record HrConversationRequest(
        @NotNull Long hrAccountId,
        @NotNull Long candidateId,
        @NotNull Long jobId,
        @Size(max = 500) String greeting) {}
