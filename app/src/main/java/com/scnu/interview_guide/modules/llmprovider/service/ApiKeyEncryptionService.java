package com.scnu.interview_guide.modules.llmprovider.service;

import com.scnu.interview_guide.common.exception.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.*;

/** AES-GCM使用随机nonce；本地随机主密钥与数据库分开保存，不使用公开fallback密钥。 */
@Service
public class ApiKeyEncryptionService {
    private final SecretKeySpec key;
    private final SecureRandom random=new SecureRandom();

    public ApiKeyEncryptionService(@Value("${app.ai.config-encryption-key:}") String configured,
            @Value("${app.ai.config-encryption-key-file:app/storage/provider-encryption.key}") String file) {
        try {
            byte[] bytes;
            if(!configured.isBlank()) bytes=MessageDigest.getInstance("SHA-256").digest(configured.getBytes(StandardCharsets.UTF_8));
            else {
                Path path=Path.of(file).toAbsolutePath();
                if(!Files.exists(path)) {
                    Files.createDirectories(path.getParent());
                    byte[] generated=new byte[32];random.nextBytes(generated);
                    try { Files.write(path,generated,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE); }
                    catch(FileAlreadyExistsException concurrent) { /* 另一进程先创建时读取同一主密钥。 */ }
                }
                bytes=Files.readAllBytes(path);
                if(bytes.length!=32) throw new IllegalStateException("invalid key length");
            }
            key=new SecretKeySpec(bytes,"AES");
        } catch(Exception error) { throw new BusinessException(ErrorCode.PROVIDER_CONFIG_READ_FAILED,"无法读取模型配置加密主密钥"); }
    }

    /** 每次写入生成不同nonce，数据库不保存API Key明文。 */
    public EncryptedValue encrypt(String value) {
        try {
            byte[] nonce=new byte[12];random.nextBytes(nonce);
            var cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,nonce));
            return new EncryptedValue(Base64.getEncoder().encodeToString(nonce),Base64.getEncoder().encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8))));
        } catch(Exception error) { throw new BusinessException(ErrorCode.PROVIDER_CONFIG_WRITE_FAILED,"模型密钥加密失败"); }
    }

    /** 解密错误只返回配置提示，禁止输出密文、明文或底层异常消息。 */
    public String decrypt(String nonce,String ciphertext) {
        try {
            var cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,Base64.getDecoder().decode(nonce)));
            return new String(cipher.doFinal(Base64.getDecoder().decode(ciphertext)),StandardCharsets.UTF_8);
        } catch(Exception error) { throw new BusinessException(ErrorCode.PROVIDER_CONFIG_READ_FAILED,"模型密钥解密失败，请检查加密主密钥"); }
    }
    public record EncryptedValue(String nonce,String ciphertext) {}
}
