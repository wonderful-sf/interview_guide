package com.scnu.interview_guide.modules.resume.service;

import com.scnu.interview_guide.common.config.AppConfigProperties;
import com.scnu.interview_guide.infrastructure.file.FileValidationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ResumeUploadService {

    private final ResumeParseService parseService;
    private final AppConfigProperties appConfig;
    private final FileValidationService fileValidationService;

    private static final long MAX_FILE_SIZE = 10 * 1024 * 1024;
    /**
     * 验证文件类型
     */
    private void validateContentType(String contentType) {
        fileValidationService.validateContentTypeByList(
                contentType,
                appConfig.getAllowedTypes(),
                "不支持的文件类型: " + contentType
        );
    }
}