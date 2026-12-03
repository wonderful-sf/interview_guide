package com.scnu.interview_guide.modules.assistant.service;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.modules.assistant.dto.AssistantMockInterviewRequest;
import com.scnu.interview_guide.modules.assistant.dto.AssistantMockInterviewResult;
import com.scnu.interview_guide.modules.assistant.dto.CandidateProfileContext;
import com.scnu.interview_guide.modules.assistant.dto.CandidateProfileContext.OnlineResume;
import com.scnu.interview_guide.modules.assistant.dto.CandidateProfileContext.PresetSkill;
import com.scnu.interview_guide.modules.hireujob.dto.JobView;
import com.scnu.interview_guide.modules.hireujob.service.HireUJobService;
import com.scnu.interview_guide.modules.hireuresume.service.OnlineResumeService;
import com.scnu.interview_guide.modules.interview.dto.CreateInterviewRequest;
import com.scnu.interview_guide.modules.interview.entity.InterviewSessionEntity;
import com.scnu.interview_guide.modules.interview.service.InterviewPersistenceService;
import com.scnu.interview_guide.modules.interview.service.InterviewSessionService;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService.CategoryDTO;
import com.scnu.interview_guide.modules.interview.skill.InterviewSkillService.SkillDTO;
import com.scnu.interview_guide.modules.knowledgebase.dto.KnowledgeBaseListItemDTO;
import com.scnu.interview_guide.modules.knowledgebase.service.KnowledgeBaseListService;
import com.scnu.interview_guide.modules.resume.dto.ResumeFileDTO;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import com.scnu.interview_guide.modules.resume.service.ResumePersistenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.databind.ObjectMapper;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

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

    /** 在事务外准备方向和简历，复用文字面试创建与请求幂等。 */
    public AssistantMockInterviewResult createMockInterview(AssistantMockInterviewRequest request) {
        Long accountId = request.accountId();
        OnlineResume onlineResume = resumeContext(accountId);
        var prior = interviewPersistence.findByRequestId(request.requestId());
        if (prior.isPresent()) return interviewResult(accountId, prior.get());

        JobView job = request.targetJobId() == null ? null : jobs.getPublished(request.targetJobId());
        String jdText = job == null ? (request.jdText() == null ? "" : request.jdText().strip()) : jobJd(job);
        String roleText = job == null ? jdText : job.title() + "\n" + job.description();
        List<String> tags = job == null ? List.of() : job.skillTags();
        // 岗位模板的字段名和固定元数据不能把过短的职责描述凑够字数。
        String jdContent = roleText + String.join("", tags);
        boolean custom = jdContent.strip().length() >= MIN_JD_LENGTH;
        List<CategoryDTO> categories = custom ? skills.parseJd(jdText) : null;
        String skillId = custom ? CUSTOM_SKILL_ID : presetSkill(request.skillId(), roleText, tags);

        ResumeEntity uploaded = request.useResume() ? resumes.findLatestFile(accountId).orElse(null) : null;
        Long resumeId = uploaded == null ? null : uploaded.getId();
        String resumeText = request.useResume() && resumeId == null && onlineResume != null
                ? json.writerWithDefaultPrettyPrinter().writeValueAsString(onlineResume) : null;
        var createRequest = new CreateInterviewRequest(resumeText, request.questionCount(), resumeId, resumeId != null,
                skillId, request.difficulty(), categories, jdText, request.requestId(), true);
        var session = interviews.createSession(accountId, createRequest);
        return interviewResult(accountId, interviewPersistence.require(session.sessionId()));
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
        String description = skill.description().toLowerCase(Locale.ROOT);
        long technologies = tags.stream().map(tag -> tag.toLowerCase(Locale.ROOT))
                .filter(description::contains).count();
        return (int) (terms * 3 + technologies);
    }

    /** 用持久化数据返回实际出题结果；重试同一请求键只可读取本账号会话。 */
    private AssistantMockInterviewResult interviewResult(Long accountId, InterviewSessionEntity session) {
        if (!Objects.equals(session.getAccountId(), accountId)) {
            throw new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
        }
        String skillName = CUSTOM_SKILL_ID.equals(session.getSkillId())
                ? CUSTOM_SKILL_NAME : skills.getSkill(session.getSkillId()).name();
        String resumeLabel = session.getResumeId() != null
                ? resumes.requireOwned(accountId, session.getResumeId()).getOriginalFilename()
                : StringUtils.hasText(session.getResumeText()) ? "在线简历" : null;
        return new AssistantMockInterviewResult(session.getSessionId(), skillName, session.getDifficulty(),
                session.getTotalQuestions(), resumeLabel);
    }

    private record SkillMatch(SkillDTO skill, int score) {}
}
