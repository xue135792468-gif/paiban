# 接手说明（HANDOFF）

## 当前状态（2026-12-03）

- 钉钉双通讯录同步（内部教职工预演收口 + 家校通讯录只读预演/确认）已完成开发、双轴 `/code-review` 与全量门禁验收。代码位于分支 `feat/dingtalk-dual-directory-sync`，待合入 `main`。
  - 正式规格见 [dingtalk-dual-directory-sync/spec.md](dingtalk-dual-directory-sync/spec.md)，交付记录与唯一实测统计见 [05-e2e-verification-map-and-acceptance.md](dingtalk-dual-directory-sync/issues/05-e2e-verification-map-and-acceptance.md#delivery-record)。
  - 新增可空增量迁移 `V69__dingtalk_home_school_external_ids.sql`（`grade`/`admin_class` 的 `dingtalk_dept_id` + 学期内唯一索引），已通过 H2 2.3/PostgreSQL 兼容门禁；双向门/单向门说明见交付记录。
  - 真实钉钉家校权限与工作通知未在 CI 验证（E2E 使用 fake 客户端）；部署后需由超级管理员用设置页「发送测试通知」与「预演家校通讯录」实测。
- **旧状态（2026-12-01）**：

## 当前状态（2026-12-01）

- 第 1 期排课流程总控台、导航精简与双工作表任课表已完成开发、双轴 `/code-review` 与全量门禁验收。代码位于分支 `feat/scheduling-pipeline-phase1`，待合入 `main`。
  - 正式规格见 [scheduling-pipeline-phase1/spec.md](scheduling-pipeline-phase1/spec.md)，交付记录见 [06-e2e-regression-verification-map-and-acceptance.md](scheduling-pipeline-phase1/issues/06-e2e-regression-verification-map-and-acceptance.md#delivery-record)。按 `docs/agents/issue-tracker.md` 约定，实测数据只保留在该交付记录中，不在此重复。
  - 因为 `main` 分支已占用 `V60` 至 `V67`，本次占位教师布尔列迁移顺延为 `V68__teacher_placeholder_flag.sql`，Flyway 版本推进至 v68。本次保留 `onboarding_progress` 表，不删表。布局设置键 `ui.pipeline.layout` 直接存入 `app_setting`，不新增数据库迁移。
- 课程固排、固定活动占位与 AI 约束上下文锚定已完成开发与全量门禁验收，已合入 `main`（`a5c15f48`）。
  - 正式规格与交付记录见 [ai-constraint-grounding/spec.md](ai-constraint-grounding/spec.md) 与 [06-golden-eval-corpus-and-acceptance.md](ai-constraint-grounding/issues/06-golden-eval-corpus-and-acceptance.md#delivery-record)。按 `docs/agents/issue-tracker.md` 约定，实测数据集中保留在该交付记录，不在此重复。
- **第二波 UX 改造已合并 `main`（[PR #36](https://github.com/xue135792468-gif/paiban/pull/36)，合并提交 `5deccb1e`），尚未部署生产。**
- 交付摘要与验收证据见 [qa-ux-wave2/spec.md](qa-ux-wave2/spec.md) 与 [qa-ux-wave2/acceptance-report.md](qa-ux-wave2/acceptance-report.md)（按 `docs/agents/issue-tracker.md` 约定，验收统计数字只在报告保留，不在此重复）。
- **改动边界**：纯前端表示层与页面状态编排，未改后端求解器、数据库迁移（Flyway 保持 **v59**）或 REST 契约；整合时保留主分支的任课表、钉钉连接测试与通知发送记录。

## 线上基线与部署红线

- **部署跑册**：见 [docs/runbooks/deploy.md](../docs/runbooks/deploy.md)；动手前先全量备份数据库（`pg_dump | gzip > ~/backups/paiban/paiban-<UTC>.sql.gz`），远程命令合并为单次 SSH，长构建放后台。
- **Nginx 端口核对**：服务器曾因本地 override 导致 `up -d` 后映射变成 `18080/18443` 引发公网 502，每次重建后务必先查 `docker port paiban-nginx-1` 确认为 `80/443`。
- **单用户安装包**：`scripts/install.sh` 与 `scripts/package-single-user.sh` 已落盘，但本机无 Docker，**尚未在真实 Linux + Docker 上端到端验证**，首次异地交付前需先在临时 VPS 演练。
- **历史调代数据**：服务器历史旧格式调代记录为 0；如未来遇到存量旧格式转换，须先跑预检并完成教务签字后再执行。

## 已知待办与后续项

1. **发布上线**：按 `docs/runbooks/deploy.md` 将 `main`（`5deccb1e` 及之后的护栏更新）部署到生产。
2. **修复已观察到的 CI 偶发抖动（其中第 1 项已在 `feat/ai-constraint-grounding` 修复）**：
   - 调代审批 E2E（已修复）：在 `feat/ai-constraint-grounding` 将 `substitution-approval.spec.ts` 的 toast 断言收紧为 `.el-message__content` 最新消息。
   - 后端集成测试 `AiImportIntegrationTest.mappingRejectsATargetOfTheWrongType`（偶发 200 vs 400）。
   - 后端并发测试 `SubstitutionApprovalConcurrencyTest.concurrentApproveAndRejectOverHttpLeaveExactlyOneDecision`。
3. **非阻塞历史复审后续**：
   - [phase10-dingtalk-org-sync/issues/03-review-follow-ups.md](phase10-dingtalk-org-sync/issues/03-review-follow-ups.md)（`ready-for-agent`）
   - [rule-groups/review-fixes.md](rule-groups/review-fixes.md)（Hark P2 建议）
   - [dingtalk-multiuser/issues/09-temporary-cache-cleanup.md](dingtalk-multiuser/issues/09-temporary-cache-cleanup.md)（保留工作区说明）

## 历史归档

- 2026-10-25 ~ 2026-11-15 的详细版本日志、迁移演进与历次部署回执已完整归档至 [HANDOFF-archive.md](HANDOFF-archive.md)。
