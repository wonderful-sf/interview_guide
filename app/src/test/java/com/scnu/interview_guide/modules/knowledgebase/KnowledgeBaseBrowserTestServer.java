package com.scnu.interview_guide.modules.knowledgebase;

import com.scnu.interview_guide.InterviewGuideApplication;
import org.springframework.boot.SpringApplication;

/** 浏览器验收专用入口，连接隔离依赖，关闭两类 AI 消费者。 */
public class KnowledgeBaseBrowserTestServer {
    public static void main(String[] args) {
        SpringApplication.run(InterviewGuideApplication.class, args);
    }
}
