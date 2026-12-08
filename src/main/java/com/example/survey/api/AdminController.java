package com.example.survey.api;

import com.example.survey.common.ApiException;
import com.example.survey.common.Json;
import com.example.survey.domain.Questionnaire;
import com.example.survey.output.ReportFormat;
import com.example.survey.output.ReportFormatter;
import com.example.survey.service.AdminAuthService;
import com.example.survey.service.QuestionnaireService;
import com.example.survey.service.StatisticsService;
import com.example.survey.statistics.StatisticsReport;
import com.example.survey.transport.HttpResult;
import com.example.survey.transport.Request;
import com.example.survey.transport.Router;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 管理后台接口：登录 / 注销 / 会话，以及问卷的增改、发布、结束和统计查看。
 * 问卷管理及统计接口先过 AdminGuard；登录、会话查询和幂等注销允许匿名调用。
 */
public final class AdminController {

    private final QuestionnaireService questionnaireService;
    private final StatisticsService statisticsService;
    private final AdminAuthService authService;
    private final AdminGuard guard;

    public AdminController(QuestionnaireService questionnaireService,
                           StatisticsService statisticsService,
                           AdminAuthService authService) {
        this.questionnaireService = questionnaireService;
        this.statisticsService = statisticsService;
        this.authService = authService;
        this.guard = new AdminGuard(authService);
    }

    public void register(Router router) {
        router.post("/api/admin/login", this::login);
        router.post("/api/admin/logout", this::logout);
        router.get("/api/admin/session", this::session);

        router.get("/api/admin/questionnaires", this::list);
        router.get("/api/admin/questionnaires/{id}", this::detail);
        router.post("/api/admin/questionnaires", this::create);
        router.put("/api/admin/questionnaires/{id}", this::update);
        router.post("/api/admin/questionnaires/{id}/publish", this::publish);
        router.post("/api/admin/questionnaires/{id}/close", this::close);
        router.get("/api/admin/questionnaires/{id}/statistics", this::statistics);
    }

    /* ------------------------------------------------------------------ 会话 */

    private HttpResult login(Request request) {
        Map<String, Object> body = request.jsonObject();
        String username = Json.str(body.get("username")).trim();
        String password = Json.str(body.get("password"));

        String token = authService.login(username, password);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("username", username);
        data.put("expiresIn", AdminAuthService.sessionTtlSeconds());
        return HttpResult.data(data)
                .withHeader("Set-Cookie", cookie(token, AdminAuthService.sessionTtlSeconds()));
    }

    private HttpResult logout(Request request) {
        authService.logout(request.cookie(AdminAuthService.COOKIE_NAME));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("message", "已退出登录");
        return HttpResult.data(data).withHeader("Set-Cookie", cookie("", 0));
    }

    /** 不抛 401：未登录也返回 200，方便前端判断后渲染登录框。 */
    private HttpResult session(Request request) {
        Optional<String> user = authService.authenticate(request.cookie(AdminAuthService.COOKIE_NAME));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("authenticated", user.isPresent());
        data.put("username", user.orElse(""));
        data.put("expiresIn", AdminAuthService.sessionTtlSeconds());
        return HttpResult.data(data);
    }

    /* ------------------------------------------------------------------ 问卷管理 */

    private HttpResult list(Request request) {
        guard.require(request);
        return HttpResult.data(QuestionnaireDto.summaries(questionnaireService.list()));
    }

    private HttpResult detail(Request request) {
        guard.require(request);
        return HttpResult.data(QuestionnaireDto.detail(questionnaireService.get(request.pathParamLong("id"))));
    }

    private HttpResult create(Request request) {
        guard.require(request);
        Map<String, Object> body = request.jsonObject();
        Questionnaire created = questionnaireService.create(
                Json.str(body.get("title")),
                QuestionnaireDto.parseQuestions(Json.asArrayOrEmpty(body.get("questions"))));
        return HttpResult.created(QuestionnaireDto.detail(created));
    }

    private HttpResult update(Request request) {
        guard.require(request);
        long id = request.pathParamLong("id");
        Map<String, Object> body = request.jsonObject();
        Questionnaire updated = questionnaireService.update(
                id,
                Json.str(body.get("title")),
                QuestionnaireDto.parseQuestions(Json.asArrayOrEmpty(body.get("questions"))));
        return HttpResult.data(QuestionnaireDto.detail(updated));
    }

    private HttpResult publish(Request request) {
        guard.require(request);
        return HttpResult.data(QuestionnaireDto.detail(questionnaireService.publish(request.pathParamLong("id"))));
    }

    private HttpResult close(Request request) {
        guard.require(request);
        return HttpResult.data(QuestionnaireDto.detail(questionnaireService.close(request.pathParamLong("id"))));
    }

    private HttpResult statistics(Request request) {
        guard.require(request);
        long id = request.pathParamLong("id");
        StatisticsReport report = statisticsService.buildReport(id);

        ReportFormat format;
        try {
            format = ReportFormat.parse(request.query("format", "json"));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest(e.getMessage());
        }
        ReportFormatter formatter = format.formatter();
        return HttpResult.raw(formatter.contentType(), formatter.format(report));
    }

    private static String cookie(String token, long maxAgeSeconds) {
        return AdminAuthService.COOKIE_NAME + "=" + token
                + "; Path=/; HttpOnly; SameSite=Lax; Max-Age=" + maxAgeSeconds;
    }
}
