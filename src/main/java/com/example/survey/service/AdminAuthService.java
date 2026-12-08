package com.example.survey.service;

import com.example.survey.common.ApiException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 管理员会话服务：账号密码 + 内存会话表。
 *
 * <p>默认账号 admin / 123456，可通过命令行参数或环境变量覆盖。
 * 会话令牌用 SecureRandom 生成，放在 HttpOnly + SameSite=Lax 的 Cookie 里，
 * 8 小时后过期；服务重启会清空所有会话。</p>
 */
public final class AdminAuthService {

    public static final String COOKIE_NAME = "SURVEY_ADMIN";
    private static final Duration SESSION_TTL = Duration.ofHours(8);

    private final String username;
    private final String password;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    public AdminAuthService(String username, String password) {
        this.username = (username == null || username.isBlank()) ? "admin" : username.trim();
        this.password = (password == null || password.isEmpty()) ? "123456" : password;
    }

    public String username() {
        return username;
    }

    public static long sessionTtlSeconds() {
        return SESSION_TTL.toSeconds();
    }

    /** 校验账号密码，成功返回新的会话令牌，失败抛 401。 */
    public String login(String candidateUsername, String candidatePassword) {
        if (!constantTimeEquals(username, candidateUsername) || !constantTimeEquals(password, candidatePassword)) {
            throw ApiException.unauthorized("用户名或密码不正确");
        }
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        sessions.put(token, new Session(username, Instant.now().plus(SESSION_TTL)));
        return token;
    }

    /** 令牌有效则返回用户名。 */
    public Optional<String> authenticate(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        Session session = sessions.get(token);
        if (session == null) {
            return Optional.empty();
        }
        if (session.expiresAt().isBefore(Instant.now())) {
            sessions.remove(token);
            return Optional.empty();
        }
        return Optional.of(session.username());
    }

    public void logout(String token) {
        if (token != null) {
            sessions.remove(token);
        }
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        if (actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    private record Session(String username, Instant expiresAt) {
    }
}
