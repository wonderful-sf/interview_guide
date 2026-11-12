package com.scnu.interview_guide.modules.resume.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 简历数据访问
 */
@Mapper
public interface ResumeMapper extends BaseMapper<ResumeEntity> {
}
