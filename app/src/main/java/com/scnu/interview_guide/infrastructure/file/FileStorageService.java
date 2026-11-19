package com.scnu.interview_guide.infrastructure.file;

import com.scnu.interview_guide.common.config.StorageConfigProperties;
import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import com.scnu.interview_guide.common.log.ErrorLogSanitizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.sourceforge.pinyin4j.PinyinHelper;
import net.sourceforge.pinyin4j.format.HanyuPinyinCaseType;
import net.sourceforge.pinyin4j.format.HanyuPinyinOutputFormat;
import net.sourceforge.pinyin4j.format.HanyuPinyinToneType;
import net.sourceforge.pinyin4j.format.exception.BadHanyuPinyinOutputFormatCombination;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * 文件存储服务
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FileStorageService {

    private static final DateTimeFormatter DATE_PATH_FORMAT = DateTimeFormatter.ofPattern("yyyy/MM/dd");

    private final S3Client s3Client;
    private final StorageConfigProperties storageConfig;

    /**
     * 上传简历文件，返回文件存储键
     */
    public String uploadResume(MultipartFile file) {
        return uploadFile(file, "resumes");
    }

    /** 上传知识库原文件，使用独立目录。 */
    public String uploadKnowledgeBase(MultipartFile file) {
        return uploadFile(file, "knowledgebase");
    }

    /** 上传账号头像，使用私有对象键由个人资料接口读取。 */
    public String uploadAvatar(MultipartFile file, String contentType) {
        return uploadFile(file, "avatars", contentType);
    }

    /** 删除旧头像或头像更新失败时的新对象。 */
    public void deleteAvatar(String fileKey) {
        deleteFile(fileKey);
    }

    /** 删除知识库原文件，也用于数据库保存失败后的补偿。 */
    public void deleteKnowledgeBase(String fileKey) {
        deleteFile(fileKey);
    }

    /** 根据数据库中的存储键下载原文件，不依赖公开访问 URL。 */
    public byte[] downloadFile(String fileKey) {
        if (fileKey == null || fileKey.isBlank()) {
            throw new BusinessException(ErrorCode.STORAGE_DOWNLOAD_FAILED, "文件存储信息不存在");
        }
        try {
            var request = GetObjectRequest.builder().bucket(storageConfig.getBucket()).key(fileKey).build();
            return s3Client.getObject(request, ResponseTransformer.toBytes()).asByteArray();
        } catch (S3Exception | SdkClientException e) {
            log.error("下载对象存储文件失败", ErrorLogSanitizer.forLogging(e));
            throw new BusinessException(ErrorCode.STORAGE_DOWNLOAD_FAILED, "文件下载失败");
        }
    }

    /**
     * 根据文件键拼接访问地址，存储桶需允许对应的读取访问
     */
    public String getFileUrl(String fileKey) {
        return String.format("%s/%s/%s", storageConfig.getEndpoint(), storageConfig.getBucket(), fileKey);
    }

    /**
     * 删除简历文件，供简历删除和上传失败后的补偿清理使用
     */
    public void deleteResume(String fileKey) {
        deleteFile(fileKey);
    }

    /**
     * 删除指定文件；空键跳过，文件不存在时允许重复删除
     */
    private void deleteFile(String fileKey) {
        if (fileKey == null || fileKey.isEmpty()) {
            return;
        }
        try {
            DeleteObjectRequest request = DeleteObjectRequest.builder()
                    .bucket(storageConfig.getBucket())
                    .key(fileKey)
                    .build();
            s3Client.deleteObject(request);
        } catch (S3Exception | SdkClientException e) {
            log.error("删除对象存储文件失败", ErrorLogSanitizer.forLogging(e));
            throw new BusinessException(ErrorCode.STORAGE_DELETE_FAILED, "文件删除失败");
        }
    }

    /**
     * 将文件流上传到配置的存储桶
     */
    private String uploadFile(MultipartFile file, String prefix) {
        return uploadFile(file, prefix, file.getContentType());
    }

    private String uploadFile(MultipartFile file, String prefix, String contentType) {
        String fileKey = generateFileKey(file.getOriginalFilename(), prefix);
        try (InputStream inputStream = file.getInputStream()) {
            PutObjectRequest request = PutObjectRequest.builder()
                    .bucket(storageConfig.getBucket())
                    .key(fileKey)
                    .contentType(contentType)
                    .contentLength(file.getSize())
                    .build();
            s3Client.putObject(request, RequestBody.fromInputStream(inputStream, file.getSize()));
            return fileKey;
        } catch (IOException e) {
            log.error("读取上传文件失败", ErrorLogSanitizer.forLogging(e));
            throw new BusinessException(ErrorCode.STORAGE_UPLOAD_FAILED, "文件读取失败");
        } catch (S3Exception | SdkClientException e) {
            log.error("上传文件到对象存储失败", ErrorLogSanitizer.forLogging(e));
            throw new BusinessException(ErrorCode.STORAGE_UPLOAD_FAILED, "文件存储失败");
        }
    }

    /**
     * 按目录、日期、随机标识和安全文件名生成文件键
     */
    private String generateFileKey(String originalFilename, String prefix) {
        String datePath = LocalDateTime.now().format(DATE_PATH_FORMAT);
        String uuid = UUID.randomUUID().toString().substring(0, 8);
        return String.format("%s/%s/%s_%s", prefix, datePath, uuid, sanitizeFilename(originalFilename));
    }

    /**
     * 将中文文件名转为大驼峰拼音，其他不安全字符替换为下划线
     */
    private String sanitizeFilename(String filename) {
        if (filename == null || filename.isEmpty()) {
            return "unknown";
        }
        HanyuPinyinOutputFormat format = new HanyuPinyinOutputFormat();
        format.setCaseType(HanyuPinyinCaseType.LOWERCASE);
        format.setToneType(HanyuPinyinToneType.WITHOUT_TONE);

        StringBuilder result = new StringBuilder();
        for (char ch : filename.toCharArray()) {
            try {
                String[] pinyins = PinyinHelper.toHanyuPinyinStringArray(ch, format);
                if (pinyins != null && pinyins.length > 0) {
                    String pinyin = pinyins[0];
                    result.append(Character.toUpperCase(pinyin.charAt(0))).append(pinyin.substring(1));
                } else {
                    result.append(sanitizeChar(ch));
                }
            } catch (BadHanyuPinyinOutputFormatCombination e) {
                result.append(sanitizeChar(ch));
            }
        }
        return result.toString();
    }

    /**
     * 保留字母、数字、点号、下划线和连字符
     */
    private char sanitizeChar(char ch) {
        if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')
                || ch == '.' || ch == '_' || ch == '-') {
            return ch;
        }
        return '_';
    }
}
