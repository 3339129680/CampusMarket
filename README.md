# CampusMarket · 校园闲置集市

Android 校园二手交易应用。使用 Kotlin、XML 和 RecyclerView 构建客户端，服务端使用 Ktor 和 SQLite，附带网页管理台。支持图文发布、收藏降价提醒、私聊、预约、模拟交易和互评。

## 快速开始

使用 JDK 21 与 Android SDK Platform 36。配置 `ANDROID_HOME`，或用 Android Studio 打开项目生成 `local.properties`。

```powershell
.\gradlew.bat :app:assembleDebug :server:installDist
.\server\build\install\server\bin\server.bat campus.db 8787
```

另开终端安装并连接：

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb reverse tcp:8787 tcp:8787
adb shell am start -n edu.campus.market/.Login
```

本机新建数据库会生成 seller 和 buyer 两个演示账号，演示密码均为 Campus123。示例商品、头像和封面使用程序生成的编号图。请勿将演示服务暴露到公网。

需要连接自己的服务时，使用可信证书的 HTTPS 根地址构建客户端。

```powershell
.\gradlew.bat :app:assembleDebug "-Pcampus.publicApiBase=https://market.example.org"
```

## 接口


| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/login`、`/register` | 返回 token 与用户名 |
| GET | `/goods?q=&category=&area=&sort=&offset=&limit=` | 分页列表，`sort` 取 `new`/`priceAsc`/`priceDesc`/`wants` |
| GET | `/goods/{id}` | 详情，含想要数与当前用户是否想要 |
| POST | `/goods`、`/goods/{id}/edit` | 发布与编辑，图片可以是 Base64 或已有图片序号 |
| POST | `/goods/{id}/want` | 想要/取消，返回最新计数 |
| POST | `/goods/{id}/report` | 举报，原因限五种，同一人同一商品只保留一条待处理 |
| GET/POST | `/goods/{id}/messages`、`/read` | 留言与已读 |
| GET | `/categories` | 启用中的分类 |
| POST | `/manage/setup`、`/login`、`moderate`、`report`、`category`、`admin`、`seed` | 管理台接口 |

错误体统一为 `{"error": "提示", "code": "unauthorized"}`；`code` 取 `invalid_request`、`unauthorized`、`forbidden`、`not_found`、`method_not_allowed`、`conflict`、`payload_too_large`、`too_many_attempts`、`server_error`。


## 测试

```powershell
.\gradlew.bat :server:test :app:testDebugUnitTest :server:installDist
python tests/verify.py
python tests/verify_online.py
```

仅供学习与本地演示。付款不产生真实资金交易。请使用新建测试库，旧版数据库迁移尚需修复。生产部署前请关闭演示数据并配置独立的 HTTPS 服务和管理端访问控制。

## 许可

[MIT](LICENSE)
