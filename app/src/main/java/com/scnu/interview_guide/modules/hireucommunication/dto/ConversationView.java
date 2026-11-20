package com.scnu.interview_guide.modules.hireucommunication.dto;

import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView;

import java.util.List;

public record ConversationView(
        Long id,
        String status,
        Long counterpartId,
        String counterpartRole,
        String counterpartNickname,
        String counterpartAvatarUrl,
        String contactStatus,
        Long contactRequestedBy,
        String resumeStatus,
        Long resumeRequestedBy,
        String sharedResumeFilename,
        boolean actionsUnlocked,
        boolean canSendMessage,
        String actionMessage,
        JobView job,
        OnlineResumeView counterpartResume,
        ContactView contacts,
        List<ConversationMessageView> messages) {}
