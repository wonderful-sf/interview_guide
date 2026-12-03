package com.scnu.interview_guide.modules.assistant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("assistant_turns")
public class AssistantTurnEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long sessionId;
    private Integer turnNumber;
    private String question;
    private String answer;
    private String intent;
    private String cardsJson;
}
