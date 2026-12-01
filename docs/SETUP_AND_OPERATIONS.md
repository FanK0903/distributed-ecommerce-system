# Harbor Store

COMP4348/COMP5348 Enterprise Scale Software Architecture group project, Semester 2, 2026.

Harbor Store coordinates customer orders across independent Bank, Warehouse, DeliveryCo and simulated Email services. It supports payment before dispatch, fulfilment from one or both warehouses, customer cancellation before dispatch, refunds and stock restoration, delivery loss, durable notifications and recovery after partial failure.

## Architecture

| Module / instance | Port | Database / application account | Responsibility |
| --- | --- | --- | --- |
| `store-app` | 8080 | `harbor_store` | Login, catalog, order pages, orchestration, compensation and administration |
| `bank-app` | 8081 | `harbor_bank` | Atomic payments, full refunds and durable transaction records |
| `delivery-app` | 8082 | `harbor_delivery` | Persistent four-stage delivery, loss simulation and delivery events |
| `email-app` | 8083 | `harbor_email` | Durable receipt, simulated send logs and result events |
| `warehouse-app` / A | 8084 | `harbor_warehouse_a` | Independent inventory and reservation lifecycle |
| `warehouse-app` / B | 8085 | `harbor_warehouse_b` | Independent inventory and reservation lifecycle |
| `platform-contracts` | — | — | Versioned REST/message DTOs, validation and external statuses |
| `integration-tests` | temporary | isolated test databases | Actual executable-JAR integration and failure acceptance |

The two warehouses run the same JAR with different configuration. Each application depends only on the shared contracts, owns its database and uses Spring Data JPA for business persistence. Test-only dependencies allow integration fixtures to prepare isolated data through ORM. Packages follow Controller → Service → Repository, with separate DTOs, integration adapters and messaging components.

Store uses a persistent Saga and short local transactions. It checks and reserves stock, confirms payment, arranges pickup, commits inventory and signals inventory readiness before delivery progresses. Cancellation and loss trigger persisted compensation. Bank acquires account locks in stable order, commits both balance changes with the transaction record, and links refunds to the original payment. Warehouses support idempotent reserve/commit/release/restore operations; no warehouse-to-warehouse transfers occur.

REST mutations use stable operation IDs and immutable requests. Unknown outcomes are reconciled by querying the original ID; timeouts are never treated as business rejection. Only a validated stock-query `PRODUCT_NOT_STOCKED` response counts as confirmed absence. Store, Delivery and Email use persistent Inbox/Outbox records, publisher confirms, manual acknowledgement, bounded retry and reviewable failures. Email output is a simulation log, not SMTP delivery.

## Deployment and reproducibility

### Deployment diagram

The reference deployment runs six independent Java processes and two middleware containers on one development/demo host. The browser uses Store's server-rendered pages; no separate frontend build is required.

```mermaid
flowchart TB
    Browser["Customer browser"]
    subgraph Host["Local development / demonstration host"]
        subgraph Java["Independent JDK 17 processes"]
            Store["Store :8080 (one active instance)"]
            Bank["Bank :8081"]
            Delivery["DeliveryCo :8082"]
            Email["EmailService :8083"]
            WA["Warehouse A :8084"]
            WB["Warehouse B :8085"]
        end
        subgraph PG["Docker: harbor-postgres / PostgreSQL 17 / host :5433"]
            SD[(harbor_store)]
            BD[(harbor_bank)]
            DD[(harbor_delivery)]
            ED[(harbor_email)]
            AD[(harbor_warehouse_a)]
            WD[(harbor_warehouse_b)]
        end
        Rabbit["Docker: harbor-rabbitmq / RabbitMQ 4<br/>AMQP :5672 / management :15672 / vhost harbor"]
    end
    Browser -->|HTTP, login session and CSRF| Store
    Store -->|Authenticated REST| Bank
    Store -->|Authenticated REST| WA
    Store -->|Authenticated REST| WB
    Store -->|Authenticated REST| Delivery
    Store -->|Notification commands| Rabbit
    Delivery -->|Delivery events| Rabbit
    Rabbit -->|Delivery events and notification results| Store
    Rabbit -->|Notification commands| Email
    Email -->|Notification results| Rabbit
    Store -->|JDBC| SD
    Bank -->|JDBC| BD
    Delivery -->|JDBC| DD
    Email -->|JDBC| ED
    WA -->|JDBC| AD
    WB -->|JDBC| WD
```

Each database has its own application account and `public` schema. The PostgreSQL container maps host port 5433 to container port 5432. Named Docker volumes retain database and broker data across restarts. Application HTTP ports and published middleware ports bind to loopback in this reference deployment. Tests use separate databases, random HTTP ports and temporary RabbitMQ vhosts.

### Why this topology

- Independent service processes preserve the assignment's service boundaries and let a provider stop or restart while Store remains available. Running the same Warehouse JAR twice provides genuinely separate inventories and databases without duplicating implementation.
- One database/account per instance keeps ledger, inventory, orders, delivery plans and notifications under their owning service. Sharing one PostgreSQL server reduces local setup overhead while retaining logical isolation; it does not provide infrastructure high availability.
- REST supports immediate stock, payment and delivery decisions and reconciliation by operation ID. RabbitMQ decouples delivery events and email work so an Email outage does not block order completion. Durable queues and Inbox/Outbox records support recovery and duplicate handling.
- Host Java processes make individual services easy to inspect and stop during live challenges. Containerized middleware with named volumes makes restart behavior repeatable. A single active Store instance is the supported baseline; multi-active deployment and database/broker failover are outside this topology.

### Brief run summary

1. Install JDK 17, PowerShell 7, Git and Docker Desktop with Linux containers; clone the repository and build with the Gradle Wrapper.
2. Create/start PostgreSQL and RabbitMQ, create the six database accounts/databases and the RabbitMQ application user, and prepare the private local configuration.
3. On a fresh installation, initialize Store, session, Bank, Email and Delivery schemas. Seed Store with workflow disabled, obtain its product UUIDs, then initialize both warehouse schemas with those UUIDs.
4. Start Bank, both Warehouses, Delivery and Email, then Store, in six separate terminals. Seed Bank only on its first run.
5. Check all six readiness endpoints, log in, and place an order. Use the simulation control below when a deterministic successful delivery is required.
6. Run the explicit acceptance/challenge suites against their isolated test resources. Stop application terminals with Ctrl+C and preserve middleware volumes for restart.

The following sections contain the full setup, initialization, run and verification steps. An already initialized installation starts at [Run all six instances](#run-all-six-instances) after starting its middleware; it must not repeat initial stock/balance setup.

## Requirements and build

Use JDK 17 and the checked-in Gradle Wrapper 8.14.3. Spring Boot is pinned to 3.5.16. Local helpers require PowerShell 7 and Docker Desktop using Linux containers. PostgreSQL 17 and RabbitMQ 4 are the middleware baseline. No Node.js or SMTP server is required.

The Windows commands below use **PowerShell 7**. Open a PowerShell 7 session with script execution enabled only for that process:

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass
```

If `pwsh` is not found, install PowerShell 7 or launch its installed executable before continuing. This is a prerequisite, not a project dependency downloaded by Gradle. The process option does not change the machine's execution policy. Run each later service terminal in the same way. Commands are foreground commands unless stated otherwise.

On a new checkout:

```powershell
git clone https://github.com/FanK0903/distributed-ecommerce-system.git harbor-store
Set-Location harbor-store
```

Repository access requires a GitHub account with access to this personal archive. For an existing checkout, open its root directory instead. Set `JAVA_HOME` to your installed JDK 17 directory in each terminal, then verify the runtime and build:

```powershell
$env:JAVA_HOME = Read-Host 'Absolute path to your installed JDK 17 directory'
& (Join-Path $env:JAVA_HOME 'bin/java.exe') -version
.\gradlew.bat --version
.\gradlew.bat build
```

Linux/macOS: `./gradlew build`. The first build needs internet access for the Wrapper and uncached dependencies. The build creates five independent executable JARs named `<module>-0.1.0-SNAPSHOT.jar` under each application's `build/libs/`. Default tests run without middleware; PostgreSQL, RabbitMQ and actual-JAR acceptance are explicit tasks described below.

On the prepared Windows machine only, optional local tools are `.tools/jdk-17.0.20.1+1` and `.tools/gradle-cache`. Set `JAVA_HOME` and `GRADLE_USER_HOME` to those paths in the current terminal if using them. Other machines should use their installed JDK. Run helper scripts inside the PowerShell 7 session described above, or invoke a single helper with `pwsh -NoProfile -ExecutionPolicy Bypass -File <script>` and its parameters.

## Middleware and private configuration

On an already prepared machine:

```powershell
docker start harbor-postgres harbor-rabbitmq
```

For a new machine, first start Docker Desktop in Linux-container mode and check `docker version`. In the setup terminal, choose local middleware administrator credentials through prompts:

```powershell
$pgSetupCredential = Get-Credential -Message 'Choose a new local PostgreSQL administrator username and password'
$env:POSTGRES_USER = $pgSetupCredential.UserName
$env:POSTGRES_PASSWORD = $pgSetupCredential.GetNetworkCredential().Password
$env:POSTGRES_DB = 'postgres'
$rabbitSetupCredential = Get-Credential -Message 'Choose a new local RabbitMQ administrator username and password'
$env:RABBITMQ_DEFAULT_USER = $rabbitSetupCredential.UserName
$env:RABBITMQ_DEFAULT_PASS = $rabbitSetupCredential.GetNetworkCredential().Password
$env:RABBITMQ_DEFAULT_VHOST = 'harbor'
```

Keep these administrator credentials privately. The values below initialize **new, empty** container volumes; they do not reset passwords in existing volumes. Create the dedicated containers:

```powershell
docker run -d --name harbor-postgres --label project=harbor-store -p 127.0.0.1:5433:5432 -v harbor-postgres-data:/var/lib/postgresql/data -e POSTGRES_USER -e POSTGRES_PASSWORD -e POSTGRES_DB postgres:17
docker run -d --name harbor-rabbitmq --label project=harbor-store -p 127.0.0.1:5672:5672 -p 127.0.0.1:15672:15672 -v harbor-rabbitmq-data:/var/lib/rabbitmq -e RABBITMQ_DEFAULT_USER -e RABBITMQ_DEFAULT_PASS -e RABBITMQ_DEFAULT_VHOST rabbitmq:4-management
```

After both `docker run` commands succeed, remove the setup password variables from this terminal:

```powershell
Remove-Item Env:POSTGRES_PASSWORD, Env:RABBITMQ_DEFAULT_PASS -ErrorAction SilentlyContinue
Remove-Variable pgSetupCredential, rabbitSetupCredential
```

Wait for both servers to accept connections. Check PostgreSQL with `docker exec harbor-postgres pg_isready -U <administrator> -d postgres` (replace the placeholder) and RabbitMQ with `docker exec harbor-rabbitmq rabbitmq-diagnostics -q ping`. If either is still starting, inspect `docker logs harbor-postgres` or `docker logs harbor-rabbitmq` and retry. PostgreSQL is on host port **5433**; RabbitMQ uses **5672**, with its [local management UI](http://127.0.0.1:15672) on **15672**. The helper scripts expect the container names above.

In the RabbitMQ management UI:

1. Log in using the middleware administrator chosen above.
2. Open **Admin → Users → Add a user**, choose a separate application username/password, leave management tags unset, and create the user.
3. Open that user's details. Under **Permissions**, select virtual host `harbor`, set Configure, Write and Read patterns to `.*`, and click **Set permission**. The wildcard permissions are scoped to this dedicated project vhost.
4. Put this application user's credentials, not the administrator's, in the local configuration described below. Keep the administrator for maintenance. Integration fixtures use local Docker access to create and remove their own temporary vhosts and grant this user permissions there.

Connect as your PostgreSQL administrator, for example `docker exec -it harbor-postgres psql -U <administrator> -d postgres`. On a fresh installation create six roles and their databases:

```sql
CREATE ROLE harbor_store LOGIN;
CREATE ROLE harbor_bank LOGIN;
CREATE ROLE harbor_delivery LOGIN;
CREATE ROLE harbor_email LOGIN;
CREATE ROLE harbor_warehouse_a LOGIN;
CREATE ROLE harbor_warehouse_b LOGIN;
CREATE DATABASE harbor_store OWNER harbor_store;
CREATE DATABASE harbor_bank OWNER harbor_bank;
CREATE DATABASE harbor_delivery OWNER harbor_delivery;
CREATE DATABASE harbor_email OWNER harbor_email;
CREATE DATABASE harbor_warehouse_a OWNER harbor_warehouse_a;
CREATE DATABASE harbor_warehouse_b OWNER harbor_warehouse_b;
REVOKE CONNECT ON DATABASE harbor_store FROM PUBLIC;
REVOKE CONNECT ON DATABASE harbor_bank FROM PUBLIC;
REVOKE CONNECT ON DATABASE harbor_delivery FROM PUBLIC;
REVOKE CONNECT ON DATABASE harbor_email FROM PUBLIC;
REVOKE CONNECT ON DATABASE harbor_warehouse_a FROM PUBLIC;
REVOKE CONNECT ON DATABASE harbor_warehouse_b FROM PUBLIC;
```

In that same psql session, set a password for every application role through the interactive prompts, then return to PowerShell:

```text
\password harbor_store
\password harbor_bank
\password harbor_delivery
\password harbor_email
\password harbor_warehouse_a
\password harbor_warehouse_b
\q
```

Record the chosen passwords in the private local configuration below. Owners retain access to their database. For an existing installation, inspect resources instead of recreating databases or changing ownership.

Create the private configuration only if it does not already exist:

```powershell
New-Item -ItemType Directory -Path .local -Force | Out-Null
if (-not (Test-Path -LiteralPath .local/middleware-credentials.json)) {
    Copy-Item -LiteralPath ops/middleware-credentials.example.json -Destination .local/middleware-credentials.json
}
```

Open `.local/middleware-credentials.json` in your local editor. Replace every placeholder with your six database users/passwords, RabbitMQ application credentials, vhost `harbor`, and a strong shared `internalServiceToken`. Set `demoPassword` to a local password of at least 12 characters and at most 72 UTF-8 bytes before seeding Store; alternatively provide it through `DEMO_PASSWORD`. No built-in demo login password is provided. One way to generate a local token is `[Guid]::NewGuid().ToString('N') + [Guid]::NewGuid().ToString('N')`; store its output only in this private file. Set `postgresAdminUser` to the PostgreSQL administrator chosen above; it is used only for explicit local provisioning. Applications always use their own accounts. Do not overwrite a working configuration or commit credentials. The `.local/` directory is ignored by Git and is intentionally absent from a fresh clone.

## Initialize schemas and demo data

After building, initialize the empty application databases explicitly:

```powershell
.\ops\Initialize-StoreSchema.ps1 -ConfirmDatabase harbor_store
.\ops\Initialize-StoreSessionSchema.ps1 -ConfirmDatabase harbor_store
.\ops\Initialize-EmailSchema.ps1 -ConfirmDatabase harbor_email
.\ops\Initialize-DeliverySchema.ps1 -ConfirmDatabase harbor_delivery
```

Initialize Bank using its Gradle entry point with temporary process environment values:

```powershell
$credentials = Get-Content '.local/middleware-credentials.json' -Raw | ConvertFrom-Json
$bankAccount = @($credentials.databases | Where-Object database -eq 'harbor_bank')[0]
$values = @{DB_URL='jdbc:postgresql://127.0.0.1:5433/harbor_bank'; DB_USERNAME=$bankAccount.username; DB_PASSWORD=$bankAccount.password; BANK_SCHEMA_INIT_CONFIRM='harbor_bank'}
$previous = @{}
try {
    foreach ($key in $values.Keys) {
        $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
        [Environment]::SetEnvironmentVariable($key, $values[$key], 'Process')
    }
    .\gradlew.bat :bank-app:initializeBankSchema
    if ($LASTEXITCODE -ne 0) { throw 'Bank initialization failed.' }
} finally {
    foreach ($key in $previous.Keys) { [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process') }
}
```

Normal startup validates schemas and never creates or drops tables. Initializers check database identity and refuse unexpected/partial schemas. Spring Session tables require the separate Store Session initializer. For an older Store schema, apply the matching additive `Migrate-StoreP03Schema`, `Migrate-StoreP04Schema`, `Migrate-StoreP05Schema` and `Migrate-StoreP06Schema` scripts in order, each with `-ConfirmDatabase harbor_store`. An older intake-only Email schema uses `Migrate-EmailE02Schema.ps1 -ConfirmDatabase harbor_email`. Fresh current schemas do not need historical migrations. Never resolve a mismatch by deleting business data.

Start Store once with demo seeding and workflow disabled to obtain this database's product IDs:

```powershell
$env:WORKFLOW_ENABLED = 'false'
.\ops\Start-HarborService.ps1 -Service store -SeedDemo
```

Open [the login page](http://127.0.0.1:8080/login), sign in as `customer` with the locally configured demo password, and visit `/api/v1/products`. Record the actual `id` values for SKUs `HARBOR-MUG` (AUD 12.50) and `HARBOR-NOTEBOOK` (AUD 8.00); UUIDs vary across databases. Stop Store with Ctrl+C, then run `Remove-Item Env:WORKFLOW_ENABLED -ErrorAction SilentlyContinue` in that terminal before normal startup.

Initialize both empty warehouse schemas using these actual product UUIDs:

```powershell
$mugId = '<actual Mug UUID from Store>'
$notebookId = '<actual Notebook UUID from Store>'
.\ops\Initialize-WarehouseSchema.ps1 -Instance warehouse-a -ConfirmDatabase harbor_warehouse_a -WarehouseId 00000000-0000-4000-8000-00000000000a -MugProductId $mugId -MugOnHand 4
.\ops\Initialize-WarehouseSchema.ps1 -Instance warehouse-b -ConfirmDatabase harbor_warehouse_b -WarehouseId 00000000-0000-4000-8000-00000000000b -MugProductId $mugId -MugOnHand 7 -NotebookProductId $notebookId -NotebookOnHand 3
```

Warehouse A does not stock Notebook. Initialization is not a restock/reset operation; do not rerun it with initial quantities after orders change inventory. Store demo seeding inserts only missing business keys and preserves existing credentials, prices and orders.

Start Bank with `-SeedDemo` on its first run. It inserts missing accounts `customer-account` (AUD 1000), `customer2-account` (AUD 5) and `store-account` (AUD 0). Store also seeds `customer2` with the same locally configured demo password. Subsequent seeding does not reset balances or passwords.

## Run all six instances

Start PostgreSQL and RabbitMQ first. Open six PowerShell 7 terminals as described above, set `JAVA_HOME` in each, change to the repository root, and run **one foreground command in each**, in the order shown:

```powershell
.\ops\Start-HarborService.ps1 -Service bank -SeedDemo
.\ops\Start-HarborService.ps1 -Service warehouse-a
.\ops\Start-HarborService.ps1 -Service warehouse-b
.\ops\Start-HarborService.ps1 -Service delivery
.\ops\Start-HarborService.ps1 -Service email
.\ops\Start-HarborService.ps1 -Service store
```

Omit `-SeedDemo` after the initial Bank setup. The launcher reads private credentials, sets instance-specific database/port/warehouse identity, and restores terminal environment values on exit. Stop an instance using Ctrl+C; retain middleware volumes and application data for restart.

Check `/actuator/health/readiness` on ports 8080–8085. Store, Delivery and Email require RabbitMQ; Bank and Warehouse use REST only. Startup health does not replace business acceptance.

Direct JAR/`bootRun` execution, including Linux/macOS, requires `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `SERVER_PORT`, `INSTANCE_ID`, and the same `INTERNAL_SERVICE_TOKEN` across services. Warehouse also requires its `WAREHOUSE_ID`. Messaging services use `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD`, `RABBITMQ_VIRTUAL_HOST`. Match the table above; use the application's `application.properties` for all optional overrides. Store provider URLs default to the listed local ports. HTTP binds to loopback unless `SERVER_ADDRESS` is explicitly overridden.

### First-run checks and repeat startup

From a seventh PowerShell terminal, check all services after startup:

```powershell
8080..8085 | ForEach-Object {
    $health = Invoke-RestMethod -Uri "http://127.0.0.1:$_/actuator/health/readiness" -TimeoutSec 10
    [PSCustomObject]@{ Port = $_; Status = $health.status }
}
```

All six should report `UP`. Then open [Store login](http://127.0.0.1:8080/login), sign in with the freshly seeded `customer` with the locally configured demo password account, verify Mug and Notebook are listed, and place an affordable, in-stock order with a complete address and a two-letter country code (for example, `AU`). Follow its order details to observe payment, warehouse allocation, delivery history and notification results. A normal successful run ends with delivery completed and three logistics notifications reported as sent. Email delivery is simulated: inspect the Email terminal for `EMAIL_SIMULATED_SENT` and match the notification/order identifiers.

The default delivery simulation can lose parcels. For a repeatable successful demonstration, use the authenticated simulation control in [Delivery simulation and administration](#delivery-simulation-and-administration) to set loss probability to zero and clear forced loss **before creating the order**. Automated acceptance provides isolated, repeatable success, cancellation, loss and failure scenarios without consuming the demo inventory.

For later runs, start the two existing middleware containers, start the six services without `-SeedDemo`, and repeat the readiness check. Retain the same configuration, databases and broker vhost. Skip schema initialization and warehouse seeding on an already initialized installation. Stop services with Ctrl+C; after they stop, `docker stop harbor-postgres harbor-rabbitmq` stops middleware while keeping its named volumes. After pulling changed application code, rebuild and restart the application processes to run the new JARs.

## Customer and service interfaces

Customers use `/products`, `/products/{id}`, `/orders` and `/orders/{id}`. An order contains one product type, a positive integer quantity, recipient email and delivery address/city/postcode/two-letter country code. Pages show allocations, payment/refund, delivery history and notifications. Cancellation is available while the persisted dispatch gate permits it; a late request returns conflict and does not reverse an active delivery.

With the initial inventory, Mug quantity 6 can be supplied by B, quantity 9 requires A+B, and quantity 12 exceeds combined stock. These examples each assume the initial inventory; earlier successful orders consume it. Notebook demonstrates a product stocked by only one warehouse. Use isolated acceptance tests for repeatable scenarios rather than resetting live balances/inventory.

| Interface | Purpose |
| --- | --- |
| `GET /api/v1/session` | Authenticated user and CSRF header/token |
| `GET /api/v1/products[/{id}]` | Active catalog; list supports `page` and `size` |
| `POST /api/v1/orders` | Session + CSRF + `Idempotency-Key`; returns accepted order and Location |
| `GET /api/v1/orders[/{id}]` | Customer's own orders |
| Bank `PUT/GET /internal/v1/transfers/{operationId}`, `/refunds/{operationId}` | Payment/refund execution and durable status |
| Warehouse `GET /internal/v1/stock/{productId}` | Local inventory query |
| Warehouse `PUT/GET /internal/v1/reservations/{operationId}` | Reserve/query |
| Warehouse `PUT /internal/v1/reservations/{reserveOperationId}/commit`, `/release`, `/restore` | Inventory lifecycle |
| Delivery `PUT/GET /internal/v1/deliveries/{requestId}` | Arrange/query delivery |
| Delivery `GET .../{requestId}/events?afterSequence=N` | Ordered delivery history |
| Delivery `PUT .../{requestId}/inventory-ready`, `/abort-if-unaccepted`, `/system-stop` | Guarded progression/control |

Customer APIs require login cookies and CSRF on mutations. Unknown/foreign orders return the same 404. Passwords use BCrypt; JDBC sessions survive restart. Request DTOs reject unknown fields and client-supplied prices/user IDs. Reusing the same request key and body returns the original order; changed content conflicts. Provider `/internal/v1` routes require `Authorization: Bearer <internalServiceToken>`, separately from human sessions. Exact DTOs and enum values are in `platform-contracts/src/main/java`.

RabbitMQ uses durable topic exchange `harbor.events.v1`:

| Routing key | Consumer queue |
| --- | --- |
| `delivery.stage.changed.v1` | `harbor.store.delivery.v1` |
| `notification.result.v1` | `harbor.store.notification-result.v1` |
| `notification.send.v1` | `harbor.email.send.v1` |

Consumers own their queues and retry/dead-letter handling. Three logistics notifications follow pickup, out-for-delivery and delivery; cancellation/failure notifications are separate. A simulated Email send logs its notification ID and content; durable send/results let Store display progress.

## Delivery simulation and administration

Delivery defaults to approximately five seconds per stage and 5% loss probability at each checkpoint. Persistent scheduling survives restart. To configure demonstrations, start Delivery with process variable `SIMULATION_CONTROL_ENABLED=true`, then use authenticated `GET/PUT /internal/v1/simulation` on port 8082. GET supplies the current revision; PUT requires this revision and a fresh operation UUID:

```json
{
  "operationId": "<fresh UUID>",
  "expectedRevision": 0,
  "actor": "demo-operator",
  "reason": "Repeatable successful demonstration",
  "stageDelayMs": 5000,
  "lossProbability": 0.0,
  "stageProbabilities": {},
  "forcedLossAfter": null
}
```

For a repeatable successful demo, start the Delivery terminal with the control override (use this instead of its normal startup command):

```powershell
$env:SIMULATION_CONTROL_ENABLED = 'true'
.\ops\Start-HarborService.ps1 -Service delivery
```

Once Delivery is ready, run this in a separate project-root PowerShell 7 terminal. It reads the shared token from your private file, obtains the current policy revision, and applies the zero-loss policy:

```powershell
$demoConfig = Get-Content -LiteralPath .local/middleware-credentials.json -Raw | ConvertFrom-Json
$demoHeaders = @{ Authorization = 'Bearer ' + $demoConfig.internalServiceToken }
$policyUrl = 'http://127.0.0.1:8082/internal/v1/simulation'
$currentPolicy = Invoke-RestMethod -Uri $policyUrl -Headers $demoHeaders
$policyBody = @{
    operationId = [Guid]::NewGuid().ToString()
    expectedRevision = $currentPolicy.revision
    actor = 'demo-operator'
    reason = 'Repeatable successful demonstration'
    stageDelayMs = 5000
    lossProbability = 0.0
    stageProbabilities = @{}
    forcedLossAfter = $null
} | ConvertTo-Json -Depth 4
Invoke-RestMethod -Uri $policyUrl -Method Put -Headers $demoHeaders -ContentType 'application/json' -Body $policyBody
Remove-Variable demoConfig, demoHeaders
```

Create the demonstration order after the update succeeds. A revision conflict means another update occurred: fetch the current policy and construct a new request. After the demonstration, restore the intended policy using a new operation ID and the current revision (the default loss probability is `0.05`). Then stop Delivery, remove `Env:SIMULATION_CONTROL_ENABLED` with `-ErrorAction SilentlyContinue`, and restart normally to disable further policy updates. Disabling the control endpoint alone does not reset the persisted policy.

Use the actual revision returned by GET. Set `forcedLossAfter` to `PICKED_UP` for a deterministic loss demonstration, then clear it for later orders. Policy changes affect new plans and are audited; they do not rewrite active plans. Protect the service token and disable the control override after maintenance.

Store administrator provisioning is explicit: `ops/Provision-StoreAdmin.ps1 -ConfirmDatabase harbor_store`. Its generated credentials remain in `.local/store-admin-credentials.json`. This helper expects the prepared project-local JDK/cache paths. Administrators use `/admin` diagnostics with role checks and CSRF; replay/control actions require version/idempotency checks and create audit records. Email diagnostics and audited maintenance use `ops/Get-EmailDiagnostics.ps1` and `ops/Invoke-EmailMaintenance.ps1`; inspect their parameters before execution. Never repair an uncertain payment by creating a fresh operation ID.

## Verification and failure demonstrations

The last executed baseline recorded **335 passing checks, with zero failures, errors or skips**, covering shared contracts 6, Store 138, Bank 12, Warehouse 16, Delivery 70, Email 72 and integration 21. The integration checks include eight Store/Email scenarios and thirteen actual six-instance scenarios. Default `build` alone does not run the middleware or executable-JAR suites.

With the named Docker containers and private credentials prepared, provision the explicitly disposable test databases and run:

```powershell
.\ops\Initialize-StoreTestDatabases.ps1 -ConfirmTestDatabases
.\ops\Initialize-EmailTestDatabases.ps1 -ConfirmTestDatabases
.\ops\Initialize-EmailDeliveryTestDatabases.ps1 -ConfirmTestDatabases
.\ops\Initialize-RepairTestDatabases.ps1 -ConfirmTestDatabases
.\ops\Test-Repairs.ps1
```

Test databases are separate from the six application databases and remain available for subsequent regression runs. They are not required for ordinary startup, but deleting them requires provisioning them again before middleware tests. The provisioning scripts require the private `postgresAdminUser` maintenance account and refuse unexpected owners. Applications use their own accounts. PostgreSQL tests validate fixed loopback test database names before test-only schema recreation; never substitute development database URLs. Full-system acceptance uses six dedicated databases, random loopback ports, a temporary vhost and owned process handles, and cleans up its own processes/vhost. Development balances, orders and inventory remain intact.

Optional scopes are `Test-Repairs.ps1 -ComponentsOnly` (Bank/Warehouse), `-RegressionOnly` (component and existing notification regression), and `-FullOnly` (thirteen actual six-instance scenarios). Individual helpers also include `Test-Store.ps1`, `Test-Email.ps1`, `Test-Delivery.ps1`, `Test-EmailDelivery.ps1`, `Test-Framework.ps1` and `Test-ProviderPreflight.ps1`. Health/preflight helpers do not replace end-to-end acceptance.

Full acceptance verifies single-/multi-warehouse fulfilment, absence/shortage, insufficient funds, early and late cancellation, full refunds/restoration, deterministic loss, process/session persistence, duplicate messages and both partial failures:

- **S1 — Bank commits but Store cannot obtain the result.** A test-only response proxy lets the real Bank commit, hides its response and blocks reconciliation queries. Store preserves UNKNOWN, does not dispatch or debit twice, and resumes using the original operation after queries recover. Another scenario cancels at this boundary and verifies exactly one refund.
- **S2 — Email stops while orders continue.** The Email queue is first declared durably, then the Email process stops. A real order still completes, with three PENDING notifications and broker backlog. Restarting Email drains the backlog, records simulated sends and returns results to Store.

Run `Test-Repairs.ps1 -FullOnly` to reproduce these automatically. For a manual S2 demonstration, first start Email once so its durable queue exists, stop only Email, complete an order with loss disabled, inspect pending notifications, then restart Email using the same database and broker. Do not delete the queue or change operation/message IDs.

JUnit XML and HTML are under each module's `build/test-results/` and `build/reports/tests/`. Per-scenario JSON, S1/S2 intermediate evidence and service logs are generated under `integration-tests/build/full-system-evidence/`. These are local build outputs, not source files.

## Opt-in challenge tests

Additional adversarial contracts, provider concurrency tests and actual six-instance fault-boundary scenarios are tagged `challenge`. They are excluded from the original acceptance tasks and are not included in the historical 335-check result. Strict assertions cover malformed protocols, quantity types, concurrency, cancellation and fault recovery; do not weaken them solely to obtain a green report. Order JSON requires an integer quantity token; HTML forms keep normal text-to-integer binding. Remote results and notification envelopes reject duplicate fields and trailing JSON values.

A fresh verification run on 24 October 2026 passed 207 non-middleware challenge cases, 45 provider PostgreSQL challenge cases, 78 six-instance challenge cases, and 294 default/Store/Email regression cases. All 624 executions had zero failures, errors or skipped tests. Parameterized cases and provider cases repeated against different environments count as separate executions. This run supplements the historical baseline; do not add its counts to the historical 335-check result.

After separately preparing the existing guarded test databases and middleware, the explicit entry points are:

```powershell
$ps = (Get-Command pwsh -ErrorAction Stop).Source
& $ps -NoProfile -ExecutionPolicy Bypass -File .\ops\Test-Challenges.ps1 -Scope unit -RerunTests
& $ps -NoProfile -ExecutionPolicy Bypass -File .\ops\Test-Challenges.ps1 -Scope providers -RerunTests
& $ps -NoProfile -ExecutionPolicy Bypass -File .\ops\Test-Challenges.ps1 -Scope system -RerunTests
```

`-RerunTests` forces fresh execution, including prerequisite tasks; omit it for normal Gradle caching. Add `-Offline` when dependencies are already cached. The launcher collects independent task failures with `--continue`, retains a failing exit code, and prints plain console output. The system task prints fixture/service readiness progress and individual test results; preparing six instances can take several minutes before the first test completes. Use JUnit XML for totals, and distinguish old reports, skipped cases and tasks that did not execute.

The corresponding Gradle tasks are `challengeTest`, `challengePostgresTest` and `:integration-tests:challengeSystemTest`. The system suite uses the submitted retry defaults, existing six dedicated `harbor_*_full_test` databases and a temporary RabbitMQ vhost; it does not reset development data. Provider tests use `harbor_bank_repair_test`, `harbor_warehouse_repair_test` and `harbor_delivery_test`. The launcher reads private credentials only for middleware scopes and restores process environment values. It does not provision databases or start middleware. System tests generate observations and logs under ignored `integration-tests/build/full-system-evidence/`; observation files alone are not PASS results.

## Troubleshooting and operating limits

- Schema validation errors: check the exact database/user, required explicit initialization and matching additive migration. Partial schemas require diagnosis, not reset.
- Provider 401: verify all services share the private token. Customer API 401 requires login; mutation 403 usually requires the current session CSRF token.
- Stock absence: compare actual Store product UUIDs and each warehouse's identity. An absent product differs from an unreachable warehouse or a malformed response.
- Pending operations/messages: check provider health, RabbitMQ permissions/routing and persisted diagnostic states. An HTTP timeout does not prove failure. Recovery is bounded; exhausted work requires audited operator review.
- Occupied ports: stop only your own instance or explicitly configure another deployment. Restart with the same databases to preserve orders, sessions, reservations, ledger and delivery plans.

The deployment assumes one active Store worker instance and shared local PostgreSQL/RabbitMQ servers. It demonstrates durable recovery rather than infrastructure high availability. Stock restoration after simulated delivery loss is an explicit project simulation rule. Email logs simulate delivery; a crash around external log output can repeat a log line even though persisted notification processing and results are idempotent.
