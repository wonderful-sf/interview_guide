package com.scnu.interview_guide.modules.assistant.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.assistant.dto.AssistantMockInterviewRequest;
import com.scnu.interview_guide.modules.assistant.dto.AssistantMockInterviewResult;
import com.scnu.interview_guide.modules.assistant.dto.CandidateProfileContext;
import com.scnu.interview_guide.modules.assistant.dto.CandidateInterviewReviewSummary;
import com.scnu.interview_guide.modules.assistant.dto.CandidateInterviewReviewSummary.LowScoreQuestion;
import com.scnu.interview_guide.modules.assistant.dto.CandidateResumeAnalysisSummary;
import com.scnu.interview_guide.modules.assistant.dto.CandidateProfileContext.OnlineResume;
import com.scnu.interview_guide.modules.assistant.dto.CandidateProfileContext.PresetSkill;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.service.HireUJobService;
import com.scnu.interview_guide.modules.hireuresume.service.OnlineResumeService;
import com.scnu.interview_guide.modules.interview.dto.CreateInterviewRequest;
import com.scnu.interview_guide.modules.interview.dto.InterviewReportDTO;
import com.scnu.interview_guide.modules.interview.entity.InterviewSessionEntity;
import com.scnu.interview_guide.modules.interview.service.InterviewPersistenceService;
import com.scnu.interview_guide.modules.interview.service.InterviewSessionService;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService.CategoryDTO;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService.SkillDTO;
import com.scnu.interview_guide.modules.knowledgebase.dto.KnowledgeBaseListItemDTO;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseListService;
import com.scnu.interview_guide.modules.resume.dto.ResumeFileDTO;
import com.scnu.interview_guide.modules.resume.entity.ResumeAnalysisEntity;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;
import java.util.List;
import java.util.Locale;

import static com.scnu.interview_guide.modules.interview.skill.InterviewSkillService.CUSTOM_SKILL_ID;
import static com.scnu.interview_guide.modules.interview.skill.InterviewSkillService.CUSTOM_SKILL_NAME;
import static com.scnu.interview_guide.modules.interview.skill.InterviewSkillService.MIN_JD_LENGTH;

@Service
@RequiredArgsConstructor
public class InternalAssistantToolService {
    private static final String DEFAULT_SKILL_ID = "system-design";

    private final HireUJobService jobs;
    private final OnlineResumeService onlineResumes;
    private final ResumePersistenceService resumes;
    private final InterviewSkillService skills;
    private final KnowledgeBaseListService knowledgeBases;
    private final InterviewSessionService interviews;
    private final InterviewPersistenceService interviewPersistence;
    private final ObjectMapper json;

    /** 汇总活跃求职者的简历摘要与可用的面试、知识库资源。 */
    public CandidateProfileContext profileContext(Long accountId) {
        OnlineResume onlineResume = resumeContext(accountId);
        var uploaded = resumes.findLatestFile(accountId)
                .map(file -> new ResumeFileDTO(file.getId(), file.getOriginalFilename())).orElse(null);
        var presets = skills.getAllSkills().stream()
                .map(skill -> new PresetSkill(skill.id(), skill.name(), skill.description())).toList();
        var completed = knowledgeBases.listKnowledgeBases("COMPLETED", "time").stream()
                .map(KnowledgeBaseListItemDTO::id).toList();
        return new CandidateProfileContext(onlineResume, uploaded, presets, completed);
    }

    /** 返回账号本人最近的文件简历及每份简历的最新分析摘要。 */
    public List<CandidateResumeAnalysisSummary> resumeAnalyses(Long accountId, int limit) {
        int boundedLimit = Math.clamp(limit, 1, 5);
        return resumes.findRecentFileResumes(accountId, boundedLimit).stream()
                .map(this::resumeAnalysis)
                .toList();
    }

    /** 返回现有可见性规则允许该账号读取的近期模拟面试复盘。 */
    public List<CandidateInterviewReviewSummary> interviewReviews(Long accountId, int limit) {
        int boundedLimit = Math.clamp(limit, 1, 10);
        List<InterviewSessionEntity> visibleSessions = interviewPersistence.listVisibleTo(accountId).stream()
                .limit(boundedLimit)
                .toList();
        if (visibleSessions.isEmpty()) return List.of();
        Map<String, String> skillNames = skills.getAllSkills().stream()
                .collect(java.util.stream.Collectors.toMap(SkillDTO::id, SkillDTO::name, (first, ignored) -> first));
        skillNames.put(CUSTOM_SKILL_ID, CUSTOM_SKILL_NAME);
        return visibleSessions.stream()
                .map(session -> interviewReview(session, skillNames))
                .toList();
    }

    private CandidateResumeAnalysisSummary resumeAnalysis(ResumeEntity resume) {
        ResumeAnalysisEntity analysis = resumes.getLatestAnalysis(resume.getId()).orElse(null);
        if (analysis == null) {
            return new CandidateResumeAnalysisSummary(resume.getId(), clean(resume.getOriginalFilename(), 180),
                    resume.getAnalyzeStatus(), null, null, null, null, null, null, null, List.of(), List.of(), null);
        }
        return new CandidateResumeAnalysisSummary(resume.getId(), clean(resume.getOriginalFilename(), 180),
                resume.getAnalyzeStatus(), analysis.getOverallScore(), analysis.getContentScore(),
                analysis.getStructureScore(), analysis.getSkillMatchScore(), analysis.getExpressionScore(),
                analysis.getProjectScore(), clean(analysis.getSummary(), 500),
                readShortList(analysis.getStrengthsJson(), 4, 120, 500),
                readSuggestions(analysis.getSuggestionsJson()), analysis.getAnalyzedAt());
    }

    private CandidateInterviewReviewSummary interviewReview(InterviewSessionEntity session, Map<String, String> skillNames) {
        InterviewReportDTO report = session.getReportJson() == null || session.getReportJson().isBlank()
                ? null : json.readValue(session.getReportJson(), InterviewReportDTO.class);
        List<LowScoreQuestion> lowScores = report == null || report.questionDetails() == null ? List.of()
                : report.questionDetails().stream()
                .filter(question -> question.score() < 60)
                .sorted(Comparator.comparingInt(InterviewReportDTO.QuestionEvaluation::score))
                .limit(3)
                .map(question -> new LowScoreQuestion(clean(question.category(), 60),
                        clean(question.question(), 220), question.score(), clean(question.feedback(), 180)))
                .toList();
        return new CandidateInterviewReviewSummary(session.getSessionId(),
                skillNames.getOrDefault(session.getSkillId(), clean(session.getSkillId(), 100)),
                session.getDifficulty(), session.getStatus(), session.getEvaluateStatus(),
                report == null ? session.getOverallScore() : Integer.valueOf(report.overallScore()),
                report == null ? null : clean(report.overallFeedback(), 420),
                report == null || report.strengths() == null ? List.of() : cleanList(report.strengths(), 3, 110, 360),
                report == null || report.improvements() == null ? List.of()
                        : cleanList(report.improvements(), 4, 110, 440),
                lowScores, session.getCreatedAt());
    }

    private List<String> readShortList(String value, int maxItems, int itemLength, int totalLength) {
        if (value == null || value.isBlank()) return List.of();
        return cleanList(Arrays.asList(json.readValue(value, String[].class)), maxItems, itemLength, totalLength);
    }

    private List<String> readSuggestions(String value) {
        if (value == null || value.isBlank()) return List.of();
        JsonNode suggestions = json.readTree(value);
        if (!suggestions.isArray()) return List.of();
        List<String> summaries = new ArrayList<>();
        for (JsonNode suggestion : suggestions) {
            if (suggestion.isString()) {
                summaries.add(suggestion.asString());
            } else if (suggestion.isObject()) {
                String priority = clean(suggestion.path("priority").asString(null), 20);
                String category = clean(suggestion.path("category").asString(null), 40);
                String issue = clean(suggestion.path("issue").asString(null), 80);
                String recommendation = clean(suggestion.path("recommendation").asString(null), 100);
                StringBuilder summary = new StringBuilder();
                if (priority != null) summary.append('[').append(priority).append(']');
                if (category != null) summary.append('[').append(category).append(']');
                if (issue != null) summary.append(summary.isEmpty() ? "" : " ").append(issue);
                if (recommendation != null) {
                    summary.append(issue == null ? (summary.isEmpty() ? "" : " ") : " -> ")
                            .append(recommendation);
                }
                summaries.add(summary.toString());
            }
        }
        return cleanList(summaries, 5, 140, 700);
    }

    private List<String> cleanList(List<String> values, int maxItems, int itemLength, int totalLength) {
        List<String> result = new ArrayList<>();
        int remaining = totalLength;
        for (String value : values) {
            if (result.size() >= maxItems || remaining <= 0) break;
            String item = clean(value, Math.min(itemLength, remaining));
            if (item != null) {
                result.add(item);
                remaining -= item.length();
            }
        }
        return List.copyOf(result);
    }

    private String clean(String value, int maxLength) {
        if (value == null) return null;
        String normalized = value.replaceAll("\\s+", " ").strip();
        if (normalized.isEmpty()) return null;
        return normalized.length() <= maxLength ? normalized : normalized.substring(0, maxLength);
    }

    /** 在事务外准备方向和简历，复用文字面试创建与请求幂等。 */
    public AssistantMockInterviewResult createMockInterview(AssistantMockInterviewRequest request) {
        Long accountId = request.accountId();
        OnlineResume onlineResume = resumeContext(accountId);
        var result = interviews.createAssistantSession(accountId, request.requestId(),
                () -> prepareInterview(request, onlineResume));
        var session = result.session();
        String skillName = CUSTOM_SKILL_ID.equals(session.getSkillId())
                ? CUSTOM_SKILL_NAME : skills.getSkill(session.getSkillId()).name();
        String resumeLabel = session.getResumeId() != null ? result.filename()
                : StringUtils.hasText(session.getResumeText()) ? "在线简历" : null;
        return new AssistantMockInterviewResult(session.getSessionId(), skillName, session.getDifficulty(),
                session.getTotalQuestions(), resumeLabel);
    }

    /** 只为新会话解析 JD 并解析本次选定的简历来源。 */
    private CreateInterviewRequest prepareInterview(AssistantMockInterviewRequest request, OnlineResume onlineResume) {
        JobView job = request.targetJobId() == null ? null : jobs.getPublished(request.targetJobId());
        String jdText = job == null ? (request.jdText() == null ? "" : request.jdText().strip()) : jobJd(job);
        String roleText = job == null ? jdText : job.title() + "\n" + job.description();
        List<String> tags = job == null ? List.of() : job.skillTags();
        // 岗位模板的字段名和固定元数据不能把过短的职责描述凑够字数。
        String jdContent = roleText + String.join("", tags);
        String requested = request.skillId();
        boolean explicitPreset = job == null && StringUtils.hasText(requested) && !CUSTOM_SKILL_ID.equals(requested);
        boolean custom = !explicitPreset && jdContent.strip().length() >= MIN_JD_LENGTH;
        List<CategoryDTO> categories = custom ? skills.parseJd(jdText) : null;
        String skillId = explicitPreset ? requested : custom ? CUSTOM_SKILL_ID : presetSkill(requested, roleText, tags);

        var selection = request.resumeSelection();
        Long resumeId = selection != null ? selection.fileId() : request.useResume()
                ? resumes.findLatestFile(request.accountId()).map(file -> file.getId()).orElse(null) : null;
        boolean useOnline = resumeId == null && (selection != null || request.useResume());
        if (selection != null && useOnline && onlineResume == null)
            throw new BusinessException(ErrorCode.RESUME_NOT_FOUND, "选定的在线简历已不存在");
        String resumeText = useOnline && onlineResume != null
                ? json.writerWithDefaultPrettyPrinter().writeValueAsString(onlineResume) : null;
        return new CreateInterviewRequest(resumeText, request.questionCount(), resumeId, resumeId != null,
                skillId, request.difficulty(), categories, jdText, request.requestId(), true);
    }

    /** 只投影求职意向、技能与经历，公开设置不影响本人访问。 */
    private OnlineResume resumeContext(Long accountId) {
        var view = onlineResumes.findMine(accountId);
        return view == null ? null : OnlineResume.from(view);
    }

    /** 组装职位文本，保留任职条件、技能和完整描述。 */
    private String jobJd(JobView job) {
        String salary = job.salaryNegotiable() ? "面议" : job.salaryMin() + " - " + job.salaryMax() + " 元/月";
        return """
                岗位：%s
                城市：%s
                用工类型：%s
                月薪：%s
                经验要求：%s
                学历要求：%s
                技术标签：%s
                职位描述：
                %s
                """.formatted(job.title(), job.city(), job.employmentType(), salary, job.experienceLevel(),
                job.educationLevel(), String.join("、", job.skillTags()), job.description()).strip();
    }

    /** 用岗位名称和技能标签匹配预设方向，未匹配时采用指定方向或系统设计。 */
    private String presetSkill(String requested, String roleText, List<String> tags) {
        if (StringUtils.hasText(roleText) || !tags.isEmpty()) {
            String text = (roleText + " " + String.join(" ", tags)).toLowerCase(Locale.ROOT);
            var match = skills.getAllSkills().stream()
                    .map(skill -> new SkillMatch(skill, scorePreset(skill, text, tags)))
                    .filter(matchScore -> matchScore.score() > 0)
                    .max(Comparator.comparingInt(SkillMatch::score)
                            .thenComparingInt(matchScore -> -matchScore.skill().id().length()));
            if (match.isPresent()) return match.get().skill().id();
        }
        if (!StringUtils.hasText(requested) || CUSTOM_SKILL_ID.equals(requested)) return DEFAULT_SKILL_ID;
        return skills.getSkill(requested).id();
    }

    /** 优先匹配方向名称和关键词，技术标签用于补充判断。 */
    private int scorePreset(SkillDTO skill, String text, List<String> tags) {
        String name = skill.name().toLowerCase(Locale.ROOT);
        if (text.contains(name)) return 100;
        long terms = Arrays.stream(name.split("\\s+|与|工程|开发"))
                .filter(term -> !term.isBlank() && text.contains(term)).count();
        String description = skill.description() == null ? "" : skill.description().toLowerCase(Locale.ROOT);
        long technologies = tags.stream().map(tag -> tag.toLowerCase(Locale.ROOT))
                .filter(description::contains).count();
        return (int) (terms * 3 + technologies);
    }

    private record SkillMatch(SkillDTO skill, int score) {}
}
