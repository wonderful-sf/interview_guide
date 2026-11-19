package com.scnu.interview_guide.modules.auth.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.auth")
public class AuthProperties {
    private boolean sharedWorkspaceEnabled;
    private Admin admin = new Admin();

    @Getter
    @Setter
    public static class Admin {
        private String username = "";
        private String password = "";
    }
}
