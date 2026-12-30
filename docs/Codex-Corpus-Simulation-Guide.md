# 本地 Codex 聊天记录提取与双类 API Key 仿真测试指南

本指南说明如何在你自己的电脑上安全提取本地 Codex CLI 的真实历史回答（自动脱敏 + 不入 Git），并注入 Shoebill Gateway 的 L1 / L3 双类 API Key 仿真测试中，实现**大规模多 Key + 真实长短文本/Markdown/代码/中英文/Emoji 回答**的生产级防串台压测。

---

## 一、第一步：在本地提取并脱敏 Codex 历史回答

仓库已提供零第三方依赖的 Python 3 脚本 [`scripts/extract_codex_corpus.py`](../scripts/extract_codex_corpus.py)（兼容 macOS / Linux / Windows，Python 3.8+ 即可直接运行）。

### 1.1 默认一键提取（自动扫描 `~/.codex/sessions`）

在仓库根目录执行：

```bash
# macOS / Linux
python3 scripts/extract_codex_corpus.py --limit 500 --min-chars 30 --max-chars 3000

# Windows (PowerShell)
python scripts\extract_codex_corpus.py --limit 500 --min-chars 30 --max-chars 3000
```

脚本会默认输出到 `local-corpus/codex_replies.jsonl`（该目录已在 `.gitignore` 中忽略，**不会被 `git add` 或误推送到 GitHub**）。

### 1.2 常用可选参数

| 参数 | 默认值 | 说明 |
| --- | --- | --- |
| `--input <路径>` | `~/.codex/sessions`（优先读 `CODEX_HOME`） | 可指定自定义目录或单个 `.jsonl` 文件，支持多次传入 |
| `--include-archived` | 关闭 | 同时扫描 `~/.codex/archived_sessions` |
| `--output <路径>` | `local-corpus/codex_replies.jsonl` | 输出的 UTF-8 JSONL 语料文件路径 |
| `--limit <数量>` | `500` | 最多导出条数（按短/中/长分层采样；传 `0` 导出全部） |
| `--min-chars` / `--max-chars` | `30` / `3000` | 过滤过短回复，超长回复默认平滑截断（传 `--drop-over-max` 可改为丢弃） |

### 1.3 自动脱敏与安全检查

脚本默认启用以下脱敏规则，运行结束会打印脱敏命中统计：
- 密钥与令牌：`sb-sk-*`、`sk-*`、`ghp_*`、`github_pat_*`、`AKIA*`、`AIza*`、`xox*-*`、JWT、`Bearer <token>`、`api_key=/password=/secret=` 赋值、PEM 私钥块；
- 个人与网络信息：邮箱地址、非回环 IPv4 地址、本机用户目录路径（`/Users/<name>`、`/home/<name>`、`C:\Users\<name>`）。

> **安全提醒**：运行后建议用 `head -n 5 local-corpus/codex_replies.jsonl` 抽查几行确认没有残留私有内容；并且**始终不要将该文件提交到公开仓库**。

---

## 二、第二步：将提取出的真实语料注入仿真测试

当不传 `-Dshoebill.sim.corpus` 时，所有测试默认使用仓库内置合成数据（CI 秒跑、零依赖）。  
当你传入 `-Dshoebill.sim.corpus` 后，测试套件会自动加载你的 Codex 真实回答库，并在每条回答前拼上唯一关联指纹（如 `[CORPUS_USER#0012|key=...] ` / `[CORPUS_PROV#05] `），同时根据真实字符数估算 `completion_tokens` 参与计费和 TPM 结算。

### 2.1 L1 零中间件高速仿真（无需 MySQL / Redis / RocketMQ）

适合先快速压几十到几百把 Key，验证多块 SSE 拼接、UTF-8/Emoji/Markdown 完整无损、并发零串台与上游 Provider Key 轮询：

```bash
cd backend
mvn test \
  -Dtest=ApiKeyDualMockSimulationTest \
  -Dshoebill.sim.corpus="../local-corpus/codex_replies.jsonl" \
  -Dshoebill.sim.keyCount=64 \
  -Dshoebill.sim.providerKeyCount=16
```

- `shoebill.sim.keyCount`：捏造的**用户端 API Key** 数量（默认 `16`，可按语料数量调到 `50` / `100` / `200`）；
- `shoebill.sim.providerKeyCount`：捏造的**上游 Provider Key** 数量（默认 `6`，可调到 `12` / `24` / `50`）。

### 2.2 L3 双实例全栈真中间件生产仿真（MySQL 8 + Redis 7 + RocketMQ 5.5）

确保本地 Docker 中间件和 `backend/src/main/resources/application-local.properties` 已就绪后运行：

```bash
cd backend
mvn test \
  -Dtest=ApiKeyDualPassSimulationE2EIntegrationTest \
  -Dshoebill.it.enabled=true \
  -Dshoebill.sim.corpus="../local-corpus/codex_replies.jsonl" \
  -Dshoebill.sim.keyCount=30 \
  -Dshoebill.sim.providerKeyCount=12
```

该套件会自动拉起双网关实例（`gw-key-1:18090` + `gw-key-2:18092`）与可编程伪回答上游（`:18191`），跑完以下全量生产仿真并在 `@AfterAll` 自动清理全部测试数据：
1. **上游 Provider Key → 真实 Codex 回答字典**：`providerKeyCount` 把上游 Key 直接按收到的 `Authorization` 映射不同 Codex 回答，验证跨双实例流式/非流式轮询、热停用/删除部分 Key 后对应回答立即消失、全程零下游 `sb-sk-*` 泄漏；
2. **用户端 API Key → 真实 Codex 回答并发防串台**：`keyCount` 把真实签发的网关 Key 并发混合流式 SSE（多块吐出含中文/代码块/Emoji）与非流式打向双实例，逐字节校验 **100% 零串台、零丢块、零乱码**，并同步验证停用 Key / 删除 Key / 禁用用户 / 伪造 Key 在 `/v1/models` 和 `/v1/chat/completions` 双入口拦截；
3. **Key 全生命周期热生效 + 同用户多 Key 共享并发/额度与独立审计 + 用户换组/禁用权限联动**。

---

## 三、支持的其他语料格式

除了脚本输出的 JSONL，[`MockCorpusLoader`](../backend/src/test/java/com/shoebill/MockCorpusLoader.java) 也兼容：
- 任意含 `"reply"` / `"text"` / `"content"` 字段的 JSONL 或 JSON 数组文件；
- 纯文本文件（每行一条回答）；
- 环境变量 `SHOEBILL_SIM_CORPUS`（当未传 `-Dshoebill.sim.corpus` 时自动回退读取）。
