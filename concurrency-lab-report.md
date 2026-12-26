# swiss-payment-reconciler 专项并发可靠性验证报告

- **验证时间**：2026-12-26
- **目标提交（独立临时工作树 detached HEAD）**：`2e4293f`（路径：`/Users/jinyanshao/Developer/_worktrees/reconciler-concurrency-lab`）
- **原工作树状态**：完全未修改（未接触原有 2 个未提交文件、未推送、未合并）
- **隔离数据库**：本地临时 PostgreSQL **14.24**（`127.0.0.1:55432/reconciler_lab`，独立 `initdb` 目录；注：项目 `TestcontainersConfiguration` 使用 `postgres:16-alpine`，本机无 Docker，存在主版本差异已如实标注）
- **原始数据文件**：`/Users/jinyanshao/.gemini/antigravity/brain/e5afaaeb-80be-4f3a-86ae-632151247b72/scratch/lab_metrics.jsonl`
- **新增实验测试（仅在临时工作树）**：
  - `src/test/java/ch/jinyanshao/reconciler/concurrency/ConcurrencyLabSupport.java`
  - `src/test/java/ch/jinyanshao/reconciler/concurrency/ConcurrencyReliabilityLabTest.java`
  - `src/test/java/ch/jinyanshao/reconciler/concurrency/ConcurrencyForced50Test.java`
  - `src/test/java/ch/jinyanshao/reconciler/concurrency/ConcurrencyNoRetryControlTest.java`
- **执行命令**：`./mvnw -q test -Dtest="ConcurrencyReliabilityLabTest,ConcurrencyForced50Test,ConcurrencyNoRetryControlTest"`（耗时 36s，退出码 0）

---

## 一、核心结论：`concurrentPartialPaymentsPreserveZeroLostUpdates` 是否真实触发冲突与重试？

- **实测结果（EXP1，连续重复 20 次）**：**20/20 次均真实触发了 1 次乐观锁冲突并执行了 1 次重试**（`perRunRetries = [1,1,...,1]`，`totalRetries = 20`，`perRunVersions = [2,2,...,2]`，`runsPassedExistingAssertions = 20/20`）。
- **但是！现有测试存在明确的“虚假通过”盲区**：
  1. 它**未断言** `reconciler.optimistic_lock.retries > 0`，仅断言 `settled.version() >= 2L`；
  2. 两笔**完全串行、零冲突**的部分支付同样会把 `version` 从 `0 → 1 → 2`；
  3. 没有使用读取屏障（barrier）保证并发事务在同一版本快照上重叠，如果未来时序变化或重试被误删而恰好串行执行，该测试仍会“绿色通过”。
- **另一处参数语义偏差**：配置项 `reconciler.concurrency.optimistic-lock-max-retries: 5` 实际实现为 **`attempt >= maxOptimisticLockRetries`（总尝试次数 = 5，即 1 次首次 + 4 次重试）**，而非字面含义的“最多重试 5 次”。

---

## 二、真实实验数据汇总（所有账本断言均逐项 SQL 核对）

> 所有实验在运行结束后均验证了 PostgreSQL `SUM(DEBIT) == SUM(CREDIT)`（`sqlBalanced=true`）、试算平衡表（`tbBalanced=true`）以及孤立批次（`orphanCompletedBatches=0`）、卡死批次（`inProgressBatches=0`）。**全部实验零丢更新、零借贷不平、零双重入账。**

### A. 并发部分支付（同一热点发票）—— 重试启用 vs 对照组禁用重试

| 实验 | 模式 | 并发 N | 连接池 | maxRetries（总尝试） | HTTP 分布 | 失败率 | 冲突/重试计数 | 耗时(ms) | 发票实收 / 应还 | FAILED 批次 | SQL 借贷平衡 |
| :--- | :--- | ---: | ---: | ---: | :--- | ---: | ---: | ---: | :--- | ---: | :--- |
| EXP3 | **对照组：禁用重试 + 读取屏障** | 2 | 60 | 1 | `200:1, 409:1` | **50%** | 1 | 85 | 10.00 / 20.00 | 1 | true |
| EXP3 | **对照组：禁用重试 + 读取屏障** | 10 | 60 | 1 | `200:1, 409:9` | **90%** | 9 | 76 | 10.00 / 100.00 | 9 | true |
| EXP3 | **对照组：禁用重试 + 读取屏障** | 50 | 60 | 1 | `200:1, 409:49` | **98%** | 49 | 1357 | 10.00 / 500.00 | 49 | true |
| EXP2B | 启用重试 + 读取屏障 | 2 | 60 | 5 | `200:2` | **0%** | 1 | 419 | 20.00 / 20.00 | 0 | true |
| EXP2B | 启用重试 + 读取屏障 | 10 | 60 | 5 | `200:8, 409:2` | **20%** | 29 | 320 | 80.00 / 100.00 | 2 | true |
| EXP2B | 启用重试 + 读取屏障 | 50 | 60 | 5 | `200:10, 409:40` | **80%** | 226 | 1004 | 100.00 / 500.00 | 40 | true |
| EXP2 | 启用重试 + 读取屏障 | 2 | 10 | 5 | `200:2` | **0%** | 1 | 64 | 200.00 / 200.00 | 0 | true |
| EXP2 | 启用重试 + 读取屏障 | 10 | 10 | 5 | `200:9, 409:1` | **10%** | 27 | 469 | 900.00 / 1000.00 | 1 | true |
| EXP4 | 启用重试（无屏障突刺） | 2 | 10 | 5 | `200:2` | **0%** | 1 | 184 | 20.00 / 20.00 | 0 | true |
| EXP4 | 启用重试（无屏障突刺） | 10 | 10 | 5 | `200:6, 409:4` | **40%** | 33 | 355 | 60.00 / 100.00 | 4 | true |
| EXP4 | 启用重试（无屏障突刺） | 50 | 10 | 5 | `200:27, 409:23` | **46%** | 165 | 1364 | 270.00 / 500.00 | 23 | true |

**关键反直觉发现**：在 `N=50` 下，默认 `pool=10` 无屏障成功率（**27/50 = 54%**）反而显著高于 `pool=60` 强制屏障（**10/50 = 20%**）。原因是 HikariCP 连接池客观上起到了“并发限流排队”作用，削弱了瞬时 50 路同版本碰撞；但即便只有 10 路连接争抢同一张热发票，5 次总尝试（退避抖动仅 `5*attempt..15*attempt ms`）仍导致 **40%–46% 请求耗尽重试并落为 `FAILED` 批次**。

### B. 重复支付、重复导入、并发人工分配与双冲正

| 实验 | 场景 | N | HTTP 分布 | 核心数据 / 异常现象 | 账本一致性 |
| :--- | :--- | ---: | :--- | :--- | :--- |
| EXP5 | 重复支付（不同 SHA-256 / 相同 `AcctSvcrRef`） | 2 / 10 / 50 | 全 `200`（2 / 10 / 50） | `bankTxCount=1`, `reconCount=1`, `duplicateEntries=1 / 9 / 49`, `paid=500.00`, `overpaid=0.00` | 全部 balanced |
| EXP6A | 重复导入（字节完全相同 SHA-256） | 2 / 10 / 50 | `200:1,409:1` / `200:1,409:9` / `200:3(含2 replay),409:47` | 全部 `batchRowCount=1`, `bankTxCount=1`, `paid=300.00` | 全部 balanced |
| **EXP6B** | **并发重试同一 `FAILED` 批次（N=2）** | 2 | **`200:2`** | **发现真实审计计数覆盖缺陷！** 账本正确（`bankTxCount=1, paid=200.00`），但 **`import_batches` 无 `@Version`**，后提交的并发线程把 `processed_entries` 从 `1` 覆盖为 `0`、`duplicate_entries` 变为 `1`！ | balanced（但批次统计失真） |
| EXP7A | 同一暂挂收款并发分配至 N 张不同发票 | 2 / 10 / 50 | `200:1,409:1` / `200:1,409:9` / `200:1,409:9,400:40` | 均仅 **1** 张发票变 `PAID`，`1090=0.00`，`leakedJpaEntity=false`（N=50 时 40 个排队线程读到已解决状态返回 400） | 全部 balanced |
| **EXP7B** | **N 笔不同暂挂收款并发分配至同一发票** | 2 / 10 | `200:1,409:1` / `200:1,409:9` | **确认缺少重试机制**：`paid=100/200`（N=2）与 `100/1000`（N=10），其余合法暂挂滞留 `1090`（100 / 900 CHF） | balanced（可用性差） |
| EXP7C | 自动导入与人工分配并发打向同一发票（N=2） | 2 | `auto:200, manual:200` | `actualAutoRetries=0`（本次无屏障未撞上临界区，**缺乏重叠冲突实证**） | balanced |
| EXP8 | 同一分录并发双冲正 | 2 / 10 | `200:1,409:1` / `200:1,409:9` | 均仅生成 **1** 条 `REVERSAL` 分录（`uq_journal_reversal_target` 生效） | 全部 balanced |

---

## 三、技术原因与改进建议

1. **热点发票并发可用性低（Safety 强、Liveness 弱）**
   - **根因**：`ReconciliationApplicationService` 使用 `@Version` 乐观锁 + 仅 4 次重试（总 5 次）+ 极短线性抖动退避（5–75 ms），在高争抢单发票时惊群耗尽重试，批次标为 `FAILED`。
   - **建议**：对热点发票冲突可引入 **指数退避 + 全抖动（Full Jitter）**、提高上限或按 `invoice_id` 做 **PostgreSQL 悲观行锁（`SELECT ... FOR UPDATE`）/ 事务内顺序排队**（适用于高频合并核销场景）；同时修正 `maxOptimisticLockRetries` 的命名或判断条件（区分初始尝试与重试次数）。
2. **`import_batches` 并发恢复 `FAILED` 批次丢失统计计数**
   - **根因**：`import_batches` 表缺少 `version` 列（无乐观锁），且从 `FAILED` 状态恢复时采用“先读后全量 save 覆盖”而无原子条件更新（`UPDATE import_batches SET status='IN_PROGRESS' WHERE id=? AND status='FAILED'`）。
   - **建议**：加原子 CAS 状态抢占 SQL（或 `@Version`），保证并发重传 `FAILED` 批次时仅有一个线程能进入恢复执行，避免 `processed_entries` / `duplicate_entries` 被写回 `0 / 1`。
3. **人工分配接口缺乏对 `invoices` 版本的重试**
   - **根因**：`ManualResolutionApplicationService.allocateSuspenseToInvoice` 未包裹重试，且在同一事务中同时争抢 `reconciliation_records` 与 `invoices`。
   - **建议**：仅当冲突发生在目标 `invoices`（而非 `reconciliation_records` 已解决）时，提供有限次 `REQUIRES_NEW` 重试。
4. **测试覆盖补强**
   - 在 `concurrentPartialPaymentsPreserveZeroLostUpdates` 中增加 **读取屏障 + 显式断言 `reconciler.optimistic_lock.retries >= 1`**，杜绝串行执行导致的虚假通过。
   - 补充 `EXP7C` 的强制屏障测试，验证自动导入与人工分配在同一发票上正面相撞时的表现。

---

## 四、LinkedIn 技术动态选题建议 & 证据边界

### 值得写入 LinkedIn 的硬核实验结果（高技术信噪比）
1. **“我以为测试证明了乐观锁重试，直到我用屏障和对照组拆穿它”**：`settled.version >= 2` 在串行执行下同样通过；加上 `MeterRegistry` 计数与读取屏障，并把 `maxRetries` 设为 1 做对照，才把 **50%→0%（N=2）**、**90%→20%（N=10）**、**98%→80%（N=50）** 的失败率变化量化出来。
2. **Safety vs Liveness 实测反转**：PostgreSQL 上 50 并发撞一张热点发票，`pool=10` 成功率（54%）反而高于 `pool=60`（20%）——连接池充当了意外的限流阀，**零丢更新始终成立，但可用性在热点争抢下崩溃**。
3. **无 `@Version` 状态机的隐蔽缺陷（EXP6B）**：账本分录完全正确，但并发重传 `FAILED` 批次时 `processed_entries` 被覆盖为 `0`——“钱是对的，审计报表却是错的”。

### 目前缺乏证据、**切勿在公开文章中声称**的结论
- 不要声称“系统在 50 并发热点发票下能 100% 全部成功”——实测失败率高达 **46%（pool=10）至 80%（pool=60 屏障）**。
- 不要声称“自动核销与人工分配并发撞同一发票已通过冲突验证”——本次 EXP7C 未触发重试（`actualAutoRetries=0`）。
- 不要把本次 **PostgreSQL 14.24 + MockMvc 内存线程** 的耗时直接等同于 **PostgreSQL 16 + 真实 Tomcat/HTTP 网络 + 生产硬件** 的吞吐与延迟。
- 不要声称现有 `concurrentPartialPaymentsPreserveZeroLostUpdates` 原先是“失效的”——实测它 **20/20 次确实触发了重试**，准确表述是“**断言本身不足以防止未来退化为虚假通过**”。
