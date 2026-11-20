package com.scnu.interview_guide.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scnu.interview_guide.modules.auth.enums.AccountRole;
import com.scnu.interview_guide.modules.auth.dto.AuthCredentials;
import com.scnu.interview_guide.modules.auth.service.AccountService;

import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/** 旧业务 HTTP 集成测试通过真实会话与 CSRF 校验，不为测试关闭生产过滤器。 */
public final class AuthenticatedHttp {
    private final HttpClient client = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
    private final IntSupplier port;
    private final Supplier<AccountService> accounts;
    private final AccountRole role;
    private String csrf;
    private long accountId;

    public AuthenticatedHttp(IntSupplier port, Supplier<AccountService> accounts) {
        this(port, accounts, AccountRole.CANDIDATE);
    }

    public AuthenticatedHttp(IntSupplier port, Supplier<AccountService> accounts, AccountRole role) {
        this.port = port;
        this.accounts = accounts;
        this.role = role;
    }

    public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws IOException, InterruptedException {
        var token = token();
        var authenticated = HttpRequest.newBuilder(request, (name, value) -> true)
                .header("X-CSRF-TOKEN", token).build();
        return client.send(authenticated, handler);
    }

    public long accountId() throws IOException, InterruptedException {
        token();
        return accountId;
    }

    private synchronized String token() throws IOException, InterruptedException {
        if (csrf != null) return csrf;
        var credentials = new AuthCredentials("test_" + UUID.randomUUID().toString().substring(0, 16).replace('-', '_'),
                UUID.randomUUID().toString(), role);
        if (role == AccountRole.ADMIN) {
            accounts.get().bootstrapAdmin(credentials.username(), credentials.password());
        } else {
            accounts.get().register(credentials);
        }
        String base = "http://127.0.0.1:" + port.getAsInt() + "/api/auth/";
        var json = new ObjectMapper();
        var session = client.send(HttpRequest.newBuilder(URI.create(base + "session")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        var login = client.send(HttpRequest.newBuilder(URI.create(base + "login"))
                        .header("Content-Type", "application/json")
                        .header("X-CSRF-TOKEN", json.readTree(session.body()).path("data").path("csrfToken").asText())
                        .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(credentials))).build(),
                HttpResponse.BodyHandlers.ofString());
        var data = json.readTree(login.body()).path("data");
        if (!data.path("account").path("role").asText().equals(role.name())) {
            throw new AssertionError("业务测试未登录到隔离工作台，HTTP " + login.statusCode());
        }
        accountId = data.path("account").path("id").asLong();
        csrf = data.path("csrfToken").asText();
        return csrf;
    }
}
