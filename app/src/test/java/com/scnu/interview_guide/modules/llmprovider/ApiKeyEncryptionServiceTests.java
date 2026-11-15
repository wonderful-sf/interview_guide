package com.scnu.interview_guide.modules.llmprovider;

import com.scnu.interview_guide.modules.llmprovider.service.ApiKeyEncryptionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.assertj.core.api.Assertions.*;

class ApiKeyEncryptionServiceTests {
    @TempDir Path temp;
    @Test void randomFileKeySurvivesRestartAndNonceDiffersPerSave() {
        String file=temp.resolve("keys/master.key").toString();var first=new ApiKeyEncryptionService("",file);
        var a=first.encrypt("test-key");var b=first.encrypt("test-key");
        assertThat(a.nonce()).isNotEqualTo(b.nonce());assertThat(a.ciphertext()).isNotEqualTo(b.ciphertext());
        assertThat(new ApiKeyEncryptionService("",file).decrypt(a.nonce(),a.ciphertext())).isEqualTo("test-key");
        assertThatThrownBy(() -> new ApiKeyEncryptionService("different-key",file).decrypt(a.nonce(),a.ciphertext())).hasMessageContaining("解密失败");
    }
    @Test void corruptCiphertextCannotBeRead() {var service=new ApiKeyEncryptionService("test-key","unused");var encrypted=service.encrypt("secret");assertThatThrownBy(() -> service.decrypt(encrypted.nonce(),"invalid")).hasMessageContaining("解密失败");}
}
