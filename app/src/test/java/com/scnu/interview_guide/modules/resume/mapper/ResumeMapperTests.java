package com.scnu.interview_guide.modules.resume.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.scnu.interview_guide.infrastructure.file.FileHashService;
import com.scnu.interview_guide.modules.resume.entity.ResumeEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = ResumeMapperTests.TestConfig.class)
@Transactional
class ResumeMapperTests {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ResumeMapper mapper;

    @Autowired
    private FileHashService fileHashService;

    @Test
    @DisplayName("简历元数据可按账号和哈希查询，数据库拒绝同账号重复文件")
    void saveAndFindByFileHash() {
        // 仅在事务内的临时表写入测试数据，不操作实际简历记录。
        jdbcTemplate.execute("""
                CREATE TEMP TABLE resumes
                (LIKE public.resumes INCLUDING ALL) ON COMMIT DROP
                """);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT pg_my_temp_schema() = (
                    SELECT relnamespace FROM pg_class WHERE oid = 'resumes'::regclass
                )
                """, Boolean.class)).isTrue();

        byte[] content = "abc".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile original = new MockMultipartFile("file", "resume.txt", "text/plain", content);
        MockMultipartFile renamed = new MockMultipartFile("file", "renamed.txt", "text/plain", content);
        String hash = fileHashService.calculateHash(original);
        assertThat(hash).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");

        LocalDateTime now = LocalDateTime.now().withNano(0);
        ResumeEntity entity = new ResumeEntity();
        entity.setAccountId(12L);
        entity.setFileHash(hash);
        entity.setOriginalFilename(original.getOriginalFilename());
        entity.setFileSize(original.getSize());
        entity.setContentType("text/plain");
        entity.setStorageKey("test/resume.txt");
        entity.setStorageUrl("test/resume.txt");
        entity.setResumeText("测试简历正文");
        entity.setUploadedAt(now);
        entity.setLastAccessedAt(now);
        entity.setAccessCount(1);
        entity.setAnalyzeStatusEnum(com.scnu.interview_guide.common.model.AsyncTaskStatus.PENDING);
        assertThat(mapper.insert(entity)).isEqualTo(1);
        assertThat(entity.getId()).isPositive();

        ResumeEntity stored = mapper.selectOne(new LambdaQueryWrapper<ResumeEntity>()
                .eq(ResumeEntity::getAccountId, 12L)
                .eq(ResumeEntity::getFileHash, fileHashService.calculateHash(renamed)));
        assertThat(stored).usingRecursiveComparison().isEqualTo(entity);
        assertThat(mapper.selectOne(new LambdaQueryWrapper<ResumeEntity>()
                .eq(ResumeEntity::getFileHash, "0".repeat(64)))).isNull();

        ResumeEntity duplicate = new ResumeEntity();
        duplicate.setAccountId(12L);
        duplicate.setFileHash(hash);
        duplicate.setOriginalFilename(renamed.getOriginalFilename());
        duplicate.setUploadedAt(now);
        assertThatThrownBy(() -> mapper.insert(duplicate)).isInstanceOf(DuplicateKeyException.class);
    }

    @TestComponent
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @MapperScan(basePackageClasses = ResumeMapper.class)
    @Import(FileHashService.class)
    static class TestConfig {
    }
}
