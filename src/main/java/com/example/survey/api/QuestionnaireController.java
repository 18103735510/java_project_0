package com.example.survey.api;

import com.example.survey.service.QuestionnaireService;
import com.example.survey.transport.HttpResult;
import com.example.survey.transport.Router;

/**
 * 客户端接口：只读 + 填写。
 * 这里没有任何"创建 / 修改 / 发布 / 结束 / 看统计"的入口，
 * 那些全部收拢在 AdminController 并且要求管理员登录。
 */
public final class QuestionnaireController {

    private final QuestionnaireService service;

    public QuestionnaireController(QuestionnaireService service) {
        this.service = service;
    }

    public void register(Router router) {
        router.get("/api/questionnaires",
                request -> HttpResult.data(QuestionnaireDto.summaries(service.listPublished())));

        router.get("/api/questionnaires/{id}",
                request -> HttpResult.data(QuestionnaireDto.detail(service.getPublished(request.pathParamLong("id")))));
    }
}
