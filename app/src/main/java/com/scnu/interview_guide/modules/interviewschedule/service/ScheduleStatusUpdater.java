package com.scnu.interview_guide.modules.interviewschedule.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class ScheduleStatusUpdater {

    private final InterviewScheduleService scheduleService;

    @Scheduled(cron = "0 0 * * * ?")
    public void updateExpiredInterviews() {
        int updated = scheduleService.updateExpiredInterviews();

        if (updated > 0) {
            log.info("已将 {} 条过期面试标记为已取消", updated);
        }
    }
}