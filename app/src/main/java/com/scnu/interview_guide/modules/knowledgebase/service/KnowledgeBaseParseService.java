package com.scnu.interview_guide.modules.knowledgebase.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.infrastructure.file.ContentTypeDetectionService;
import com.scnu.interview_guide.infrastructure.file.DocumentParseService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.Set;

/** 复用简历的 Tika 和文本清洗能力，不调用模型。 */
@Service
@RequiredArgsConstructor
public class KnowledgeBaseParseService {
    private static final Set<String> ALLOWED_TYPES = Set.of("application/pdf", "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "text/plain",
            "text/markdown", "text/x-markdown", "text/x-web-markdown", "application/rtf", "text/rtf");
    private final ContentTypeDetectionService detectionService;
    private final DocumentParseService documentParseService;

    /** 按实际内容识别格式，拒绝可执行文件、图片及伪装成文档的文件。 */
    public String detectAndValidateContentType(MultipartFile file) {
        String type = detectionService.detectContentType(file);
        if (type == null || !ALLOWED_TYPES.contains(type.toLowerCase(java.util.Locale.ROOT))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "仅支持 PDF、DOCX、DOC、TXT、MD、RTF 文档");
        }
        return type;
    }

    /** 解析并清理正文；空正文或扫描 PDF 明确失败，不保存假成功记录。 */
    public String parseContent(MultipartFile file) {
        final String text;
        try {
            text = documentParseService.parseContent(file);
        } catch (BusinessException e) {
            throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_PARSE_FAILED, "文档解析失败，请检查文件是否损坏或正文过长");
        }
        if (text == null || text.isBlank()) {
            throw new BusinessException(ErrorCode.KNOWLEDGE_BASE_PARSE_FAILED,
                    "无法提取正文，请上传含文字的文档；扫描图片需要先进行 OCR");
        }
        return text;
    }
}
