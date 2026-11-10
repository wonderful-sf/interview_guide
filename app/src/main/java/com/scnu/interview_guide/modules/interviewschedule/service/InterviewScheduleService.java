package com.scnu.interview_guide.modules.interviewschedule.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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
import java.util.List;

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

    public InterviewScheduleDTO getById(Long id) {
        InterviewScheduleEntity entity = interviewScheduleMapper.selectById(id);
        if (entity == null) {
            throw new BusinessException("面试日程不存在 id："+ id);
        }
        return toDTO(entity);
    }

    public List<InterviewScheduleDTO> getAll() {
        LambdaQueryWrapper<InterviewScheduleEntity> query =
                new LambdaQueryWrapper<>();

        query.orderByAsc(InterviewScheduleEntity::getInterviewTime)
                .orderByAsc(InterviewScheduleEntity::getId);

        List<InterviewScheduleEntity> entities =
                interviewScheduleMapper.selectList(query);

        return entities.stream()
                .map(this::toDTO)
                .toList();
    }
    @Transactional
    public InterviewScheduleDTO update(
            Long id, CreateInterviewRequest request) {
        InterviewScheduleEntity entity = interviewScheduleMapper.selectById(id);
        if (entity == null) {
            throw new BusinessException("面试日程不存在 id："+ id);
        }

        BeanUtils.copyProperties(request, entity, "id", "status");
        int rows = interviewScheduleMapper.updateById(entity);
        if(rows != 1){
            throw new BusinessException("更新面试日程失败 id："+ id);
        }
        return getById(id);
    }
    @Transactional
    public void delete(Long id) {
        int rows = interviewScheduleMapper.deleteById(id);
        if (rows == 0) {
            throw new BusinessException("面试日程不存在，ID：" + id);
        }
    }
    @Transactional
    public InterviewScheduleDTO updateStatus(
            Long id, InterviewStatus status) {
        InterviewScheduleEntity entity = interviewScheduleMapper.selectById(id);
        if (entity == null) {
            throw new BusinessException("面试日程不存在 id："+ id);
        }
        entity.setStatus(status);
        int rows = interviewScheduleMapper.updateById(entity);
        if(rows != 1){
            throw new BusinessException("更新面试日程状态失败 id："+ id);
        }
        return toDTO(entity);

    }
    private InterviewScheduleDTO toDTO(InterviewScheduleEntity entity) {
        InterviewScheduleDTO dto = new InterviewScheduleDTO();
        BeanUtils.copyProperties(entity, dto);
        return dto;
    }
}
