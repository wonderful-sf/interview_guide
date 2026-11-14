package com.scnu.interview_guide.infrastructure.file;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.resume.service.ResumeParseService;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentParseServiceTests {

    private final ResumeParseService service = new ResumeParseService(
            new ContentTypeDetectionService(), new DocumentParseService(new TextCleaningService()));

    @Test
    @DisplayName("真实解析 UTF-8 简历，保留中文与段落并移除图片路径和分隔线")
    void parseTextResume() {
        String text = "姓名：张三  \r\n\r\n\r\n技能：Java Spring Boot\r\n"
                + "image123.png\r\nfile:///tmp/image.png\r\n---\r\n"
                + "项目：简历解析\r\n";
        String result = service.parseResume(file("resume.txt", "text/plain", text.getBytes(StandardCharsets.UTF_8)));

        assertThat(result).contains("姓名：张三", "技能：Java Spring Boot", "项目：简历解析")
                .doesNotContain("image123.png", "file:", "---", "\r", "\n\n\n", "  \n");
    }

    @Test
    @DisplayName("真实生成 PDF 并提取简历正文")
    void parsePdfResume() throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(PDType1Font.HELVETICA, 12);
                content.newLineAtOffset(50, 750);
                content.showText("Java Backend Engineer - Spring Boot");
                content.endText();
            }
            document.save(output);

            assertThat(service.parseResume(file("resume.pdf", "application/pdf", output.toByteArray())))
                    .contains("Java Backend Engineer", "Spring Boot");
        }
    }

    @Test
    @DisplayName("真实生成 DOCX 并提取中文简历正文")
    void parseDocxResume() throws IOException {
        try (XWPFDocument document = new XWPFDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            document.createParagraph().createRun().setText("姓名：李四");
            document.createParagraph().createRun().setText("技能：Java、PostgreSQL");
            document.write(output);

            assertThat(service.parseResume(file("resume.docx",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document", output.toByteArray())))
                    .contains("姓名：李四", "技能：Java、PostgreSQL");
        }
    }

    @Test
    @DisplayName("空文件和没有文字的 PDF 返回空正文")
    void emptyDocumentsHaveNoText() throws IOException {
        assertThat(service.parseResume(file("empty.txt", "text/plain", new byte[0]))).isEmpty();
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            document.addPage(new PDPage());
            document.save(output);
            assertThat(service.parseResume(file("empty.pdf", "application/pdf", output.toByteArray()))).isEmpty();
        }
    }

    @Test
    @DisplayName("损坏 PDF 返回解析业务异常")
    void malformedPdfFails() {
        MockMultipartFile malformed = file("broken.pdf", "application/pdf",
                "%PDF-1.7\nnot a valid PDF".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.parseResume(malformed))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
                    assertThat(exception.getMessage()).isIn("文件解析失败", "文件读取失败");
                });
    }

    @Test
    @DisplayName("文件读取失败不回传底层异常中的文件内容")
    void readFailureHasSafeMessage() {
        MockMultipartFile unreadable = new MockMultipartFile("file", new byte[]{1}) {
            @Override
            public InputStream getInputStream() throws IOException {
                throw new IOException("private resume text");
            }
        };

        assertThatThrownBy(() -> service.parseResume(unreadable))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
                    assertThat(exception.getMessage()).isEqualTo("文件读取失败");
                });
    }

    private MockMultipartFile file(String name, String contentType, byte[] content) {
        return new MockMultipartFile("file", name, contentType, content);
    }
}
