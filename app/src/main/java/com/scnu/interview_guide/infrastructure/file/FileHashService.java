package com.scnu.interview_guide.infrastructure.file;

import com.scnu.interview_guide.common.exception.BusinessException;
import com.scnu.interview_guide.common.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 文件哈希服务，用于文件去重
 */
@Slf4j
@Service
public class FileHashService {

    /**
     * 计算文件的 SHA-256 哈希值
     *
     * @param file 上传的文件
     * @return 十六进制哈希字符串
     */
    public String calculateHash(MultipartFile file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(file.getBytes());
            return HexFormat.of().formatHex(hashBytes);
        } catch (IOException | NoSuchAlgorithmException e) {
            log.error("计算文件哈希失败", e);
            throw new BusinessException(
                    ErrorCode.INTERNAL_ERROR,
                    "计算文件哈希失败"
            );
        }
    }
}