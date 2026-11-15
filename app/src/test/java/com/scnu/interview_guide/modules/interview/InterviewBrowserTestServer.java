package com.scnu.interview_guide.modules.interview;

import com.scnu.interview_guide.InterviewGuideApplication;
import org.springframework.boot.SpringApplication;

/** 仅用于隔离浏览器联调；业务代码不包含这个入口，模型在本地返回合成数据。 */
public class InterviewBrowserTestServer {
    public static void main(String[] args) throws Exception {
        var options=new java.util.ArrayList<>(java.util.Arrays.asList(args));
        com.sun.net.httpserver.HttpServer stub=null;
        if(Boolean.getBoolean("interview.browser.knowledgebase")) {
            stub=com.scnu.interview_guide.modules.knowledgebase.KnowledgeBaseBrowserTestServer.startEmbeddingStub();
            options.addAll(java.util.List.of("--app.embedding.enabled=true","--app.embedding.api-key=test-embedding-key",
                    "--app.embedding.model=test-embedding","--app.embedding.dimensions=1024",
                    "--app.embedding.base-url=http://127.0.0.1:18091/v1","--app.knowledge-base.vectorization.enabled=true"));
        }
        org.springframework.context.ConfigurableApplicationContext context;
        try {
            context=SpringApplication.run(new Class<?>[]{InterviewGuideApplication.class, InterviewTestAiConfig.class}, options.toArray(String[]::new));
        } catch(RuntimeException error) {
            if(stub!=null) stub.stop(0);
            throw error;
        }
        if(Boolean.getBoolean("interview.browser.prepare-storage")) {
            var client=context.getBean(software.amazon.awssdk.services.s3.S3Client.class);
            String bucket=context.getBean(com.scnu.interview_guide.common.config.StorageConfigProperties.class).getBucket();
            try { client.headBucket(software.amazon.awssdk.services.s3.model.HeadBucketRequest.builder().bucket(bucket).build()); }
            catch(software.amazon.awssdk.services.s3.model.NoSuchBucketException missing) {
                client.createBucket(software.amazon.awssdk.services.s3.model.CreateBucketRequest.builder().bucket(bucket).build());
            }
        }
    }
}
