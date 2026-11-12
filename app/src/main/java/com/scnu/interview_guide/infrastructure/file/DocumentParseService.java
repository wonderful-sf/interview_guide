package com.scnu.interview_guide.infrastructure.file;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.pdf.PDFParserConfig;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.io.InputStream;

/**
 * 通用文档解析服务，使用 Apache Tika 提取正文
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentParseService {

    // 限制提取结果的字符数，与原项目保持一致。
    private static final int MAX_TEXT_LENGTH = 5 * 1024 * 1024;

    private final TextCleaningService textCleaningService;

    /**
     * 解析上传文件并清理正文，空文件返回空字符串
     *
     * @param file 上传的文档
     * @return 清理后的正文
     */
    public String parseContent(MultipartFile file) {
        if (file.isEmpty() || file.getSize() == 0) {
            log.warn("上传的文件为空，{}", file.getOriginalFilename());
            return "";
        }

        try (InputStream inputStream = file.getInputStream()) {
            return textCleaningService.cleanText(parseContent(inputStream));
        } catch (IOException e) {
            log.error("文件读取失败: {}", ErrorLogSanitizer.summarize(e), ErrorLogSanitizer.forLogging(e));
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件读取失败");
        } catch (TikaException | SAXException e) {
            log.error("文件解析失败: {}", ErrorLogSanitizer.summarize(e), ErrorLogSanitizer.forLogging(e));
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件解析失败");
        }
    }

    /**
     * 自动识别文档格式并提取正文，跳过嵌入资源
     */
    private String parseContent(InputStream inputStream) throws IOException, TikaException, SAXException {
        AutoDetectParser parser = new AutoDetectParser();
        BodyContentHandler handler = new BodyContentHandler(MAX_TEXT_LENGTH);
        Metadata metadata = new Metadata();
        ParseContext context = new ParseContext();
        context.set(Parser.class, parser);
        context.set(EmbeddedDocumentExtractor.class, new NoOpEmbeddedDocumentExtractor());

        PDFParserConfig pdfConfig = new PDFParserConfig();
        pdfConfig.setExtractInlineImages(false);
        pdfConfig.setSortByPosition(true);
        context.set(PDFParserConfig.class, pdfConfig);

        parser.parse(inputStream, handler, metadata, context);
        return handler.toString();
    }
}
