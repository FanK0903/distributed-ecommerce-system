# 分布式电商系统

**Harbor Store · Distributed E-commerce System**

一个基于 Java 17、Spring Boot、PostgreSQL 和 RabbitMQ 的课程小组项目。系统将商城、支付、仓储、配送和邮件通知拆分为独立服务，通过持久化订单工作流协调跨服务业务，并处理重复请求、服务暂时不可用、配送丢失及退款回补等情况。

本仓库是 COMP5348 小组项目的公开作品集版本。保留原项目模块、测试和代码署名；各成员贡献及引用以源码中的记录为准。

## 项目功能

### 用户登录、商品与订单

- 提供 Thymeleaf 服务端渲染页面，支持登录、商品列表、商品详情、下单、订单列表和订单详情。
- 使用 Spring Security、BCrypt 密码散列和数据库会话；写请求采用 CSRF 校验。
- 每笔订单包含一种商品、购买数量、收件邮箱与配送地址，价格由服务端读取。
- 用户只能查看自己的订单；订单页展示仓库分配、支付／退款、配送历史和通知状态。
- 使用 `Idempotency-Key` 防止重复下单：相同键和相同内容返回原订单，键相同而内容不同则返回冲突。
- 支持发货前取消订单。能否取消由持久化的发货状态判断，已经越过发货关口的订单不能直接撤销。

### 支付与退款

- Bank 服务维护账户余额、转账记录和退款记录，使用 `BigDecimal` 表示金额。
- 使用本地事务原子更新付款方、收款方余额和交易记录，并按固定顺序获取账户锁。
- 支付、退款均使用稳定的操作 ID，重复调用不会重复扣款或退款。
- 退款关联原付款，支持按操作 ID 查询最终状态。
- 网络超时或服务重启后的未知结果通过查询原操作恢复，避免将通信错误当作确定的扣款失败。

### 双仓库库存管理

- 同一 Warehouse 应用启动为 A、B 两个实例，每个实例拥有独立数据库和库存。
- 商城根据库存从单仓或双仓分配商品，并先预留库存再推进支付和配送。
- 提供预留、确认扣减、释放预留及恢复库存操作，支持幂等调用和状态查询。
- 区分确定缺货、仓库不经营某商品和库存查询失败。
- 订单取消、配送丢失时，通过补偿流程释放或恢复相应库存。

### 配送与通知

- Delivery 服务持久化配送计划和阶段进度，模拟取货、运输、派送和送达等物流过程。
- 支持配置阶段耗时、丢失概率和指定阶段丢失，用于演示成功与失败场景。
- 配送进度通过 RabbitMQ 通知商城；服务重启后可根据持久化状态继续推进。
- Email 服务异步接收通知任务，保存处理状态和发送结果，并将结果回传商城。
- 邮件发送为日志模拟，不需要 SMTP 服务，也不会实际向收件人发邮件。

### 一致性与故障恢复

- Store 使用持久化 Saga 协调库存、付款、配送以及取消后的退款／库存补偿。
- 各服务使用短本地事务，服务之间通过 REST 和消息交换协作。
- 操作 ID 和请求内容保持稳定，未知结果先查询和核对，再按允许的恢复路径推进。
- Inbox／Outbox、发布确认、手动确认、有限重试及待人工处理状态，支持消息恢复与去重。
- 管理功能提供工作流和通知诊断、受控重试及审计信息。

## 系统架构

```mermaid
flowchart LR
    U[用户浏览器] --> S[Store 商城与订单编排]
    S -->|REST| B[Bank 支付与退款]
    S -->|REST| WA[Warehouse A]
    S -->|REST| WB[Warehouse B]
    S -->|REST| D[Delivery 配送]
    S -->|通知任务| Q[RabbitMQ]
    D -->|配送事件| Q
    Q -->|配送／通知结果| S
    Q --> E[Email 模拟通知]
    E -->|通知结果| Q
    S --- SD[(Store 数据库)]
    B --- BD[(Bank 数据库)]
    WA --- AD[(A 库存数据库)]
    WB --- WD[(B 库存数据库)]
    D --- DD[(配送数据库)]
    E --- ED[(通知数据库)]
```

| 模块 | 默认端口 | 职责 |
| --- | --- | --- |
| `store-app` | 8080 | 登录、商品、订单、Saga、补偿及管理页面 |
| `bank-app` | 8081 | 账户、原子付款、退款与交易查询 |
| `delivery-app` | 8082 | 配送计划、状态推进、丢失模拟与事件发布 |
| `email-app` | 8083 | 通知接收、模拟发送与结果回传 |
| `warehouse-app` A / B | 8084 / 8085 | 独立库存与预留生命周期 |
| `platform-contracts` | — | REST DTO、消息契约、枚举和参数校验 |
| `integration-tests` | 隔离测试端口 | 实际 JAR 联调及故障验收 |

六个应用实例各用一个数据库和应用账户；本地演示中数据库可共用同一 PostgreSQL 实例。服务内采用 Controller → Service → Repository 分层，并单独组织 DTO、外部调用和消息处理。

## 典型订单流程

1. 用户登录并提交商品、数量和配送信息。
2. Store 创建订单与持久化工作流，查询并分配一个或两个仓库的库存。
3. Warehouse 预留库存，Bank 执行付款。
4. Store 安排配送、确认库存扣减，并告知 Delivery 库存已准备完成。
5. Delivery 推进物流阶段并发布事件；Store 更新订单，Email 处理对应通知。
6. 配送成功后完成订单；取消或丢失等失败场景触发退款、库存释放／恢复与结果通知。

## 技术栈

| 类别 | 使用技术 |
| --- | --- |
| 语言与构建 | Java 17、Gradle Wrapper 8.14.3 |
| 后端 | Spring Boot 3.5.16、Spring MVC、Spring Data JPA、Bean Validation |
| 页面与认证 | Thymeleaf、Spring Security、JDBC Session、CSRF |
| 数据与消息 | PostgreSQL 17、RabbitMQ 4、REST、Inbox／Outbox |
| 本地部署 | Docker 中间件、六个独立 Java 进程、PowerShell 7 辅助脚本 |
| 验证 | JUnit 5、数据库／消息集成测试、实际 JAR 故障演示 |

## 获取与构建

```bash
git clone https://github.com/FanK0903/distributed-ecommerce-system.git
cd distributed-ecommerce-system
./gradlew build
```

Windows 使用 `gradlew.bat build`。构建前安装 JDK 17；首次构建需要下载 Gradle 和依赖。默认测试不要求中间件，PostgreSQL、RabbitMQ 和实际 JAR 的验收任务需显式运行。

## 运行

完整初始化和运行命令见 **[部署、运行与故障验证手册](docs/SETUP_AND_OPERATIONS.md)**。

1. 启动 Docker Desktop，准备 PostgreSQL 与 RabbitMQ，使用专用数据库、账户及 `harbor` vhost。
2. 按 `ops/middleware-credentials.example.json` 创建本机的 `.local/middleware-credentials.json` 并填写自己设置的凭据。
3. 首次安装时，按手册初始化各服务数据库和 Store 会话表；创建商品后，将真实商品 UUID 用于两个仓库的初始化。
4. 分别启动 Bank、Warehouse A、Warehouse B、Delivery、Email 和 Store。
5. 检查六个 `/actuator/health/readiness` 接口，然后访问 `http://127.0.0.1:8080/login`。
6. 首次初始化的演示账号为 `customer` 和 `customer2`。启用演示数据前，在私有配置中填写 `demoPassword` 或设置环境变量 `DEMO_PASSWORD`（至少 12 个字符，最多 72 个 UTF-8 字节）。仓库没有默认登录密码；以后重复初始化也不会重置已有密码。

`ops/` 的运维命令主要面向 Windows PowerShell 7；macOS／Linux 可以构建 Java 应用，启动参数需要依照手册和各服务配置设置。后续启动应复用已有数据库，不重复执行库存或余额初始化。

## 验证与边界

- 可验证正常购买、跨仓分配、余额不足、取消、配送丢失、服务停机恢复及重复请求等场景；具体任务和前提见运行手册。
- 当前部署以单个活跃 Store 实例为基线，未实现数据库和消息代理的基础设施高可用。
- 银行、配送和邮件均为课程项目中的服务与模拟功能，不对接真实银行或物流服务。
- 每单一种商品；项目没有额外实现多商品购物车、真实邮件投递或生产环境部署。
- 公开版将演示密码改为运行时配置，其他业务流程保留原实现；详细验证范围见 [上传验证记录](docs/PUBLICATION_VALIDATION.md)。

## 仓库内容

保留完整业务源码、共享契约、测试、Gradle Wrapper、运维脚本和示例配置。实际凭据、IDE 配置、依赖缓存、构建产物和课程题目文件不属于仓库内容。

## 公开版本与数据边界

本仓库供简历与代码审阅使用。提交作者使用 GitHub 用户名和匿名邮箱；本机凭据、私钥、真实连接配置与运行数据不进入版本控制。源码中的 `127.0.0.1`、示例端口、`example.test` 邮箱和数据库示例名称用于本地运行与测试。项目来源与团队引用记录保留，未额外授予第三方材料开源许可。
