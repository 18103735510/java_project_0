package com.example.survey.api;

import com.example.survey.ai.DeepSeekClient;
import com.example.survey.common.ApiException;
import com.example.survey.transport.HttpResult;
import com.example.survey.transport.Request;
import com.example.survey.transport.Router;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 接口：把题目（或用户的追问）转成提示词交给 DeepSeek，返回一段纯文本。
 *
 * <p>两条路径：{@code mode=explain} 给填写提示，{@code mode=reply} 回应用户写下的想法。
 * 密钥只在服务端使用，前端永远拿不到。</p>
 */
public final class AiController {

    private static final String EXPLAIN_SYSTEM = """
            你是问卷填写助手。看图说话的口气，像坐在旁边的人小声提示。
            只输出一句中文，不超过 40 个字，不要重复题目原文，不要分点，不要引号。""";

    private static final String REPLY_SYSTEM = """
            你是问卷填写助手，正在和填写者对话。
            用中文口语回应，一次一到两句，不超过 50 个字；不要复述题目，不要说教，不要分点。""";

    private final DeepSeekClient client;

    public AiController(DeepSeekClient client) {
        this.client = client;
    }

    public void register(Router router) {
        router.post("/api/ai/chat", this::chat);
        router.get("/api/ai/status", request -> HttpResult.data(Map.of(
                "enabled", client.enabled(),
                "model", client.model())));
    }

    private HttpResult chat(Request request) {
        Map<String, Object> body = request.jsonObject();
        String mode = text(body.get("mode"), "explain");
        String title = text(body.get("title"), "");
        String type = text(body.get("type"), "");
        String message = text(body.get("message"), "");
        List<String> options = strings(body.get("options"));

        if (title.isBlank() && message.isBlank()) {
            throw ApiException.badRequest("题目和消息至少要有一样");
        }
        if (!client.enabled()) {
            throw ApiException.of(503, "AI 未配置：启动服务时设置环境变量 SURVEY_AI_KEY");
        }

        String description = describe(title, type, options);
        boolean explain = !"reply".equalsIgnoreCase(mode);
        String system = explain ? EXPLAIN_SYSTEM : REPLY_SYSTEM;
        String user = explain
                ? description
                : description + "\n填写者刚才写的是：" + message;

        String answer;
        try {
            answer = client.chat(system, user, explain ? 120 : 160);
        } catch (IllegalStateException e) {
            throw ApiException.of(503, e.getMessage());
        } catch (Exception e) {
            throw ApiException.of(502, "AI 服务调用失败：" + e.getMessage());
        }
        if (answer.isBlank()) {
            throw ApiException.of(502, "AI 服务未返回内容");
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("text", answer);
        data.put("model", client.model());
        return HttpResult.data(data);
    }

    private static String describe(String title, String type, List<String> options) {
        StringBuilder sb = new StringBuilder();
        sb.append("题型：").append(typeLabel(type)).append('\n');
        sb.append("题目：").append(title);
        if (!options.isEmpty()) {
            sb.append('\n').append("选项：");
            List<String> labels = new ArrayList<>();
            for (int i = 0; i < options.size(); i++) {
                labels.add(String.valueOf(i + 1) + '.' + options.get(i));
            }
            sb.append(String.join("  ", labels));
        }
        return sb.toString();
    }

    private static String typeLabel(String type) {
        if (type == null) {
            return "未知";
        }
        return switch (type.toLowerCase(java.util.Locale.ROOT)) {
            case "scale" -> "打分题";
            case "single" -> "单选题";
            case "multi" -> "多选题";
            case "text" -> "填空题";
            default -> "未知";
        };
    }

    private static String text(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String result = String.valueOf(value).trim();
        return result.isEmpty() ? fallback : result;
    }

    private static List<String> strings(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item != null) {
                    String text = String.valueOf(item).trim();
                    if (!text.isEmpty()) {
                        result.add(text);
                    }
                }
            }
        }
        return result;
    }
}
