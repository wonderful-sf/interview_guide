package com.scnu.interview_guide.modules.interviewschedule.service;

import com.scnu.interview_guide.common.config.TimeFillHandler;
import com.scnu.interview_guide.modules.interviewschedule.entity.InterviewScheduleEntity;
import com.scnu.interview_guide.modules.interviewschedule.enums.InterviewStatus;
import com.scnu.interview_guide.modules.interviewschedule.mapper.InterviewScheduleMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = InterviewScheduleExpiryTests.TestConfig.class)
@Transactional
class InterviewScheduleExpiryTests {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private InterviewScheduleMapper mapper;

    @Autowired
    private InterviewScheduleService scheduleService;

    @Test
    @DisplayName("仅取消过期的待面试记录，更新修改时间，重复执行不再修改")
    void updateExpiredInterviews() {
        // PostgreSQL 临时表只在当前事务连接可见，遮蔽同名业务表；回滚时自动撤销。
        jdbcTemplate.execute("""
                CREATE TEMP TABLE interview_schedule
                (LIKE public.interview_schedule INCLUDING ALL) ON COMMIT DROP
                """);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT pg_my_temp_schema() = (
                    SELECT relnamespace FROM pg_class
                    WHERE oid = 'interview_schedule'::regclass
                )
                """, Boolean.class)).isTrue();

        LocalDateTime now = LocalDateTime.now().withNano(0);
        LocalDateTime previousUpdate = now.minusDays(2);
        InterviewScheduleEntity expired = insert(InterviewStatus.PENDING, now.minusHours(1));
        InterviewScheduleEntity future = insert(InterviewStatus.PENDING, now.plusDays(1));
        InterviewScheduleEntity completed = insert(InterviewStatus.COMPLETED, now.minusHours(1));
        InterviewScheduleEntity cancelled = insert(InterviewStatus.CANCELLED, now.minusHours(1));
        InterviewScheduleEntity rescheduled = insert(InterviewStatus.RESCHEDULED, now.minusHours(1));
        jdbcTemplate.update("UPDATE interview_schedule SET updated_at = ?",
                Timestamp.valueOf(previousUpdate));

        assertThat(scheduleService.updateExpiredInterviews()).isEqualTo(1);

        InterviewScheduleEntity updated = mapper.selectById(expired.getId());
        assertThat(updated.getStatus()).isEqualTo(InterviewStatus.CANCELLED);
        assertThat(updated.getUpdatedAt()).isAfterOrEqualTo(now);
        for (InterviewScheduleEntity unchanged : List.of(future, completed, cancelled, rescheduled)) {
            InterviewScheduleEntity stored = mapper.selectById(unchanged.getId());
            assertThat(stored.getStatus()).isEqualTo(unchanged.getStatus());
            assertThat(stored.getUpdatedAt()).isEqualTo(previousUpdate);
        }

        assertThat(scheduleService.updateExpiredInterviews()).isZero();
        assertThat(mapper.selectById(expired.getId()).getUpdatedAt()).isEqualTo(updated.getUpdatedAt());
    }

    private InterviewScheduleEntity insert(InterviewStatus status, LocalDateTime interviewTime) {
        InterviewScheduleEntity entity = new InterviewScheduleEntity();
        entity.setCompanyName("过期规则测试");
        entity.setPosition("Java后端");
        entity.setStatus(status);
        entity.setInterviewTime(interviewTime);
        mapper.insert(entity);
        return entity;
    }

    // 只加载实际 Service、Mapper 和数据库配置，避免测试中启动整点调度线程。
    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @MapperScan(basePackageClasses = InterviewScheduleMapper.class)
    @Import({InterviewScheduleService.class, TimeFillHandler.class})
    static class TestConfig {
    }
}
