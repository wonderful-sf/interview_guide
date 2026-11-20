package com.scnu.interview_guide.modules.hireucommunication.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("hireu_shared_resume_files")
public class HireUSharedResumeFileEntity {
    @TableId(type = IdType.INPUT)
    private Long conversationId;
    private String filename;
    private byte[] contents;
}
