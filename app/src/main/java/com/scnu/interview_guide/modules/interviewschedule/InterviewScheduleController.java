package com.scnu.interview_guide.modules.interviewschedule;

import com.scnu.interview_guide.common.result.Result;
import com.scnu.interview_guide.modules.interviewschedule.dto.CreateInterviewRequest;
import com.scnu.interview_guide.modules.interviewschedule.dto.InterviewScheduleDTO;
import com.scnu.interview_guide.modules.interviewschedule.dto.ParseRequest;
import com.scnu.interview_guide.modules.interviewschedule.dto.ParseResponse;
import com.scnu.interview_guide.modules.interviewschedule.enums.InterviewStatus;
import com.scnu.interview_guide.modules.interviewschedule.service.InterviewScheduleService;
import com.scnu.interview_guide.modules.interviewschedule.service.InterviewParseService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@RestController
@RequestMapping("/api/interview-schedule")
@RequiredArgsConstructor
public class InterviewScheduleController {
    private final InterviewScheduleService scheduleService;
    private final InterviewParseService parseService;

    /**
     * 解析面试邀约文本，返回待用户确认的信息，不创建日程
     */
    @PostMapping("/parse")
    public Result<ParseResponse> parse(@Valid @RequestBody ParseRequest request) {
        return Result.success(parseService.parse(request.getRawText()));
    }

    /**
     * 创建面试记录
     *
     * @param request 创建请求
     * @return 创建的面试记录
     */
    @PostMapping
    public Result<InterviewScheduleDTO> create(@Valid @RequestBody CreateInterviewRequest request) {
        log.info("创建面试记录: {} - {}", request.getCompanyName(), request.getPosition());
        InterviewScheduleDTO dto = scheduleService.create(request);
        return Result.success(dto);
    }
    /**
     * 根据ID获取面试记录
     *
     * @param id 面试记录ID
     * @return 面试记录详情
     */
    @GetMapping("/{id}")
    public Result<InterviewScheduleDTO> getById(@PathVariable Long id) {
        InterviewScheduleDTO dto = scheduleService.getById(id);
        return Result.success(dto);
    }

    /**
     * 按状态和面试时间范围查询；不传条件时返回全部记录
     *
     * @return 所有面试记录
     */
    @GetMapping
    public Result<List<InterviewScheduleDTO>> getAll(
            @RequestParam(required = false) InterviewStatus status,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime start,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime end) {
        return Result.success(scheduleService.getAll(status, start, end));
    }
    /**
     * 更新面试记录
     *
     * @param id 面试记录ID
     * @param request 更新请求
     * @return 更新后的面试记录
     */
    @PutMapping("/{id}")
    public Result<InterviewScheduleDTO> update(
            @PathVariable Long id,
            @Valid @RequestBody CreateInterviewRequest request) {
        log.info("更新面试记录: ID={}", id);
        return Result.success(scheduleService.update(id, request));
    }

    /**
     * 删除面试记录
     *
     * @param id 面试记录ID
     * @return 删除结果
     */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        log.info("删除面试记录: ID={}", id);
        scheduleService.delete(id);
        return Result.success(null);
    }

    /**
     * 更新面试记录状态
     *
     * @param id 面试记录ID
     * @param status 新的状态
     * @return 更新后的面试记录
    * */
    @RequestMapping(path = "/{id}/status", method = {RequestMethod.PATCH, RequestMethod.PUT})
    public Result<InterviewScheduleDTO> updateStatus(
            @PathVariable Long id,
            @RequestParam InterviewStatus status) {
        log.info("更新面试状态: ID={}, status={}", id, status);
        return Result.success(scheduleService.updateStatus(id, status));
    }
}
