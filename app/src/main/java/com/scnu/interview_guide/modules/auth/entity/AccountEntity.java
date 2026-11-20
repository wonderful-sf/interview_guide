package com.scnu.interview_guide.modules.auth.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import lombok.Data;
import lombok.ToString;

import java.time.LocalDateTime;

@Data
@TableName("hireu_accounts")
public class AccountEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String username;
    @ToString.Exclude
    private String passwordHash;
    private AccountRole role;
    private String nickname;
    // 个人资料接口显式维护这三个字段，其他账号更新不应覆盖它们。
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String phone;
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String wechat;
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String greetingMessage;
    private String avatarKey;
    private String avatarContentType;
    private Long avatarVersion;
    private boolean enabled;
    private Long sessionVersion;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
