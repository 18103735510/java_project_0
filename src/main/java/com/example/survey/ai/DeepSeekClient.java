package com.example.survey.ai;

import com.example.survey.common.Json;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * DeepSeek 聊天客户端：只用 JDK 自带 HttpClient，不引第三方 SDK。
 *
 * <p>密钥只从环境变量读取（SURVEY_AI_KEY，其次 DEEPSEEK_API_KEY），不落盘、不打印。
 * 模型名可用 SURVEY_AI_MODEL 覆盖，接口地址可用 SURVEY_AI_BASE 覆盖。</p>
 */
public final class DeepSeekClient {

    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final HttpClient http;

    private DeepSeekClient(String apiKey, String baseUrl, String model) {
        this.apiKey = apiKey;
        this.baseUrl = baseUrl;
        this.model = model;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public static DeepSeekClient fromEnv() {
        String key = firstNonBlank(System.getenv("SURVEY_AI_KEY"), System.getenv("DEEPSEEK_API_KEY"));
        String base = firstNonBlank(System.getenv("SURVEY_AI_BASE"), "https://api.deepseek.com");
        String model = firstNonBlank(System.getenv("SURVEY_AI_MODEL"), "deepseek-chat");
        return new DeepSeekClient(key, trimTrailingSlash(base), model);
    }

    public boolean enabled() {
        return !apiKey.isBlank();
    }

    public String model() {
        return model;
    }

    /**
     * 发一条对话，返回助手回复的纯文本。
     *
     * @throws IllegalStateException 未配置密钥
     */
    public String chat(String systemPrompt, String userPrompt, int maxTokens) throws Exception {
        if (!enabled()) {
            throw new IllegalStateException("未配置 AI 密钥（环境变量 SURVEY_AI_KEY）");
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("stream", false);
        body.put("temperature", 0.7);
        body.put("max_tokens", maxTokens);

        List<Object> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", systemPrompt));
        messages.add(Map.of("role", "user", "content", userPrompt));
        body.put("messages", messages);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/chat/completions"))
                .timeout(Duration.ofSeconds(40))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(Json.stringify(body), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) {
            throw new IllegalStateException("AI 服务返回 HTTP " + response.statusCode());
        }

        Object parsed = Json.parse(response.body());
        Map<String, Object> root = Json.asObject(parsed);
        Object choicesValue = root.get("choices");
        if (!(choicesValue instanceof List<?> choices) || choices.isEmpty()) {
            throw new IllegalStateException("AI 服务未返回内容");
        }
        Map<String, Object> first = Json.asObject(choices.get(0));
        Map<String, Object> message = Json.asObject(first.get("message"));
        Object content = message.get("content");
        return content == null ? "" : String.valueOf(content).trim();
    }

    private static String trimTrailingSlash(String value) {
        String result = value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }
}
