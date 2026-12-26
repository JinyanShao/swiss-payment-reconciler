# swiss-payment-reconciler 并发可靠性修复与 PostgreSQL 16 矩阵验证报告

- **分支**：`fix/concurrency-reliability`（独立临时工作树 `/Users/jinyanshao/Developer/_worktrees/reconciler-concurrency-lab`，基于 `2e4293f`，未推送、未合并、未部署，原工作树完全未动）
- **验证数据库**：隔离 PostgreSQL **16.16**（`127.0.0.1:55433/reconciler_lab16`，与 `TestcontainersConfiguration` `postgres:16-alpine` 同主版本）
- **原始数据（已保留）**：
  - 修复前 PG14 基线：`/Users/jinyanshao/.gemini/antigravity/brain/e5afaaeb-80be-4f3a-86ae-632151247b72/scratch/lab_metrics.jsonl`
  - 修复后 PG16 矩阵（49 行）：`/Users/jinyanshao/.gemini/antigravity/brain/e5afaaeb-80be-4f3a-86ae-632151247b72/scratch/pg16_after_metrics.jsonl`

## 一、修复清单

1. **原子抢占 `FAILED` 批次 + 杜绝重传重复计数**
   - `ImportBatchRepositoryPort` / `SpringDataImportBatchRepository` / `ImportBatchJpaAdapter` 新增原子 CAS 更新：`UPDATE ImportBatchJpaEntity b SET b.status = 'IN_PROGRESS' WHERE b.id = :id AND b.status = 'FAILED'`（`@Modifying(clearAutomatically = true, flushAutomatically = true)` + `@Transactional`）。
   - `ReconciliationApplicationService.importAndReconcile` 改为**先解析 XML，再执行 CAS 抢占**，避免非法 XML 将 `FAILED` 批次卡死在 `IN_PROGRESS`；抢占失败时重查状态，若已 `COMPLETED` 返回幂等 replay，否则抛 `409 DuplicateResourceException`。
   - `ReconciliationTransactionProcessor.SingleTransactionOutcome` 新增 `alreadyProcessedInSameBatch`；重跑 `FAILED` 批次时清零计数并全量重算，同批次已入库交易仍计入 `processed_entries`、跨批次交易计入 `duplicate_entries`，保证 `processed + duplicate == total_entries`。
2. **拆分乐观锁指标（消除“226 次重试”误计）**
   - 原逻辑在 `if (attempt >= maxOptimisticLockRetries)` 之前就递增 `reconciler.optimistic_lock.retries`，把终局耗尽异常也计作重试。
   - **数学解释（PG14 N=50 案例）**：`10` 笔成功（26 次冲突）+ `40` 笔耗尽（`40 × 5 = 200` 次冲突）= **`226` 次总冲突**，其中真正发生的重试仅 **`186` 次**，`40` 次是耗尽失败。
   - 现严格拆分为：`reconciler.optimistic_lock.conflicts`、`reconciler.optimistic_lock.retries`、`reconciler.optimistic_lock.exhausted`，恒满足 **`conflicts == retries + exhausted`**。
   - `application.yml` 补充注释说明 `optimistic-lock-max-retries: 5` 为总尝试上限（1 首次 + 4 重试）。
3. **人工分配并发冲突业务预期核定（不盲目重试）**
   - 同一暂挂分配多张发票（7A）：`409` 为合法防双花拒绝，严禁自动重试。
   - 多笔暂挂或自动核销与人工分配同时打向同一发票（7B / 7C）：人工端保持 fail-fast `409`（资金安全滞留 `1090` 暂挂账户，由财务员基于最新发票状态/是否已取消或超付二次确认），自动核销端执行有限重试。已补注释说明此有意安全设计。
4. **测试升级与回归覆盖**
   - `SwissPaymentReconcilerIntegrationTest.concurrentPartialPaymentsPreserveZeroLostUpdates` 加入 `InvoiceRepositoryPort.findByReference` 读取屏障，并显式断言 `conflicts >= 1`、`retries >= 1`、`exhausted == 0` 及 `conflicts == retries + exhausted`。
   - `ReconciliationApplicationServiceTest` 增补指标三分法断言、同批次顺序恢复不重复计数断言及 CAS 抢占失败 `409` 断言。
   - 新增由 `-Dpg16.lab=true` 控制的 `Pg16MatrixPool10Test`、`Pg16MatrixPool60Test`、`Pg16MatrixNoRetryControlTest`（不破坏常规 CI `./mvnw test`）。

## 二、修复前后对比（PostgreSQL 16.16，3 轮均值）

### A. 并发缺陷修复前后
| 场景 | 修复前（PG14） | 修复后（PG16，3 轮全过） |
| :--- | :--- | :--- |
| EXP6B 并发重传 `FAILED` 批次 | N=2：`200:2`，**`processed=0, duplicate=1`**（统计被覆盖） | N=10：**`200:1, 409:9`**，**`processed=1, duplicate=0`**，账本平衡 |
| EXP6C 顺序重传 2 笔 `FAILED` 批次（TX1 已入库） | 代码逻辑会导致 `processed=2, duplicate=1`（合计 3 > 2） | **`processed=2, duplicate=0`**（合计 2 == total） |
| EXP7C 强制屏障：自动 vs 人工同发票 | 未触发重叠（`retries=0`） | 3 轮全撞上：2 轮自动先提交（人工 `409`、`1090=400.00` 安全滞留）；1 轮人工先提交（自动重试 1 次后 `200`、发票 `PAID 1000.00`） |

### B. 隔离连接池与屏障变量（PG16.16，3 轮/格，全部 `sqlBalanced=true`）
| 配置 | 并发 N | 成功数（3 轮） | 平均成功率 | 冲突 (`conflicts`) | 真实重试 (`retries`) | 耗尽 (`exhausted`) |
| :--- | ---: | :--- | ---: | :--- | :--- | :--- |
| **对照 `maxAttempts=1`, pool=60, 屏障** | 2 / 10 / 50 | `1` / `1` / `1` | 50% / 10% / 2% | 1 / 9 / 49 | 0 / 0 / 0 | 1 / 9 / 49 |
| `maxAttempts=5`, **pool=10**, 无屏障 | 2 | 2, 2, 2 | **100%** | 1, 1, 1 | 1, 1, 1 | 0, 0, 0 |
| `maxAttempts=5`, **pool=10**, 无屏障 | 10 | 10, 10, 10 | **100%** | 22, 19, 23 | 22, 19, 23 | 0, 0, 0 |
| `maxAttempts=5`, **pool=10**, 屏障 | 10 | 10, 10, 10 | **100%** | 21, 26, 20 | 21, 26, 20 | 0, 0, 0 |
| `maxAttempts=5`, **pool=10**, 无屏障 | 50 | 29, 29, 34 | **61.3%** | 167, 159, 156 | 146, 138, 140 | 21, 21, 16 |
| `maxAttempts=5`, **pool=60**, 无屏障 | 10 | 8, 8, 8 | **80.0%** | 28, 29, 27 | 26, 27, 25 | 2, 2, 2 |
| `maxAttempts=5`, **pool=60**, 屏障 | 10 | 8, 9, 8 | **83.3%** | 29, 26, 29 | 27, 25, 27 | 2, 1, 2 |
| `maxAttempts=5`, **pool=60**, 无屏障 | 50 | 12, 17, 18 | **31.3%** | 219, 205, 208 | 181, 172, 176 | 38, 33, 32 |
| `maxAttempts=5`, **pool=60**, 屏障 | 50 | 12, 17, 18 | **31.3%** | 221, 211, 211 | 183, 178, 179 | 38, 33, 32 |

**关键发现**：在 PG16 上，**连接池大小是比是否加屏障更强的主导变量**——`pool=60` 时无论有无屏障，`N=50` 均收敛到 **31.3%** 成功率；`pool=10` 因客观限流排队，把 `N=10` 拉升至 **100%**、`N=50` 拉升至 **61.3%**。

## 三、残余风险与未验证边界

- **热点发票高并发 Liveness 风险**：保持 `maxAttempts=5` 与 `5–75ms` 短退避，在 50 并发同发票下仍有 **38.7%（pool=10）–68.7%（pool=60）** 耗尽返回 `409`（需重传 `FAILED` 批次）；若业务真有单发票高频并发入账，后续可改为按 `invoice_id` 串行队列或 `SELECT ... FOR UPDATE`。
- **Testcontainers 实跑未执行**：本机无 Docker，`SwissPaymentReconcilerIntegrationTest` 已通过编译，但未通过 Testcontainers 跑通（已在同主版本 PG16.16 独立矩阵覆盖对应断言）。
- **单进程 MockMvc vs 真实网络**：延迟数据仅反映本地 PG16.16 + MockMvc 线程模型，不等同生产 Tomcat + 网络 RTT + 多实例部署。
- **已核定不做自动重试的 409**：`ManualResolutionApplicationService` 在与自动入账或其他人工分配撞同一发票时返回 `409`，前端/运营侧需明确提示刷新重试。
