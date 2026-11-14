package com.scnu.interview_guide.common.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** 后台任务的心跳与失联检查使用独立调度线程，避免被模型调用阻塞。 */
@Configuration
public class AsyncTaskConfig {
    @Bean
    public ThreadPoolTaskScheduler asyncTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("async-task-");
        return scheduler;
    }
}
