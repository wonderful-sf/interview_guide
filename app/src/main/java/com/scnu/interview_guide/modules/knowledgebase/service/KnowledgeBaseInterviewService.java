package com.scnu.interview_guide.modules.knowledgebase.service;

import com.scnu.interview_guide.common.exception.*;
import com.scnu.interview_guide.modules.interview.dto.*;
import com.scnu.interview_guide.modules.interview.service.InterviewSessionService;
import com.scnu.interview_guide.modules.knowledgebase.dto.KnowledgeBaseInterviewDTO.*;
import com.scnu.interview_guide.modules.knowledgebase.dto.QuestionBankDTO.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.IntStream;

/** 从已启用题库严格抽题，不重新调用模型；容量查询与创建复用同一候选规则。 */
@Service
@RequiredArgsConstructor
public class KnowledgeBaseInterviewService {
    private final KnowledgeBaseQuestionService bank;
    private final InterviewSessionService sessions;

    private record Source(QuestionDTO question, List<FollowUp> followUps) {}

    /** 给出当前难度的方向数量，以及指定方向下每种追问数的严格容量。 */
    public Capacity getCapacity(Long id,String category,String difficulty,int mainCount) {
        validateCounts(mainCount,0);
        String normalizedCategory=KnowledgeBaseQuestionService.text(category);
        String normalizedDifficulty=KnowledgeBaseQuestionService.difficulty(difficulty);
        var all=sources(id,normalizedDifficulty);
        var scoped=scope(all,normalizedCategory);
        Map<String,Integer> counts=new HashMap<>();
        all.forEach(source -> counts.merge(source.question().category(),1,Integer::sum));
        var categories=counts.entrySet().stream().map(e -> new CategoryOption(e.getKey(),e.getValue()))
                .sorted(Comparator.comparingInt(CategoryOption::availableQuestionCount).reversed()
                        .thenComparing(CategoryOption::category)).toList();
        var options=IntStream.rangeClosed(0,5).mapToObj(count -> {
            int available=(int)scoped.stream().filter(source -> source.followUps().size()>=count).count();
            return new FollowUpOption(count,available,available>=mainCount);
        }).toList();
        return new Capacity(id,normalizedCategory,normalizedDifficulty,mainCount,categories,options);
    }

    /** 创建时重新检查容量，随机主问题及其追问，并保存独立题目快照。 */
    public InterviewSessionDTO createSession(CreateRequest request, Long accountId) {
        validateCounts(request.mainQuestionCount(),request.followUpCount());
        String category=KnowledgeBaseQuestionService.text(request.category());
        String difficulty=KnowledgeBaseQuestionService.difficulty(request.difficulty());
        var candidates=scope(sources(request.knowledgeBaseId(),difficulty),category).stream()
                .filter(source -> source.followUps().size()>=request.followUpCount()).toList();
        if(candidates.size()<request.mainQuestionCount()) {
            throw new BusinessException(ErrorCode.INTERVIEW_QUESTION_INSUFFICIENT,
                    "需要 "+request.mainQuestionCount()+" 道主问题，但只有 "+candidates.size()+" 道同时满足：方向="
                            +(category==null ? "全部方向" : category)+"、难度="+difficulty+"、每题至少 "+request.followUpCount()+" 个追问");
        }
        var selected=new ArrayList<>(candidates);
        Collections.shuffle(selected);
        var questions=buildQuestions(selected.subList(0,request.mainQuestionCount()),request.followUpCount());
        return sessions.createSessionFromQuestions(questions,"knowledge-base",difficulty,
                request.knowledgeBaseId(),category,accountId);
    }

    /** 同一条数据库查询读取已启用题目，空白追问不计入可用数量。 */
    private List<Source> sources(Long id,String difficulty) {
        return bank.listQuestions(id,QuestionStatus.ACTIVE,null,difficulty,null).stream()
                .map(q -> new Source(q,q.followUps().stream().filter(f -> f!=null
                        && KnowledgeBaseQuestionService.text(f.question())!=null).toList())).toList();
    }

    /** 空方向表示全部方向，非空时精确匹配。 */
    private List<Source> scope(List<Source> sources,String category) {
        return sources.stream().filter(source -> category==null || category.equals(source.question().category())).toList();
    }

    /** 主问题紧接自己的追问，题号连续，parentQuestionIndex引用主问题实际题号。 */
    private List<InterviewQuestionDTO> buildQuestions(List<Source> sources,int followCount) {
        var result=new ArrayList<InterviewQuestionDTO>();
        for(var source:sources) {
            var q=source.question();
            int parent=result.size();
            String type=KnowledgeBaseQuestionService.text(q.type())==null ? "KNOWLEDGE_BASE" : q.type();
            result.add(InterviewQuestionDTO.fromQuestionBank(parent,q.question(),type,q.category(),q.topicSummary(),
                    q.referenceAnswer(),q.keyPoints(),q.scoringRubric(),q.sourceContext()));
            var followUps=new ArrayList<>(source.followUps());
            if(followCount<followUps.size()) Collections.shuffle(followUps);
            for(var follow:followUps.subList(0,followCount)) {
                result.add(new InterviewQuestionDTO(result.size(),follow.question().trim(),type,q.category(),q.topicSummary(),
                        null,null,null,true,parent,follow.referenceAnswer(),follow.keyPoints()==null ? List.of() : follow.keyPoints(),
                        follow.scoringRubric(),q.sourceContext()));
            }
        }
        return result;
    }

    /** 两个入口和直接服务调用使用相同的数量上限。 */
    private void validateCounts(int mainCount,int followCount) {
        if(mainCount<1 || mainCount>20 || followCount<0 || followCount>5)
            throw new BusinessException(ErrorCode.BAD_REQUEST,"主问题数量为1～20，每题追问为0～5");
    }
}
