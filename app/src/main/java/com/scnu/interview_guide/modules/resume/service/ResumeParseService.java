package com.scnu.interview_guide.modules.resume.service;

import com.scnu.interview_guide.infrastructure.file.ContentTypeDetectionService;
import com.scnu.interview_guide.infrastructure.file.DocumentParseService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
/**
 * 简历解析服务
 */
@Service
@RequiredArgsConstructor
public class ResumeParseService {

    private final ContentTypeDetectionService contentTypeDetectionService;
    private final DocumentParseService documentParseService;

    /**
     * 解析上传的简历文件，提取并清理正文
     *
     * @param file 上传的简历文件
     * @return 简历正文
     */
    public String parseResume(MultipartFile file) {
        return documentParseService.parseContent(file);
    }

    /**
     * 检测文件的MIME类型
     */
    public String detectContentType(MultipartFile file) {
        return contentTypeDetectionService.detectContentType(file);
    }
}
