package com.scnu.interview_guide.modules.interview;

import com.scnu.interview_guide.InterviewGuideApplication;
import org.springframework.boot.SpringApplication;

/** 仅用于隔离浏览器联调；业务代码不包含这个入口，模型在本地返回合成数据。 */
public class InterviewBrowserTestServer {
    public static void main(String[] args) {
        SpringApplication.run(new Class<?>[]{InterviewGuideApplication.class, InterviewTestAiConfig.class}, args);
    }
}
