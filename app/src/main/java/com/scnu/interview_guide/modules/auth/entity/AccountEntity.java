package com.scnu.interview_guide.modules.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import lombok.Data;
import lombok.ToString;

@Data
@TableName("hireu_accounts")
public class AccountEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String username;
    @ToString.Exclude
    private String passwordHash;
    private AccountRole role;
}
