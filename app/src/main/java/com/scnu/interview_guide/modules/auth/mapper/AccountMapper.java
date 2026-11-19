package com.scnu.interview_guide.modules.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.scnu.interview_guide.modules.auth.entity.AccountEntity;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AccountMapper extends BaseMapper<AccountEntity> {}
