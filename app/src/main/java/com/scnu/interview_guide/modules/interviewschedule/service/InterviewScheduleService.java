package com.scnu.interview_guide.modules.interviewschedule.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.modules.interviewschedule.dto.CreateInterviewRequest;
import com.scnu.interview_guide.modules.interviewschedule.dto.InterviewScheduleDTO;
import com.scnu.interview_guide.modules.interviewschedule.entity.InterviewScheduleEntity;
import com.scnu.interview_guide.modules.interviewschedule.enums.InterviewStatus;
import com.scnu.interview_guide.modules.interviewschedule.mapper.InterviewScheduleMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class InterviewScheduleService {

    private final InterviewScheduleMapper interviewScheduleMapper;

    @Transactional
    public InterviewScheduleDTO create(CreateInterviewRequest request) {
        InterviewScheduleEntity entity = new InterviewScheduleEntity();
        BeanUtils.copyProperties(request, entity);
        entity.setStatus(InterviewStatus.PENDING);
        interviewScheduleMapper.insert(entity);
        return toDTO(entity);
    }

    @Transactional
    public InterviewScheduleDTO getById(Long id) {
        InterviewScheduleEntity entity = interviewScheduleMapper.selectById(id);
        if (entity == null) {
            throw new BusinessException("面试日程不存在 id："+ id);
        }
        return toDTO(entity);
    }
    private InterviewScheduleDTO toDTO(InterviewScheduleEntity entity) {
        InterviewScheduleDTO dto = new InterviewScheduleDTO();
        BeanUtils.copyProperties(entity, dto);
        return dto;
    }
}
