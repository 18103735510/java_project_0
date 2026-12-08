# 问卷调查统计系统（纯 Java 实现）

不用 Spring、不用 Tomcat、不引任何第三方 jar：HTTP 服务用 JDK 自带的 `com.sun.net.httpserver`，
JSON 编解码、路由、统计引擎、报表输出全部手写。前端是四个原生 HTML 页面，样式集中在 `web/shell.css`（四栏外壳：左目录 / 展开按钮栏 / 信纸主区 / 右侧标注栏）。

**前后台分离**：客户端只能看「收集中」的问卷并填写；创建、修改、发布、结束、看统计全部收在
`/admin.html` 后台，需要管理员登录（默认 `admin / 123456`）。

## 快速开始

```bat
build.cmd          :: 编译到 out\ 并打包 survey.jar
run.cmd            :: 启动，默认 http://127.0.0.1:8080
run.cmd 9000       :: 换端口
```

> 若 PowerShell 禁止执行脚本，`*.cmd` 已经用 `-ExecutionPolicy Bypass` 绕过，直接双击即可。

启动后：

- 客户端 <http://127.0.0.1:8080>：封面 → 每页一道题的「纸面」答题页
- 管理端 <http://127.0.0.1:8080/admin.html>：登录 → 建卷 / 改草稿 / 发布 / 结束 / 看统计

> 客户端按设计稿重做成**四栏外壳**，样式集中在 `web/shell.css`，尺寸随视口自适应：
> 题目页用 `:target` 翻页、`:focus-within` 触发 AI 追问、复选框控制目录收起；目录按问卷顺序列出并标出题型，
> 单击切题、双击可改目录文字；信纸两侧是上一题 / 下一题，切换时整张纸左移换页。答卷内容为示例数据，
> 因此当前版本不会把答案提交到接口；接真实数据需要下一步改由 Java 服务端渲染。
> 之前的 JS 版客户端仍保留在 Git 提交 `b056648` 里。

默认管理员 **admin / 123456**，修改方式：

```bat
run.cmd                     :: 用默认账号
java -jar survey.jar --admin-user root --admin-pass 换个强密码
set SURVEY_ADMIN_PASS=换个强密码 && run.cmd    :: 环境变量优先，不会出现在 ps 里
```

首次启动会自动生成一份 10 题的示例问卷（#1001）和 6 份模拟答卷，管理员登录后打开统计页就有数据。

### 登录提示“找不到接口”怎么办

`POST /api/admin/login` 返回 404 不是密码错误，而是该端口仍在运行不含管理员路由的旧 Java 进程。
HTML 是每次请求从磁盘读取的，因此更新页面后，旧进程也会显示新版登录页，但 Java 路由不会自动重载。

1. 在原服务终端按 `Ctrl+C` 停止旧程序；重启会清空内存中的问卷、答卷和会话。
2. 重新运行 `run.cmd`。现在启动脚本会先检查端口占用、显示占用 PID，然后重新编译并运行当前 jar，不再仅根据 `out/` 是否存在决定要不要构建。
3. 刷新 <http://127.0.0.1:8080/admin.html>，用 `admin / 123456` 登录。

如果暂时不想停止原服务，可以执行 `run.cmd 8081`，然后使用 <http://127.0.0.1:8081/admin.html>；新端口是一份独立的内存演示数据。
`GET /api/health` 返回 `service=survey`、`apiVersion=2`、`adminApi=true`，可确认访问的进程支持后台；后台页面也会先做这个检查。

回归测试（先构建，需 JDK 21+）：

```bat
build.cmd
java --source 21 -cp out tests/AdminFlowTest.java
node tests/admin-page.test.cjs
```

Java 测试会在空闲端口启动独立子进程，仅关闭自己启动的测试服务，不操作原有 8080 进程；页面逻辑测试只需 Node.js，不给应用引入依赖。

## AI 助手（DeepSeek）

答题页每条题目上方的提示、以及用户输入后的追问，都由服务端代理调用 DeepSeek 生成，
密钥只留在 Java 进程里，不会下发到浏览器；接口是 `POST /api/ai/chat`。

```bash
export SURVEY_AI_KEY=你的密钥        # 必填；也认 DEEPSEEK_API_KEY
export SURVEY_AI_MODEL=deepseek-chat # 可选，默认 deepseek-chat
export SURVEY_AI_BASE=https://api.deepseek.com  # 可选，兼容其它 OpenAI 风格接口
java -jar survey.jar --port 8080 --web ./web
```

- 没配置密钥时接口返回 503，页面自动回退到内置的静态提示，不会白屏。
- `GET /api/ai/status` 返回 `{"enabled":true,"model":"deepseek-chat"}`，可确认是否接上。
- 回复在前端逐字写出（打字机效果），AI 与对话文字为灰色斜体。
- 密钥只经过环境变量，不写进代码、不改 `web/` 下的任何文件。

## 账号与权限

| 能力 | 客户端（匿名） | 管理端（需登录） |
| --- | --- | --- |
| 查看问卷列表 | 只能看到「收集中」 | 全部（草稿 / 收集中 / 已结束） |
| 查看问卷详情 | 只能看「收集中」 | 任意状态 |
| 填写并提交 | ✅ | ✅ |
| 创建 / 修改 / 发布 / 结束 | ❌（接口 401 / 404） | ✅ |
| 查看统计报告 | ❌（401） | ✅ |

- 会话：登录成功后下发 `SURVEY_ADMIN` 令牌（`HttpOnly; SameSite=Lax`），有效期 8 小时，退出即失效。
- 修改问卷只允许草稿状态，避免影响已经产生的答卷（对已发布问卷 PUT 返回 409）。
- 账号密码来自内存配置，服务重启后所有会话失效，需要重新登录。

## 目录结构

```
survey/
├── src/main/java/com/example/survey/
│   ├── App.java                  入口：手工装配 + 启动 HttpServer
│   ├── DemoData.java             示例问卷与模拟答卷
│   ├── transport/                接入层：Router、Request、HttpResult、StaticFiles
│   ├── api/                      接口层：Questionnaire（公开）/ Submission / Admin / AdminGuard / DTO
│   ├── service/                  应用服务：问卷、答卷、统计编排、管理员会话
│   ├── statistics/               统计引擎：Grouper、三种 Accumulator、ZeroGuard、报告模型
│   ├── output/                   输出层：JSON / 文本 / CSV 三种 Formatter
│   ├── domain/                   领域模型：Questionnaire、Question、Option、Submission、Answer
│   ├── repository/               仓储接口 + 内存实现
│   └── common/                   Json、ApiException、Ids、Numbers、TimeFormat
├── web/                          四个原生 HTML 页面（index / fill / stats / admin）+ shell.css
├── build.ps1 / build.cmd
└── run.ps1 / run.cmd
```

## HTTP 接口

### 客户端（公开）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/questionnaires` | 正在收集中的问卷列表 |
| GET | `/api/questionnaires/{id}` | 问卷详情（草稿 / 已结束返回 404） |
| POST | `/api/questionnaires/{id}/responses` | 提交答卷 |

### 管理端（需要登录 Cookie）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/admin/login` | 登录，返回 `Set-Cookie` |
| POST | `/api/admin/logout` | 退出登录 |
| GET | `/api/admin/session` | 当前会话状态（未登录也返回 200） |
| GET | `/api/admin/questionnaires` | 全部问卷（含草稿） |
| GET | `/api/admin/questionnaires/{id}` | 任意状态的问卷详情 |
| POST | `/api/admin/questionnaires` | 创建问卷（草稿） |
| PUT | `/api/admin/questionnaires/{id}` | 修改问卷（仅草稿） |
| POST | `/api/admin/questionnaires/{id}/publish` | 发布 |
| POST | `/api/admin/questionnaires/{id}/close` | 结束收集 |
| GET | `/api/admin/questionnaires/{id}/statistics?format=json\|text\|csv` | 统计报告 |

成功响应统一为 `{"ok":true,"data":...}`，失败为 `{"ok":false,"status":401,"error":"..."}`。
统计接口例外：直接返回报告原文（JSON / text / csv），方便下载和二次处理。

### 登录请求体

```json
{"username": "admin", "password": "123456"}
```

### 创建 / 修改问卷的请求体

```json
{
  "title": "团队协作满意度调查",
  "questions": [
    {"type": "SCALE",  "title": "整体满意度", "min": 1, "max": 5},
    {"type": "SINGLE", "title": "最常用的时段",
     "options": [{"key": "A", "label": "上午"}, {"key": "B", "label": "下午"}]},
    {"type": "MULTI",  "title": "希望增加的功能",
     "options": [{"key": "A", "label": "图表看板"}, {"key": "B", "label": "导出 PDF"}]},
    {"type": "TEXT",   "title": "其他建议"}
  ]
}
```

### 提交答卷的请求体

```json
{
  "submitter": "小明",
  "answers": [
    {"questionId": 101, "values": ["4"]},
    {"questionId": 102, "values": ["B"]},
    {"questionId": 103, "values": ["A", "D"]},
    {"questionId": 110, "values": ["希望支持导出 Excel"]}
  ]
}
```

## 统计口径

- **分组**：`Grouper.byQuestion` 一次遍历把所有答案按题目 ID 分到 `Map<Long, List<Answer>>`。
- **汇总**：每道题只遍历自己那份答案，分派给对应累加器，平均 / 最值 / 分布一趟算完。
- **打分题**：样本数、合计、平均分、最高分、最低分、分值分布；比例分母是本题答题人数。
- **选择题**：按选项定义顺序展开分布；多选题的比例分母是答题人数，各项之和可以超过 100%。
- **填空题**：有效条数、平均字数、前 20 条样例。
- **除零保护**：`ZeroGuard` 统一兜底。0 份答卷时，数值统计全部返回 0，分布返回空数组，
  文本统计返回 `count = 0`，永远不会出现 `NaN`、`Infinity` 或 500 错误。
- **输出规范**：JSON 键序固定、小数保留 4 位、可空字段直接省略；CSV 带 UTF-8 BOM 方便 Excel；
  文本报告按中英文显示宽度对齐。

## 示例问卷的 10 道题

| # | 题型 | 题目 |
| --- | --- | --- |
| 1 | 打分 1~5 | 我对本系统的整体表现感到满意 |
| 2 | 单选 | 我最常使用系统的时段 |
| 3 | 多选 | 我使用过下面哪些功能 |
| 4 | 单选 | 我愿意把它推荐给同事 |
| 5 | 填空 | 我认为最需要改进的地方是 |
| 6 | 打分 1~10 | 系统易用性评分 |
| 7 | 单选 | 我的岗位角色 |
| 8 | 多选 | 希望优先增加的功能 |
| 9 | 打分 1~5 | 系统响应速度令我满意 |
| 10 | 填空 | 其他建议 |

## 已覆盖的校验

- 未登录访问管理问卷和统计接口一律 401；登录、会话查询和幂等注销可匿名调用
- 客户端不存在创建 / 修改 / 发布 / 结束 / 统计接口，直接调用旧接口返回 404
- 没有账号密码错误锁定，但密码比较使用常量时间比较，避免时序侧信道
- 昵称必填、长度 ≤ 32、同一问卷内昵称不可重复提交（409）
- 问卷只能是「收集中」才能填写（草稿 / 已结束返回 409）
- 每道题必须作答，单选题恰好一项、多选题至少一项、选项 key 必须存在
- 打分题必须落在 `min ~ max` 区间内，且必须是整数
- 填空题非空、长度 ≤ 500
- 建卷 / 改卷校验：标题非空、选择题至少 2 个选项且 key 唯一、打分题 `max > min`
- 只有草稿能改，已发布问卷 PUT 返回 409

## 部署

项目零外部依赖，构建产物 `survey.jar` 拷到服务器直接运行：

```bash
java -jar survey.jar --port 8080 --web ./web
```

建议配 systemd 守护（`Restart=always`），需要自定义管理员密码时加环境变量：

```bash
SURVEY_ADMIN_PASS=换个强密码 java -jar survey.jar --port 8080
```

Linux 下构建：

```bash
javac --release 21 -encoding UTF-8 -d out $(find src -name "*.java")
jar --create --file survey.jar --main-class com.example.survey.App -C out .
```

## 扩展点

- 换存储：实现 `QuestionnaireRepository` / `SubmissionRepository` 即可，业务层零改动。
- 加题型：新增一个 `Accumulator` 实现，在 `AccumulatorFactory` 和 `QuestionType` 各加一个分支。
- 加输出格式：实现 `ReportFormatter`，在 `ReportFormat` 里注册。
- 加分组维度（按部门、按时间段交叉统计）：在 `statistics` 包里再加一个 `Grouper` 策略。
- 加管理员：把 `AdminAuthService` 的单账号换成用户表即可，接口层不用动。
