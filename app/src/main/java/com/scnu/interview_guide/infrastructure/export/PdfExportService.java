package com.scnu.interview_guide.infrastructure.export;

import com.itextpdf.io.font.PdfEncodings;
import com.itextpdf.kernel.colors.DeviceRgb;
import com.itextpdf.kernel.geom.PageSize;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.layout.Document;
import com.itextpdf.layout.element.Cell;
import com.itextpdf.layout.element.Div;
import com.itextpdf.layout.element.Paragraph;
import com.itextpdf.layout.element.Table;
import com.itextpdf.layout.font.FontProvider;
import com.itextpdf.layout.properties.TextAlignment;
import com.itextpdf.layout.properties.UnitValue;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import com.scnu.interview_guide.modules.resume.dto.ResumeAnalysisResponse;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.interview.dto.InterviewReportDTO;
import com.scnu.interview_guide.modules.hireuresume.dto.OnlineResumeView;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/** 参考原项目使用 iText 生成报告，字体随应用打包，不依赖服务器安装中文字体。 */
@Slf4j
@Service
public class PdfExportService {
    private static final DeviceRgb ACCENT = new DeviceRgb(41, 128, 185);
    private static final DeviceRgb SECTION = new DeviceRgb(52, 73, 94);
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 从持久化报告生成文字面试 PDF，保留中文、每题评价和参考答案。 */
    public byte[] exportInterview(InterviewReportDTO report) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (Document document = new Document(new PdfDocument(new PdfWriter(output)), PageSize.A4)) {
            configureFonts(document); document.setMargins(40, 42, 40, 42); document.setFontSize(11);
            document.add(new Paragraph("模拟面试报告").setFontSize(24).setBold()
                    .setTextAlignment(TextAlignment.CENTER).setFontColor(ACCENT));
            document.add(text("会话编号：" + report.sessionId()));
            document.add(section("综合评分：" + report.overallScore() + " / 100"));
            document.add(text(report.overallFeedback()));
            document.add(section("分类评分"));
            for (var c : report.categoryScores()) document.add(text(c.category() + "：" + c.score() + "分（" + c.questionCount() + "题）"));
            document.add(section("优势亮点")); report.strengths().forEach(s -> document.add(text("• " + s)));
            document.add(section("改进建议")); report.improvements().forEach(s -> document.add(text("• " + s)));
            for (var q : report.questionDetails()) {
                Div question = new Div().setKeepTogether(true);
                question.add(section("第" + (q.questionIndex() + 1) + "题 · " + q.category() + " · " + q.score() + "分"));
                question.add(text(q.question())); question.add(text("回答：" + q.userAnswer()));
                question.add(text("评价：" + q.feedback()));
                report.referenceAnswers().stream().filter(r -> r.questionIndex() == q.questionIndex()).findFirst().ifPresent(r -> {
                    question.add(text("参考答案：" + r.referenceAnswer()));
                    question.add(text("核心要点：" + String.join("；", r.keyPoints())));
                });
                document.add(question);
            }
        } catch (Exception e) {
            log.error("面试报告导出失败", ErrorLogSanitizer.forLogging(e));
            throw new BusinessException(ErrorCode.EXPORT_PDF_FAILED);
        }
        return output.toByteArray();
    }

    /** 将 HireU 在线简历导出为中文 PDF，不包含手机号和微信号。 */
    public byte[] exportOnlineResume(OnlineResumeView resume) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (Document document = new Document(new PdfDocument(new PdfWriter(output)), PageSize.A4)) {
            configureFonts(document);
            document.setMargins(40, 42, 40, 42);
            document.setFontSize(11);
            document.add(new Paragraph(clean(resume.fullName() == null || resume.fullName().isBlank()
                    ? resume.nickname() : resume.fullName())).setFontSize(24).setBold()
                    .setTextAlignment(TextAlignment.CENTER).setFontColor(ACCENT).setMarginBottom(16));
            String personal = genderLabel(resume.gender())
                    + (resume.age() == null ? "" : "    " + resume.age() + "岁");
            if (!personal.isBlank()) document.add(text(personal));

            addListSection(document, "求职意向", resume.jobIntentions());
            addListSection(document, "技能标签", resume.skillTags());

            if (!resume.workExperiences().isEmpty()) {
                document.add(section("工作经历"));
                for (var work : resume.workExperiences()) {
                    document.add(text(clean(work.position()) + " · " + clean(work.company())
                            + "    " + dateRange(work.startDate(), work.endDate(), work.current())).setBold());
                    document.add(text(work.description()));
                }
            }
            if (!resume.projectExperiences().isEmpty()) {
                document.add(section("项目经历"));
                for (var project : resume.projectExperiences()) {
                    document.add(text(clean(project.name())
                            + (project.role() == null || project.role().isBlank() ? "" : " · " + clean(project.role()))
                            + "    " + dateRange(project.startDate(), project.endDate(), false)).setBold());
                    addListSection(document, "技术", project.technologies());
                    document.add(text(project.description()));
                }
            }
            if (!resume.educationExperiences().isEmpty()) {
                document.add(section("教育经历"));
                for (var education : resume.educationExperiences()) {
                    document.add(text(clean(education.school())
                            + (education.major() == null || education.major().isBlank() ? "" : " · " + clean(education.major()))
                            + (education.degree() == null || education.degree().isBlank() ? "" : " · " + clean(education.degree()))
                            + "    " + dateRange(education.startDate(), education.endDate(), false)));
                }
            }
        } catch (IOException | RuntimeException error) {
            log.error("生成 HireU 在线简历 PDF 失败", ErrorLogSanitizer.forLogging(error));
            throw new BusinessException(ErrorCode.EXPORT_PDF_FAILED, "PDF 生成失败，请稍后重试");
        }
        return output.toByteArray();
    }

    /** 将已持久化的分析结果排版为支持中文和自动分页的 PDF。 */
    public byte[] exportResumeAnalysis(ResumeEntity resume, ResumeAnalysisResponse analysis) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (Document document = new Document(new PdfDocument(new PdfWriter(output)), PageSize.A4)) {
            configureFonts(document);
            document.setMargins(40, 42, 40, 42);
            document.setFontSize(11);
            document.add(new Paragraph("简历分析报告").setFontSize(24).setBold()
                    .setTextAlignment(TextAlignment.CENTER).setFontColor(ACCENT).setMarginBottom(20));

            document.add(section("基本信息"));
            document.add(text("文件名：" + clean(resume.getOriginalFilename())));
            document.add(text("上传时间：" + (resume.getUploadedAt() == null
                    ? "未知" : DATE_FORMAT.format(resume.getUploadedAt()))));

            document.add(section("综合评分"));
            document.add(text("总分：" + analysis.overallScore() + " / 100")
                    .setFontSize(18).setFontColor(ACCENT));

            if (analysis.scoreDetail() != null) {
                document.add(section("各维度评分"));
                Table table = new Table(UnitValue.createPercentArray(new float[]{3, 1})).useAllAvailableWidth();
                scoreRow(table, "项目经验", analysis.scoreDetail().projectScore(), 40);
                scoreRow(table, "技能匹配度", analysis.scoreDetail().skillMatchScore(), 20);
                scoreRow(table, "内容完整性", analysis.scoreDetail().contentScore(), 15);
                scoreRow(table, "结构清晰度", analysis.scoreDetail().structureScore(), 15);
                scoreRow(table, "表达专业性", analysis.scoreDetail().expressionScore(), 10);
                document.add(table);
            }

            document.add(section("简历摘要"));
            document.add(text(analysis.summary()));
            document.add(section("优势亮点"));
            if (analysis.strengths() == null || analysis.strengths().isEmpty()) {
                document.add(text("暂无"));
            } else {
                for (int i = 0; i < analysis.strengths().size(); i++) {
                    document.add(text((i + 1) + ". " + clean(analysis.strengths().get(i))));
                }
            }

            document.add(section("改进建议"));
            if (analysis.suggestions() == null || analysis.suggestions().isEmpty()) {
                document.add(text("暂无"));
            } else {
                for (var suggestion : analysis.suggestions()) {
                    document.add(text("【" + clean(suggestion.priority()) + "】" + clean(suggestion.category()))
                            .setBold().setKeepWithNext(true).setMarginTop(8));
                    document.add(text("问题：" + clean(suggestion.issue())));
                    document.add(text("建议：" + clean(suggestion.recommendation())));
                }
            }
        } catch (IOException | RuntimeException error) {
            log.error("生成简历分析 PDF 失败", ErrorLogSanitizer.forLogging(error));
            throw new BusinessException(ErrorCode.EXPORT_PDF_FAILED, "PDF 生成失败，请稍后重试");
        }
        return output.toByteArray();
    }

    /** 配置随应用打包的中文和符号字体。 */
    private void configureFonts(Document document) throws IOException {
        FontProvider provider = new FontProvider();
        registerFont(provider, "fonts/ZhuqueFangsong-Regular.ttf", "report-cjk");
        registerFont(provider, "fonts/NotoSansSymbols-Regular.ttf", "report-symbols");
        document.setFontProvider(provider);
        document.setFontFamily("report-cjk", "report-symbols");
    }

    /** 从类路径读取并注册字体，避免依赖系统字体。 */
    private void registerFont(FontProvider provider, String path, String alias) throws IOException {
        try (var stream = getClass().getClassLoader().getResourceAsStream(path)) {
            if (stream == null || !provider.getFontSet().addFont(stream.readAllBytes(), PdfEncodings.IDENTITY_H, alias)) {
                throw new IOException("报告字体缺失或无效");
            }
        }
    }

    /** 生成尽量与下一段同页的章节标题。 */
    private Paragraph section(String title) {
        return new Paragraph(title).setFontSize(14).setBold().setFontColor(SECTION)
                .setMarginTop(15).setMarginBottom(6).setKeepWithNext(true);
    }

    /** 生成正文段落并清理不支持的符号。 */
    private Paragraph text(String value) {
        return new Paragraph(clean(value)).setMarginBottom(5);
    }

    private void addListSection(Document document, String title, java.util.List<String> values) {
        if (values == null || values.isEmpty()) return;
        document.add(section(title));
        document.add(text(String.join(" · ", values)));
    }

    private String dateRange(LocalDate start, LocalDate end, boolean current) {
        String left = start == null ? "" : start.toString();
        String right = current ? "至今" : end == null ? "" : end.toString();
        if (left.isBlank()) return right;
        return right.isBlank() ? left : left + " - " + right;
    }

    private String genderLabel(com.scnu.interview_guide.modules.hireuresume.enums.ResumeGender gender) {
        if (gender == null || gender == com.scnu.interview_guide.modules.hireuresume.enums.ResumeGender.UNDISCLOSED) return "";
        return switch (gender) {
            case MALE -> "男";
            case FEMALE -> "女";
            case OTHER -> "其他";
            case UNDISCLOSED -> "";
        };
    }

    /** 为评分表添加一行维度名称和分值。 */
    private void scoreRow(Table table, String label, int score, int maximum) {
        table.addCell(new Cell().add(text(label)).setPadding(6));
        table.addCell(new Cell().add(text(score + " / " + maximum))
                .setTextAlignment(TextAlignment.CENTER).setPadding(6));
    }

    /** 处理空值并移除字体不支持的表情符号。 */
    private String clean(String value) {
        return value == null ? "" : value.replaceAll("[\\p{So}\\p{Cs}]", "").trim();
    }
}
