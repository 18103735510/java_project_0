# AdminFlowTest

独立的 JDK 21 集成回归测试，不使用测试框架或外部依赖。请先确保项目根目录的 `survey.jar` 已按当前源码构建，并且 `out` 中包含项目编译类；测试本身不会构建或覆盖它们。

从 `survey` 项目根目录执行：

```text
java --source 21 -cp out tests/AdminFlowTest.java
```

测试会选择临时空闲端口并用 `java -jar survey.jar --port <端口> --web <项目>/web` 启动自己的服务进程；子进程使用 `ProcessBuilder.inheritIO()`。测试不会连接或关闭其他服务，也不会使用 8080/8090。它等待新版 `GET /api/health` 返回 `{"ok":true,"data":{"service":"survey","apiVersion":2,"adminApi":true}}`，超时、进程提前退出或任一断言失败均以非零状态退出；最后仅关闭本测试启动的进程。

登录流程使用 JDK `CookieManager` 并验证登录、会话和各项 Cookie 属性。为避免 CookieManager 以 HTTP/1.1 Version 1 quoted Cookie 形式发送，测试将保存的 `SURVEY_ADMIN` `HttpCookie` 设置为 version 0；另用完整的 `SURVEY_ADMIN=token` Cookie 头在注销前确认它仍然有效（200），注销后再重放并确认失效（401）。

测试覆盖健康检查和页面状态、匿名管理接口鉴权与旧公开写路由、默认管理员登录及 Cookie 属性、会话、草稿可见性/编辑、零答卷统计、发布/填写/统计、已发布修改冲突、关闭以及注销后的旧 Cookie 重放。成功时会输出本次实际执行的断言数量。
