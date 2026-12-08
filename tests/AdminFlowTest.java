package tests;

import com.example.survey.common.Json;

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 独立的 JDK 21 管理端集成回归测试。
 *
 * <p>运行方式：{@code java --source 21 -cp out tests/AdminFlowTest.java}。</p>
 * <p>测试自己选择临时端口、自己启动 survey.jar，绝不接管其它进程。</p>
 */
public final class AdminFlowTest {

    private static final Duration READY_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration READY_REQUEST_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    private static final long PROBE_ID = 9999L;

    private static int assertions;
    private static Process server;
    private static URI baseUri;

    private AdminFlowTest() {
    }

    public static void main(String[] args) {
        int exitCode = 1;
        try {
            run();
            System.out.printf("AdminFlowTest PASS: %d assertions%n", assertions);
            exitCode = 0;
        } catch (Throwable failure) {
            System.err.printf("AdminFlowTest FAIL after %d assertions: %s%n",
                    assertions, failure.getMessage());
            failure.printStackTrace(System.err);
        } finally {
            if (!stopOwnServer()) {
                exitCode = 1;
            }
        }
        System.exit(exitCode);
    }

    private static void run() throws Exception {
        Path root = Path.of("").toAbsolutePath().normalize();
        Path jar = root.resolve("survey.jar");
        check(Files.isRegularFile(jar), "survey.jar 不存在：" + jar);

        int port = freeTemporaryPort();
        check(port != 8080 && port != 8090, "测试端口意外使用了保留端口：" + port);
        baseUri = URI.create("http://127.0.0.1:" + port);

        server = startServer(root, jar, port);
        HttpClient probe = plainClient();
        waitForHealth(probe);

        checkStatus(send(probe, "GET", "/", null, null, REQUEST_TIMEOUT), 200, "首页");
        checkStatus(send(probe, "GET", "/admin.html", null, null, REQUEST_TIMEOUT), 200, "管理页面");
        checkStatus(send(probe, "GET", "/fill.html", null, null, REQUEST_TIMEOUT), 200, "填写页面");
        checkStatus(send(probe, "GET", "/stats.html", null, null, REQUEST_TIMEOUT), 200, "统计页面");

        CookieManager anonymousCookieStore = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient anonymous = cookieClient(anonymousCookieStore);

        // 未登录的管理端列表、详情、创建、更新、发布、关闭、统计全部必须 401。
        checkStatus(send(anonymous, "GET", "/api/admin/questionnaires", null, null, REQUEST_TIMEOUT),
                401, "匿名管理员列表");
        checkStatus(send(anonymous, "GET", "/api/admin/questionnaires/" + PROBE_ID,
                null, null, REQUEST_TIMEOUT), 401, "匿名管理员详情");
        checkStatus(send(anonymous, "POST", "/api/admin/questionnaires", draftBody("匿名创建"),
                null, REQUEST_TIMEOUT), 401, "匿名管理员新建");
        checkStatus(send(anonymous, "PUT", "/api/admin/questionnaires/" + PROBE_ID,
                draftBody("匿名更新"), null, REQUEST_TIMEOUT), 401, "匿名管理员更新");
        checkStatus(send(anonymous, "POST", "/api/admin/questionnaires/" + PROBE_ID + "/publish",
                null, null, REQUEST_TIMEOUT), 401, "匿名管理员发布");
        checkStatus(send(anonymous, "POST", "/api/admin/questionnaires/" + PROBE_ID + "/close",
                null, null, REQUEST_TIMEOUT), 401, "匿名管理员关闭");
        checkStatus(send(anonymous, "GET", "/api/admin/questionnaires/" + PROBE_ID + "/statistics?format=json",
                null, null, REQUEST_TIMEOUT), 401, "匿名管理员统计");

        // 旧的公开写接口必须保持不存在，而不是退化成公开写入。
        checkStatus(send(anonymous, "POST", "/api/questionnaires", draftBody("旧公开创建"),
                null, REQUEST_TIMEOUT), 404, "旧公开新建路由");
        checkStatus(send(anonymous, "PUT", "/api/questionnaires/" + PROBE_ID,
                draftBody("旧公开更新"), null, REQUEST_TIMEOUT), 404, "旧公开更新路由");
        checkStatus(send(anonymous, "POST", "/api/questionnaires/" + PROBE_ID + "/publish",
                null, null, REQUEST_TIMEOUT), 404, "旧公开发布路由");
        checkStatus(send(anonymous, "POST", "/api/questionnaires/" + PROBE_ID + "/close",
                null, null, REQUEST_TIMEOUT), 404, "旧公开关闭路由");
        checkStatus(send(anonymous, "GET", "/api/questionnaires/" + PROBE_ID + "/statistics",
                null, null, REQUEST_TIMEOUT), 404, "旧公开统计路由");

        HttpClient wrongLogin = cookieClient(new CookieManager(null, CookiePolicy.ACCEPT_ALL));
        checkStatus(send(wrongLogin, "POST", "/api/admin/login",
                "{\"username\":\"admin\",\"password\":\"wrong-password\"}",
                null, REQUEST_TIMEOUT), 401, "错误账号密码");

        CookieManager adminCookieStore = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient admin = cookieClient(adminCookieStore);
        HttpResponse<String> login = send(admin, "POST", "/api/admin/login",
                "{\"username\":\"admin\",\"password\":\"123456\"}", null, REQUEST_TIMEOUT);
        Map<String, Object> loginData = envelopeMap(login, 200, "默认管理员登录");
        check("admin".equals(Json.str(loginData.get("username"))), "登录用户名不是 admin");

        String oldCookie = cookieValue(login);
        String setCookie = login.headers().firstValue("Set-Cookie").orElse("");
        String cookieAttributes = setCookie.toLowerCase(Locale.ROOT);
        check(cookieAttributes.contains("httponly"), "登录 Cookie 缺少 HttpOnly：" + setCookie);
        check(cookieAttributes.contains("samesite=lax"), "登录 Cookie 缺少 SameSite=Lax：" + setCookie);
        check(cookieAttributes.contains("path=/"), "登录 Cookie 缺少 Path=/：" + setCookie);
        check(!oldCookie.isBlank(), "登录没有返回可重放的 SURVEY_ADMIN Cookie");
        HttpCookie storedAdminCookie = adminCookieStore.getCookieStore().getCookies().stream()
                .filter(cookie -> "SURVEY_ADMIN".equals(cookie.getName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("CookieManager 未保存 SURVEY_ADMIN"));
        storedAdminCookie.setVersion(0);
        check(storedAdminCookie.getVersion() == 0, "CookieManager Cookie 未切换到浏览器格式版本 0");

        HttpResponse<String> session = send(admin, "GET", "/api/admin/session",
                null, null, REQUEST_TIMEOUT);
        Map<String, Object> sessionData = envelopeMap(session, 200, "登录后会话");
        check(Boolean.TRUE.equals(sessionData.get("authenticated")), "登录后 authenticated 不是 true");
        check("admin".equals(Json.str(sessionData.get("username"))), "会话用户名不是 admin");

        Object initialAdminList = envelopeData(
                send(admin, "GET", "/api/admin/questionnaires", null, null, REQUEST_TIMEOUT),
                200, "登录后管理员列表");
        check(initialAdminList instanceof List<?>, "管理员列表 data 不是数组");
        check(containsId(initialAdminList, 1001L), "管理员列表缺少启动时的示例问卷");

        String createBody = draftBody("AdminFlow 回归草稿");
        HttpResponse<String> created = send(admin, "POST", "/api/admin/questionnaires",
                createBody, null, REQUEST_TIMEOUT);
        Map<String, Object> draft = envelopeMap(created, 201, "管理员创建草稿");
        long draftId = requiredId(draft, "新建草稿 id");
        check("DRAFT".equals(Json.str(draft.get("status"))), "新建问卷不是 DRAFT");
        check("AdminFlow 回归草稿".equals(Json.str(draft.get("title"))), "新建草稿标题不正确");
        long[] questionIds = questionIds(draft, "新建草稿题目");
        check(questionIds.length == 2, "回归草稿应有两道题");

        Object publicBeforePublish = envelopeData(
                send(anonymous, "GET", "/api/questionnaires", null, null, REQUEST_TIMEOUT),
                200, "发布前公开列表");
        check(!containsId(publicBeforePublish, draftId), "草稿出现在发布前公开列表");
        checkStatus(send(anonymous, "GET", "/api/questionnaires/" + draftId,
                null, null, REQUEST_TIMEOUT), 404, "发布前公开详情");

        String updateBody = draftBody("AdminFlow 回归草稿（已更新）");
        HttpResponse<String> updated = send(admin, "PUT", "/api/admin/questionnaires/" + draftId,
                updateBody, null, REQUEST_TIMEOUT);
        Map<String, Object> updatedDraft = envelopeMap(updated, 200, "管理员更新草稿");
        check("DRAFT".equals(Json.str(updatedDraft.get("status"))), "更新后草稿状态改变");
        check("AdminFlow 回归草稿（已更新）".equals(Json.str(updatedDraft.get("title"))),
                "更新后的草稿标题不正确");
        questionIds = questionIds(updatedDraft, "更新草稿题目");
        check(questionIds.length == 2, "更新后草稿题目数量不正确");

        HttpResponse<String> emptyStats = send(admin, "GET",
                "/api/admin/questionnaires/" + draftId + "/statistics?format=json",
                null, null, REQUEST_TIMEOUT);
        Map<String, Object> emptyReport = rawJson(emptyStats, 200, "空统计");
        check(Json.asLong(emptyReport.get("questionnaireId"), -1L) == draftId,
                "空统计问卷 id 不正确");
        check(Json.asLong(emptyReport.get("totalResponses"), -1L) == 0L,
                "空统计 totalResponses 不是 0");
        List<Object> emptyQuestionStats = asList(emptyReport.get("questions"), "空统计 questions");
        check(emptyQuestionStats.size() == 2, "空统计题目数量不正确");
        Map<String, Object> emptyNumeric = asMap(emptyQuestionStats.get(0), "空统计数值题");
        check(Json.asLong(emptyNumeric.get("responseCount"), -1L) == 0L,
                "空统计数值题 responseCount 不是 0");
        Map<String, Object> zeroNumeric = asMap(emptyNumeric.get("numeric"), "空统计 numeric");
        check(Json.asLong(zeroNumeric.get("count"), -1L) == 0L, "空统计 numeric.count 不是 0");
        check(Json.asLong(zeroNumeric.get("avg"), -1L) == 0L, "空统计 numeric.avg 不是 0");
        Map<String, Object> emptyText = asMap(emptyQuestionStats.get(1), "空统计文本题");
        Map<String, Object> zeroText = asMap(emptyText.get("text"), "空统计 text");
        check(Json.asLong(zeroText.get("count"), -1L) == 0L, "空统计 text.count 不是 0");
        check(!emptyStats.body().contains("NaN") && !emptyStats.body().contains("Infinity"),
                "空统计出现 NaN/Infinity");

        HttpResponse<String> published = send(admin, "POST", "/api/admin/questionnaires/" + draftId + "/publish",
                null, null, REQUEST_TIMEOUT);
        Map<String, Object> publishedData = envelopeMap(published, 200, "发布草稿");
        check("PUBLISHED".equals(Json.str(publishedData.get("status"))), "发布后状态不是 PUBLISHED");

        Object publicAfterPublish = envelopeData(
                send(anonymous, "GET", "/api/questionnaires", null, null, REQUEST_TIMEOUT),
                200, "发布后公开列表");
        check(containsId(publicAfterPublish, draftId), "发布后的问卷没有出现在公开列表");
        Map<String, Object> publicDetail = envelopeMap(
                send(anonymous, "GET", "/api/questionnaires/" + draftId,
                        null, null, REQUEST_TIMEOUT),
                200, "发布后公开详情");
        check(draftId == requiredId(publicDetail, "公开详情 id"), "公开详情 id 不正确");
        check("AdminFlow 回归草稿（已更新）".equals(Json.str(publicDetail.get("title"))),
                "公开详情标题不正确");

        checkStatus(send(admin, "PUT", "/api/admin/questionnaires/" + draftId,
                draftBody("发布后不允许改"), null, REQUEST_TIMEOUT),
                409, "已发布问卷修改");

        String responseBody = responseBody(questionIds, "匿名回归提交");
        HttpResponse<String> submission = send(anonymous, "POST",
                "/api/questionnaires/" + draftId + "/responses", responseBody,
                null, REQUEST_TIMEOUT);
        Map<String, Object> submissionData = envelopeMap(submission, 201, "匿名提交答卷");
        check(Json.asLong(submissionData.get("submissionId"), -1L) > 0,
                "提交响应缺少 submissionId");

        HttpResponse<String> filledStats = send(admin, "GET",
                "/api/admin/questionnaires/" + draftId + "/statistics?format=json",
                null, null, REQUEST_TIMEOUT);
        Map<String, Object> filledReport = rawJson(filledStats, 200, "登录态统计");
        check(Json.asLong(filledReport.get("totalResponses"), -1L) == 1L,
                "登录态统计 totalResponses 不是 1");
        check(!filledStats.body().contains("NaN") && !filledStats.body().contains("Infinity"),
                "有答卷统计出现 NaN/Infinity");
        List<Object> filledQuestionStats = asList(filledReport.get("questions"), "有答卷 questions");
        Map<String, Object> filledNumeric = asMap(filledQuestionStats.get(0), "有答卷数值题");
        check(Json.asLong(filledNumeric.get("responseCount"), -1L) == 1L,
                "有答卷数值题 responseCount 不是 1");
        check(Json.asLong(asMap(filledNumeric.get("numeric"), "有答卷 numeric").get("count"), -1L) == 1L,
                "有答卷 numeric.count 不是 1");
        Map<String, Object> filledText = asMap(filledQuestionStats.get(1), "有答卷文本题");
        check(Json.asLong(asMap(filledText.get("text"), "有答卷 text").get("count"), -1L) == 1L,
                "有答卷 text.count 不是 1");

        HttpResponse<String> closed = send(admin, "POST", "/api/admin/questionnaires/" + draftId + "/close",
                null, null, REQUEST_TIMEOUT);
        Map<String, Object> closedData = envelopeMap(closed, 200, "关闭问卷");
        check("CLOSED".equals(Json.str(closedData.get("status"))), "关闭后状态不是 CLOSED");
        checkStatus(send(anonymous, "POST", "/api/questionnaires/" + draftId + "/responses",
                responseBody.replace("匿名回归提交", "关闭后提交"), null, REQUEST_TIMEOUT),
                409, "关闭后填写");
        checkStatus(send(anonymous, "GET", "/api/questionnaires/" + draftId,
                null, null, REQUEST_TIMEOUT), 404, "关闭后公开详情");

        HttpClient cookieReplayClient = plainClient();
        checkStatus(send(cookieReplayClient, "GET", "/api/admin/questionnaires",
                null, oldCookie, REQUEST_TIMEOUT), 200, "注销前重放旧 Cookie 列表控制");

        HttpResponse<String> logout = send(admin, "POST", "/api/admin/logout",
                null, null, REQUEST_TIMEOUT);
        envelopeData(logout, 200, "管理员注销");
        Map<String, Object> loggedOutSession = envelopeMap(
                send(admin, "GET", "/api/admin/session", null, null, REQUEST_TIMEOUT),
                200, "注销后会话");
        check(Boolean.FALSE.equals(loggedOutSession.get("authenticated")),
                "注销后 authenticated 不是 false");

        HttpClient staleCookieClient = plainClient();
        checkStatus(send(staleCookieClient, "GET", "/api/admin/questionnaires",
                null, oldCookie, REQUEST_TIMEOUT), 401, "注销后重放旧 Cookie 列表");
        checkStatus(send(staleCookieClient, "GET", "/api/admin/questionnaires/" + draftId + "/statistics?format=json",
                null, oldCookie, REQUEST_TIMEOUT), 401, "注销后重放旧 Cookie 统计");
        checkStatus(send(staleCookieClient, "PUT", "/api/admin/questionnaires/" + draftId,
                draftBody("旧 Cookie 更新"), oldCookie, REQUEST_TIMEOUT), 401,
                "注销后重放旧 Cookie 更新");
        checkStatus(send(staleCookieClient, "POST", "/api/admin/questionnaires/" + draftId + "/publish",
                null, oldCookie, REQUEST_TIMEOUT), 401, "注销后重放旧 Cookie 发布");
        checkStatus(send(admin, "GET", "/api/admin/questionnaires",
                null, null, REQUEST_TIMEOUT), 401, "注销后正常客户端列表");
    }

    private static Process startServer(Path root, Path jar, int port) throws IOException {
        String javaCommand = javaExecutable();
        ProcessBuilder builder = new ProcessBuilder(
                javaCommand,
                "-jar",
                jar.toString(),
                "--port",
                Integer.toString(port),
                "--web",
                root.resolve("web").toAbsolutePath().normalize().toString());
        builder.directory(root.toFile());
        builder.environment().remove("SURVEY_ADMIN_USER");
        builder.environment().remove("SURVEY_ADMIN_PASS");
        // 必须继承子进程 IO；不要捕获 stdout/stderr 管道。
        return builder.inheritIO().start();
    }

    private static String javaExecutable() {
        String executable = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")
                ? "java.exe" : "java";
        Path candidate = Path.of(System.getProperty("java.home"), "bin", executable);
        return Files.isRegularFile(candidate) ? candidate.toString() : "java";
    }

    private static int freeTemporaryPort() throws IOException {
        while (true) {
            try (ServerSocket socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
                int port = socket.getLocalPort();
                if (port != 8080 && port != 8090) {
                    return port;
                }
            }
        }
    }

    private static void waitForHealth(HttpClient probe) throws Exception {
        long deadline = System.nanoTime() + READY_TIMEOUT.toNanos();
        String lastFailure = "尚未收到响应";
        while (System.nanoTime() < deadline) {
            if (!server.isAlive()) {
                throw new IllegalStateException("survey.jar 启动后退出，exit=" + server.exitValue());
            }
            try {
                HttpResponse<String> response = send(probe, "GET", "/api/health",
                        null, null, READY_REQUEST_TIMEOUT);
                if (isExpectedHealth(response)) {
                    assertHealth(response);
                    return;
                }
                lastFailure = "HTTP " + response.statusCode() + " " + compact(response.body());
            } catch (IOException | InterruptedException | RuntimeException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
                lastFailure = e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            Thread.sleep(100L);
        }
        throw new IllegalStateException("等待 /api/health 超时（" + READY_TIMEOUT.toSeconds()
                + "s），最后结果：" + lastFailure);
    }

    private static boolean isExpectedHealth(HttpResponse<String> response) {
        if (response.statusCode() != 200) {
            return false;
        }
        try {
            Map<String, Object> root = Json.asObject(Json.parse(response.body()));
            if (!Boolean.TRUE.equals(root.get("ok"))) {
                return false;
            }
            Map<String, Object> data = Json.asObject(root.get("data"));
            return "survey".equals(Json.str(data.get("service")))
                    && Json.asLong(data.get("apiVersion"), -1L) == 2L
                    && Boolean.TRUE.equals(data.get("adminApi"));
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static void assertHealth(HttpResponse<String> response) {
        Map<String, Object> root = jsonObject(response, "健康检查");
        check(response.statusCode() == 200, "健康检查 HTTP 状态不是 200");
        check(Boolean.TRUE.equals(root.get("ok")), "健康检查 ok 不是 true");
        Map<String, Object> data = asMap(root.get("data"), "健康检查 data");
        check("survey".equals(Json.str(data.get("service"))), "健康检查 service 不正确");
        check(Json.asLong(data.get("apiVersion"), -1L) == 2L, "健康检查 apiVersion 不是 2");
        check(Boolean.TRUE.equals(data.get("adminApi")), "健康检查 adminApi 不是 true");
    }

    private static HttpClient plainClient() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    private static HttpClient cookieClient(CookieManager cookieManager) {
        return HttpClient.newBuilder()
                .cookieHandler(cookieManager)
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    private static HttpResponse<String> send(HttpClient client,
                                             String method,
                                             String path,
                                             String body,
                                             String explicitCookie,
                                             Duration timeout)
            throws IOException, InterruptedException {
        URI uri = baseUri.resolve(path);
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Accept", "application/json, text/html, */*");
        if (explicitCookie != null) {
            request.header("Cookie", explicitCookie);
        }
        if (body == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json; charset=utf-8")
                    .method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static Map<String, Object> envelopeMap(HttpResponse<String> response,
                                                    int expectedStatus,
                                                    String label) {
        return asMap(envelopeData(response, expectedStatus, label), label + " data");
    }

    private static Object envelopeData(HttpResponse<String> response,
                                       int expectedStatus,
                                       String label) {
        checkStatus(response, expectedStatus, label);
        Map<String, Object> root = jsonObject(response, label);
        check(Boolean.TRUE.equals(root.get("ok")), label + " ok 不是 true");
        check(root.containsKey("data"), label + " 缺少 data");
        return root.get("data");
    }

    private static Map<String, Object> rawJson(HttpResponse<String> response,
                                                int expectedStatus,
                                                String label) {
        checkStatus(response, expectedStatus, label);
        return jsonObject(response, label);
    }

    private static Map<String, Object> jsonObject(HttpResponse<String> response, String label) {
        try {
            return Json.asObject(Json.parse(response.body()));
        } catch (RuntimeException e) {
            throw new AssertionError(label + " 不是有效 JSON 对象：" + compact(response.body()), e);
        }
    }

    private static Map<String, Object> asMap(Object value, String label) {
        try {
            return Json.asObject(value);
        } catch (RuntimeException e) {
            throw new AssertionError(label + " 不是 JSON 对象");
        }
    }

    private static List<Object> asList(Object value, String label) {
        try {
            return Json.asArray(value);
        } catch (RuntimeException e) {
            throw new AssertionError(label + " 不是 JSON 数组");
        }
    }

    private static long[] questionIds(Map<String, Object> questionnaire, String label) {
        List<Object> questions = asList(questionnaire.get("questions"), label);
        long[] ids = new long[questions.size()];
        for (int i = 0; i < questions.size(); i++) {
            ids[i] = requiredId(asMap(questions.get(i), label + "[" + i + "]"), label + "[" + i + "].id");
        }
        return ids;
    }

    private static long requiredId(Map<String, Object> node, String label) {
        long id = Json.asLong(node.get("id"), -1L);
        check(id > 0, label + " 无效：" + node.get("id"));
        return id;
    }

    private static boolean containsId(Object value, long id) {
        if (!(value instanceof List<?> list)) {
            throw new AssertionError("问卷列表 data 不是数组");
        }
        for (Object item : list) {
            if (item instanceof Map<?, ?> map && Json.asLong(map.get("id"), -1L) == id) {
                return true;
            }
        }
        return false;
    }

    private static String cookieValue(HttpResponse<String> response) {
        String setCookie = response.headers().firstValue("Set-Cookie").orElse("");
        for (String part : setCookie.split(";")) {
            String item = part.trim();
            if (item.startsWith("SURVEY_ADMIN=")) {
                return "SURVEY_ADMIN=" + item.substring("SURVEY_ADMIN=".length());
            }
        }
        return "";
    }

    private static String draftBody(String title) {
        Map<String, Object> scale = Map.of(
                "type", "SCALE",
                "title", "整体满意度",
                "min", 1,
                "max", 5);
        Map<String, Object> text = Map.of(
                "type", "TEXT",
                "title", "改进建议");
        return Json.stringify(Map.of(
                "title", title,
                "questions", List.of(scale, text)));
    }

    private static String responseBody(long[] questionIds, String submitter) {
        if (questionIds.length < 2) {
            throw new IllegalArgumentException("回归问卷题目不足");
        }
        Map<String, Object> scaleAnswer = Map.of(
                "questionId", questionIds[0],
                "values", List.of("4"));
        Map<String, Object> textAnswer = Map.of(
                "questionId", questionIds[1],
                "values", List.of("匿名回归意见"));
        return Json.stringify(Map.of(
                "submitter", submitter,
                "answers", List.of(scaleAnswer, textAnswer)));
    }

    private static void checkStatus(HttpResponse<String> response, int expected, String label) {
        check(response.statusCode() == expected,
                label + " 状态码期望 " + expected + "，实际 " + response.statusCode()
                        + "，响应：" + compact(response.body()));
    }

    private static void check(boolean condition, String message) {
        assertions++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static String compact(String body) {
        if (body == null) {
            return "";
        }
        String value = body.replaceAll("\\s+", " ").trim();
        return value.length() <= 240 ? value : value.substring(0, 237) + "...";
    }

    private static boolean stopOwnServer() {
        Process own = server;
        if (own == null || !own.isAlive()) {
            return true;
        }
        try {
            own.destroy();
            if (own.waitFor(2, TimeUnit.SECONDS)) {
                return true;
            }
            own.destroyForcibly();
            return own.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            own.destroyForcibly();
            return false;
        }
    }
}
