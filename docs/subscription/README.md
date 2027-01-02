# 订阅改造迭代索引

一轮评审对应一次完整迭代，使用独立的 `iteration-NNN/` 目录。同一轮可以包含多个议题和多次讨论，调研、评审记录、PRD、技术设计、实施计划和验收记录均随本轮归档。

| 迭代 | 主题 | 状态 | 文档 |
| --- | --- | --- | --- |
| `iteration-001` | 订阅接入、领域拆分与单次上游调用 | `SUB-001` 后端已落地；`SUB-002` 架构已确认，待实施 | [技术调研](iteration-001/Subscription-Integration-Study.md) · [评审记录](iteration-001/Subscription-Integration-Review.md) · [SUB-002 调用契约与凭证刷新](iteration-001/Subscription-Integration-Review.md#sub-002) · [现行 MVP PRD](../MVP-PRD-v0.7.md) |

启动下一轮评审时，按顺序新建目录并更新索引。跨迭代调整已有决策时，在新一轮评审记录中链接原议题，说明变更原因和替代方案，保留原迭代记录。
