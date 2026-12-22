# pet-server

Java 17 和 Spring Boot 开发的宠物养成服务，保留历史接口、业务规则及数据库迁移。当前 Web 单机版可以独立运行。该服务不会读取浏览器里的单机存档。

这是独立维护的非官方项目，与腾讯和原游戏运营方没有隶属或合作关系。

## 构建与运行

使用 JDK 17 和 Maven 3。先运行 `mvn -v` 检查 Maven 实际使用的 Java 版本。Windows PowerShell 可使用 `mvn.cmd`。

```sh
mvn -s .mvn/central-settings.xml -gs .mvn/central-settings.xml clean package
java -jar target/pet-server-0.1.0-SNAPSHOT.jar
```

默认使用 `local` 配置，服务只监听本机。访问 http://127.0.0.1:8080/api/v1/health 检查进程是否启动。健康检查成功不代表数据库连接或联机功能可用。

IDEA 可直接导入 `pom.xml`。项目 SDK、Maven Importer 和 Runner 均选择 JDK 17。

## PostgreSQL

`postgres` 配置从环境读取以下参数。请通过本地终端或部署平台注入，避免写入仓库、命令示例或日志。

| 变量 | 内容 |
|---|---|
| `PET_DB_URL` | PostgreSQL JDBC 地址 |
| `PET_DB_USER` | 数据库账号 |
| `PET_DB_PASSWORD` | 数据库密码 |

迁移脚本位于 `src/main/resources/db/migration/`。未设置 `PET_DB_URL` 时跳过 PostgreSQL 集成测试。集成测试会写入数据，请使用独立测试库。已有数据库应在迁移前备份。

## 提交与发行

构建只需要 Java 和 Maven。仓库审查与归档工具另使用 Git、Node.js 22，分别在本机运行。

1. 运行 `git config core.hooksPath .githooks` 启用提交检查。Windows 初始化仓库时，在首次暂存后执行 `git update-index --chmod=+x .githooks/pre-commit`。
2. 暂存后执行 `node scripts/check-public.mjs`，检查 Git 暂存区的文件类型、配置和敏感值。只允许导入版本化迁移脚本，不接受数据库备份。
3. 通过测试并提交后，在干净的工作区执行 `node scripts/check-public.mjs --archive`。源码 ZIP 和校验文件生成在 `../releases/public/pet-server/`。命令仅打包当前提交，不上传文件。

## 许可证

本仓库采用 [Apache-2.0](LICENSE)。查看[第三方依赖说明](NOTICE.md)。
