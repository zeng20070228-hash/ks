# 教室管理信息系统（ks）

基于 Spring Boot + Thymeleaf + MySQL 的教室管理 Web 系统，支持教室、排课、预约（带锁定与候补）、基础数据管理及登录注册。

## 功能模块

- **登录 / 注册**：壁纸毛玻璃登录页，表单校验与提交状态反馈；第一个注册的账号自动成为管理员。
- **教室管理**：教室信息增删改查、类型/状态筛选。
- **教室安排**：按周查看教室占用情况，空闲时段可直接发起预约。
- **排课管理**：排课记录维护，含冲突检测。
- **预约管理**：申请预约 → 管理员审批；**批准后锁定**该「教室 + 日期 + 大节」，冲突申请自动进入候补队列，取消/释放后按排队顺序递补。
- **基础数据**：教师、课程、班级、设备管理。

## 技术栈

- Java 21、Spring Boot 4.2.0（Spring MVC、Thymeleaf、Spring JDBC）
- MySQL 8.0（存储过程、触发器、视图、事件）
- Maven（项目自带 Maven Wrapper）

## 目录结构

```
ks/
├─ src/main/java/com/example/ks/       Java 源码（controller / dao / config / util）
├─ src/main/resources/
│  ├─ templates/                       Thymeleaf 页面模板
│  ├─ static/                          样式、脚本、图片
│  └─ application.yml                  端口与数据库配置
├─ src/test/                           测试
├─ sql/
│  ├─ init.sql                         全新安装：建库、表、视图、过程、触发器、演示数据
│  ├─ upgrade_20261216.sql             旧库增量升级（基础数据模块）
│  └─ upgrade_20261218_reservation_lock.sql  旧库增量升级（预约锁定与候补）
├─ pom.xml
└─ mvnw / mvnw.cmd
```

## 运行环境

- JDK 21（必须，`pom.xml` 中 `java.version=21`）
- MySQL 8.0 及以上
- Maven 3.9+（或直接使用项目自带的 `mvnw`；也可用 IntelliJ IDEA 打开自动下载依赖）

## 启动步骤

### 1. 导入数据库

确保 MySQL 已启动，在项目根目录执行（会创建 `ks` 库并重建全部表）：

```bash
mysql --default-character-set=utf8mb4 -uroot -p < sql/init.sql
```

> 注意：
> - `init.sql` 会先 `DROP` 再建表，**仅用于全新安装**；已有数据的库请勿执行，改用 `sql/upgrade_*.sql`。
> - 脚本末尾会创建两个演示用数据库账号 `ks_app`、`ks_ro`（密码写在脚本里），如不需要可删除对应语句或自行改密码。

### 2. 修改数据库连接

编辑 `src/main/resources/application.yml`，把 `username` / `password` 改成你本机 MySQL 的账号密码（也可以不改文件，通过环境变量 `DB_USERNAME` / `DB_PASSWORD` 覆盖）：

```yaml
spring:
  datasource:
    url: jdbc:mysql://localhost:3306/ks?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true
    username: ${DB_USERNAME:root}
    password: ${DB_PASSWORD:123456}   # 默认 123456，改成你自己的 MySQL 密码
```

### 3. 启动项目

任选一种：

- **IDEA**：用 IntelliJ IDEA 打开项目，等待 Maven 依赖下载完成，运行 `com.example.ks.KsApplication`。
- **命令行（Windows）**：

  ```bat
  mvnw.cmd spring-boot:run
  ```

- **命令行（macOS / Linux）**：

  ```bash
  ./mvnw spring-boot:run
  ```

> 首次使用 `mvnw` 会自动下载 Maven，耗时取决于网络；也可改用本机已安装的 `mvn spring-boot:run`。

启动后访问：<http://localhost:8081>

### 4. 首次登录

系统不预置登录账号。打开 <http://localhost:8081/register> 注册：

- **第一个注册的账号自动成为管理员（ADMIN）**，可审批预约、维护全部数据；
- 之后注册的账号为教师（TEACHER）。

演示数据中审批人显示 `admin` 属于历史记录，不影响使用。

## 常见问题

- **端口被占用**：修改 `application.yml` 中 `server.port`，或启动时加 `--server.port=8082`。
- **数据库连接失败**：确认 MySQL 已启动、`ks` 库已导入、`application.yml` 中密码正确；MySQL 8 的 `caching_sha2_password` 已由 URL 中的 `allowPublicKeyRetrieval=true` 兼容。
- **`mvnw` 下载慢**：可改用 IDEA 内置 Maven，或在本机 Maven 的 `settings.xml` 配置国内镜像。
- **Java 版本报错**：确认 `java -version` 为 21。
- **旧数据库升级**：按顺序执行 `sql/upgrade_20261216.sql`、`sql/upgrade_20261218_reservation_lock.sql`（均支持重复执行）。

## 安全提示

`application.yml` 与 `sql/init.sql` 中的数据库密码、演示账号密码仅用于本地演示，**公开分享或部署到服务器前请全部替换**。
