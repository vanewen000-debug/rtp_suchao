# 苏超联赛直播分发中台 Java 版

这是基于原 `live-broadcast-hub` 单独拆出的独立工程，保持前端、SRS、SQLite、FFmpeg 的整体拓扑不变，仅将后端从 Go/Gin 全量替换为 Java/Spring Boot。新目录可以独立编译、独立运行、独立部署，不依赖原 Go 后端工程。

## 交付范围

- 独立项目目录：`live-broadcast-hub-java`
- 独立 Java 后端：`backend-java`
- 独立前端副本：`frontend`
- 独立 SRS 配置：`srs`
- 独立 Docker 编排：`docker-compose.yml`
- 独立运行数据目录：`data`

## 项目结构

```text
live-broadcast-hub-java/
├── backend-java/        # Java 11 + Spring Boot 2.7 后端
├── frontend/            # 独立复制的 Vue 3 前端
├── srs/                 # 独立复制的 SRS 配置
├── scripts/             # 测试脚本
├── data/                # 运行时数据目录和 SQLite 数据库
├── docker-compose.yml   # Java 版整套服务编排
└── .env.example         # 运行环境变量模板
```

## 技术实现

### 后端

- Java 11
- Spring Boot 2.7
- Spring Web
- Spring JDBC
- SQLite
- JWT 鉴权
- FFmpeg 进程调度

### 运行拓扑

- 前端：Nginx 托管静态资源
- 后端：Spring Boot 单 Jar
- 流媒体：SRS
- 数据库：SQLite 文件
- 媒资处理：FFmpeg

## 能力对齐

当前 Java 版已对齐原 Go 版的核心能力：

- 登录鉴权：JWT 登录、鉴权拦截、角色识别
- 用户角色：`super_admin`、`city_admin`、`observer`
- 城市管理：查询、新增、删除
- 用户管理：管理员账号维护
- 直播源管理：上游直播源增删改查
- 推流配置：各地市推流参数维护
- 宣传片管理：上传、转码、进度、缩略图、删除、重转码
- 排期管理：创建、编辑、启动、停止、手动推进
- 推流调度：FFmpeg 推流、插播、直推、状态清理、失败重试
- 告警与审计：告警日志、审计日志
- 定时任务：每日 05:00 自动清空推流密钥

## 与 Go 版的对应关系

| Go 版 | Java 版 |
|---|---|
| Gin 路由 | Spring MVC Controller |
| 中间件鉴权 | `HandlerInterceptor` 鉴权 |
| SQLite 初始化 | `BootstrapService` |
| FFmpeg Service | `FfmpegService` |
| 转码 Service | `TranscodeService` |
| 调度 Service | `SchedulerService` |
| 定时清理任务 | `@Scheduled` 定时任务 |

## 启动方式

### 本地编译

```bash
cd backend-java
mvn -q -Dmaven.repo.local=/tmp/m2-live-broadcast-java -DskipTests compile
mvn -q -Dmaven.repo.local=/tmp/m2-live-broadcast-java -DskipTests package
```

### Docker 启动整套服务

```bash
cp .env.example .env
docker compose up -d --build
```

### 访问地址

- 前端：`http://localhost:3080`
- 后端：`http://localhost:8080`
- 健康检查：`http://localhost:8080/health`
- SRS API：`http://localhost:1985/api/v1/versions`

## 兼容与迁移说明

- 前端接口前缀仍然保持 `/api`，原前端无需改接口组织方式。
- Java 后端镜像会在构建阶段自动打包为单 Jar 运行。
- 可以复用已有 SQLite 数据文件。
- 已补齐旧库历史外键修复逻辑，覆盖：
  - `promotional_videos.created_by -> users`
  - `schedule_items.promo_video_id -> promotional_videos`
  - `ffmpeg_processes.current_item_id -> schedule_items`
- 如果要切换已有数据，仍建议先备份 `data/db/susuper.db`。

## 验收结果

2026-04-27 已完成如下验证：

- `mvn -q -Dmaven.repo.local=/tmp/m2-live-broadcast-java -DskipTests package` 编译通过
- `docker compose up -d --build backend` 启动成功
- `GET /health` 返回 `200`
- 管理员 `admin / Admin@2025!` 登录成功
- `GET /api/cities` 查询成功
- `POST /api/cities` 新增测试城市成功
- `DELETE /api/cities/{id}` 删除测试城市成功
- `PRAGMA foreign_key_check;` 结果为空
- 前端首页可返回 HTML
- SRS `/api/v1/versions` 返回正常 JSON

## 当前默认账号

- 超级管理员：`admin`
- 初始密码：`Admin@2025!`

## 关键代码位置

- 启动初始化与旧库迁移修复：
  `backend-java/src/main/java/com/susuper/javahub/service/BootstrapService.java`
- 主接口控制器：
  `backend-java/src/main/java/com/susuper/javahub/controller/ApiController.java`
- Docker 编排：
  `docker-compose.yml`
