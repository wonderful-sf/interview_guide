package com.scnu.interview_guide.modules.interviewschedule.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.interviewschedule.dto.CreateInterviewRequest;
import com.scnu.interview_guide.modules.interviewschedule.dto.InterviewScheduleDTO;
import com.scnu.interview_guide.modules.interviewschedule.entity.InterviewScheduleEntity;
import com.scnu.interview_guide.modules.interviewschedule.enums.InterviewStatus;
import com.scnu.interview_guide.modules.interviewschedule.mapper.InterviewScheduleMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@Slf4j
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
            throw new BusinessException(ErrorCode.INTERVIEW_SCHEDULE_NOT_FOUND,"面试日程不存在 id："+ id);
        }
        return toDTO(entity);
    }

    public List<InterviewScheduleDTO> getAll(
            InterviewStatus status, LocalDateTime start, LocalDateTime end) {
        if (start != null && end != null && start.isAfter(end)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,"开始时间不能晚于结束时间");
        }

        LambdaQueryWrapper<InterviewScheduleEntity> query =
                new LambdaQueryWrapper<>();

        query.eq(status != null, InterviewScheduleEntity::getStatus, status)
                .ge(start != null, InterviewScheduleEntity::getInterviewTime, start)
                .le(end != null, InterviewScheduleEntity::getInterviewTime, end)
                .orderByAsc(InterviewScheduleEntity::getInterviewTime)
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
            throw new BusinessException(ErrorCode.INTERVIEW_SCHEDULE_NOT_FOUND,"面试日程不存在 id："+ id);
        }

        BeanUtils.copyProperties(request, entity, "id", "status");
        int rows = interviewScheduleMapper.updateById(entity);
        if(rows != 1){
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,"更新面试日程失败 id："+ id);
        }
        return getById(id);
    }
    @Transactional
    public void delete(Long id) {
        int rows = interviewScheduleMapper.deleteById(id);
        if (rows == 0) {
            throw new BusinessException(ErrorCode.INTERVIEW_SCHEDULE_NOT_FOUND,"面试日程不存在，ID：" + id);
        }
    }
    @Transactional
    public InterviewScheduleDTO updateStatus(
            Long id, InterviewStatus status) {
        InterviewScheduleEntity entity = interviewScheduleMapper.selectById(id);
        if (entity == null) {
            throw new BusinessException(ErrorCode.INTERVIEW_SCHEDULE_NOT_FOUND,"面试日程不存在 id："+ id);
        }
        entity.setStatus(status);
        int rows = interviewScheduleMapper.updateById(entity);
        if(rows != 1){
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,"更新面试日程状态失败 id："+ id);
        }
        return toDTO(entity);

    }
    /** 每小时将已超过开始时间的待面试日程标记为取消。 */
    @Scheduled(cron = "0 0 * * * ?")
    @Transactional
    public int updateExpiredInterviews() {
        LocalDateTime now = LocalDateTime.now();

        LambdaUpdateWrapper<InterviewScheduleEntity> update =
                new LambdaUpdateWrapper<>();

        update.eq(InterviewScheduleEntity::getStatus, InterviewStatus.PENDING)
                .lt(InterviewScheduleEntity::getInterviewTime, now)
                .set(InterviewScheduleEntity::getStatus, InterviewStatus.CANCELLED)
                .set(InterviewScheduleEntity::getUpdatedAt, now);

        int updated = interviewScheduleMapper.update(null, update);
        if (updated > 0) log.info("已将 {} 条过期面试标记为已取消", updated);
        return updated;
    }
    private InterviewScheduleDTO toDTO(InterviewScheduleEntity entity) {
        InterviewScheduleDTO dto = new InterviewScheduleDTO();
        BeanUtils.copyProperties(entity, dto);
        return dto;
    }
}
