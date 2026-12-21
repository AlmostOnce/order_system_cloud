# AI 功能冒烟

工作流 `.github/workflows/ai-smoke.yml` 支持手动触发，以及 main、master 上相关文件变更后触发。运行器需要能够访问独立测试环境的网关，且带有 `self-hosted` 和 `ai-smoke` 标签。

## 配置

- 仓库变量 `AI_SMOKE_BASE_URL` 填网关根地址，例如 `http://127.0.0.1:9090`。
- 仓库密钥 `AI_SMOKE_TOKEN` 填测试学生的有效访问令牌。
- 仓库密钥 `AI_SMOKE_ADMIN_TOKEN` 可选，用于检查反馈汇总。缺失时报告标记跳过。
- 测试环境需有 AI 服务、商品服务、数据库、模型及向量服务。对话与评价会写入测试库，并消耗模型额度。

## 结果

脚本验证网关探活、对话与会话延续、菜单向量检索、SSE 增量及完成事件、赞踩与重复提交。报告记录每项结果和耗时，失败时脚本返回非零状态。工作流即使失败也尝试上传报告，保留 30 天。

本地可设置相同环境变量后执行 `python scripts/ai-ci-smoke.py`。报告默认写入 `artifacts/ai-smoke.json`。脚本不输出令牌或回答正文。部署前需确认目标为独立测试环境，令牌有效期覆盖本次执行。

## 流式对话

`POST /ai/chat/stream` 接收与 `POST /ai/chat` 相同的请求。SSE 的 `delta` 事件携带 `text`，`done` 事件携带完整对话响应，`error` 表示本轮未完成。客户端仅在完成后使用 `invocationId` 提交评价。

已输出正文后不再切换模型重试，避免混合两次回答。Nginx 的流式路径关闭响应缓冲。uni-app x 的分片接收需要支持 `onChunkReceived` 的平台版本，具体兼容性见 [DCloud 请求文档](https://doc.dcloud.net.cn/uni-app-x/api/request.html)。
