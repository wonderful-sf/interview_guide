package com.scnu.interview_guide.modules.hireujob.dto;

import com.scnu.interview_guide.modules.hireujob.enums.EducationLevel;
import com.scnu.interview_guide.modules.hireujob.enums.EmploymentType;
import com.scnu.interview_guide.modules.hireujob.enums.ExperienceLevel;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

public record JobRequest(
        @NotBlank(message = "请输入岗位名称") @Size(max = 120) String title,
        @NotNull(message = "请选择用工类型") EmploymentType employmentType,
        @NotBlank(message = "请输入工作城市") @Size(max = 120) String city,
        @NotNull(message = "请选择薪资方式") Boolean salaryNegotiable,
        @DecimalMin(value = "0.01", message = "月薪下限必须大于 0") @Digits(integer = 10, fraction = 2) BigDecimal salaryMin,
        @DecimalMin(value = "0.01", message = "月薪上限必须大于 0") @Digits(integer = 10, fraction = 2) BigDecimal salaryMax,
        @NotNull(message = "请选择经验要求") ExperienceLevel experienceLevel,
        @NotNull(message = "请选择学历要求") EducationLevel educationLevel,
        @NotNull(message = "技术标签不能为空") @Size(max = 20, message = "技术标签最多 20 个")
        List<@NotBlank(message = "技术标签不能为空") @Size(max = 40, message = "单个技术标签最多 40 个字符") String> skillTags,
        @NotBlank(message = "请输入岗位描述") @Size(max = 20000) String description) {
}
