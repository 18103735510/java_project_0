package com.example.survey.api;

import com.example.survey.common.ApiException;
import com.example.survey.service.AdminAuthService;
import com.example.survey.transport.Request;

/** 后台接口的鉴权守卫：从 Cookie 取管理员令牌，没登录直接 401。 */
public final class AdminGuard {

    private final AdminAuthService authService;

    public AdminGuard(AdminAuthService authService) {
        this.authService = authService;
    }

    /** 校验通过返回管理员用户名，否则抛 401。 */
    public String require(Request request) {
        return authService.authenticate(request.cookie(AdminAuthService.COOKIE_NAME))
                .orElseThrow(() -> ApiException.unauthorized("管理员未登录或登录已过期，请重新登录"));
    }
}
