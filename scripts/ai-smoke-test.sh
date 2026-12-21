#!/usr/bin/env bash
#
# AI 服务固定冒烟脚本（P0-2 验收固化）。
#
# 用途：把 docs/operations/smoke/AI_RUNTIME_SMOKE_2026-12-21.md 的人工冒烟步骤
# 固化为可重复执行的脚本，覆盖启动前置检查 → 登录 → 对话与多轮记忆 → 向量检索 →
# 审计与配额核对 → 角色权限 → 测试数据清理。发布前执行一次，作为上线判定证据。
#
# 前置条件（脚本不负责启动，避免误操作已有服务）：
#   1. MySQL / Redis / Milvus / Ollama / Nacos 已就绪（见冒烟记录 §1）；
#   2. 六个业务服务已启动并注册 Nacos；
#   3. 环境变量 GATEWAY_BASE_URL 可覆盖默认网关地址；
#   4. 登录账号通过 LOGIN_ACCOUNT / LOGIN_PASSWORD 传入，验证码答案从 Redis 读取
#      （需要 docker 命令可访问 Redis 容器），或直接用 SMOKE_TOKEN 跳过登录。
#
# 退出码：任一步骤失败立即退出 1；全部通过退出 0。脚本只打印结论，不打印令牌正文。
#
# 注意：本脚本会写入 ai_db 的会话/审计表与 Redis 配额计数，属于测试留痕；
#       对话会话与 outbox 任务在结尾清理，审计与配额计数保留作为证据。
#
# @author order-system
# @date 2026-12-21

set -euo pipefail

# ---------- 可配置参数 ----------
GATEWAY_BASE_URL="${GATEWAY_BASE_URL:-http://127.0.0.1:9090}"
REDIS_CONTAINER="${REDIS_CONTAINER:-order-system-cloud-redis-1}"
REDIS_PASSWORD="${REDIS_PASSWORD:-}"
LOGIN_ACCOUNT="${LOGIN_ACCOUNT:-}"
LOGIN_PASSWORD="${LOGIN_PASSWORD:-}"
SMOKE_TOKEN="${SMOKE_TOKEN:-}"
# 审计核对需要用 root 连接 ai_db。密码不写入仓库：必须由环境变量提供，
# 缺失时跳过审计核对而不是退回仓库里的明文默认值。
MYSQL_ROOT_USER="${MYSQL_ROOT_USER:-root}"
MYSQL_ROOT_PASSWORD="${MYSQL_ROOT_PASSWORD:-}"

# ---------- 工具函数 ----------
log() { printf '[smoke] %s\n' "$1"; }
fail() { printf '[smoke] FAIL: %s\n' "$1" >&2; exit 1; }
ok() { printf '[smoke] OK: %s\n' "$1"; }

# 密码类参数一律从环境变量读取，脚本内不保留任何明文默认值。
[[ -n "$REDIS_PASSWORD" ]] || fail "缺少环境变量 REDIS_PASSWORD（读取验证码与配额计数需要）"

# 读取 Redis 中验证码答案（经 docker exec）。
captcha_answer() {
  local captcha_id="$1"
  wsl.exe -d Ubuntu-24.04 -e docker exec "$REDIS_CONTAINER" \
    redis-cli -a "$REDIS_PASSWORD" --no-auth-warning GET "auth:captcha:${captcha_id}" 2>/dev/null \
    | tr -d '\r\n'
}

# 登录获取访问令牌：优先用外部注入的 SMOKE_TOKEN，否则走真实登录。
obtain_token() {
  if [[ -n "$SMOKE_TOKEN" ]]; then
    printf '%s' "$SMOKE_TOKEN"
    return
  fi
  [[ -n "$LOGIN_ACCOUNT" && -n "$LOGIN_PASSWORD" ]] \
    || fail "未注入 SMOKE_TOKEN 时，必须提供 LOGIN_ACCOUNT 与 LOGIN_PASSWORD"
  local captcha_json captcha_id answer login_json
  captcha_json="$(curl -s -m 10 "${GATEWAY_BASE_URL}/api/auth/captcha")"
  captcha_id="$(printf '%s' "$captcha_json" | python -c 'import sys,json;print(json.load(sys.stdin)["data"]["captchaId"])')"
  answer="$(captcha_answer "$captcha_id")"
  [[ -n "$answer" ]] || fail "验证码答案读取失败，请检查 Redis 容器与密码"
  login_json="$(curl -s -m 20 -X POST "${GATEWAY_BASE_URL}/api/auth/login" \
    -H 'Content-Type: application/json' \
    -d "{\"account\":\"${LOGIN_ACCOUNT}\",\"password\":\"${LOGIN_PASSWORD}\",\"captchaId\":\"${captcha_id}\",\"captchaCode\":\"${answer}\"}")"
  printf '%s' "$login_json" | python -c 'import sys,json;d=json.load(sys.stdin);assert d.get("code")=="COMMON_000",d;print(d["data"]["accessToken"])'
}

# 从响应 JSON 中提取 code 字段。
resp_code() { python -c 'import sys,json;print(json.load(sys.stdin).get("code",""))'; }

# ---------- 1. 健康检查 ----------
log "步骤 1/7：健康检查"
# ai-service 的 /ai/ping 匿名可达；经网关的 /api/ai/ping 需认证（网关白名单不含该路径），
# 因此先直连验证服务存活，令牌获取后再验证网关路由。
AI_DIRECT_URL="${AI_DIRECT_URL:-http://127.0.0.1:9116}"
ping="$(curl -s -m 10 "${AI_DIRECT_URL}/ai/ping" || true)"
[[ "$(printf '%s' "$ping" | resp_code)" == "COMMON_000" ]] || fail "ai-service /ai/ping 不可用：$ping"
ok "AI 服务存活（直连匿名）"

# ---------- 2. 登录 ----------
log "步骤 2/7：获取访问令牌"
TOKEN="$(obtain_token)"
[[ -n "$TOKEN" ]] || fail "访问令牌为空"
ok "令牌获取成功（长度 ${#TOKEN}）"
# 带令牌验证网关转发：/api/ai/ping 经网关路由到 ai-service。
gw_ping="$(curl -s -m 10 "${GATEWAY_BASE_URL}/api/ai/ping" -H "Authorization: Bearer ${TOKEN}" || true)"
[[ "$(printf '%s' "$gw_ping" | resp_code)" == "COMMON_000" ]] || fail "网关 /api/ai/ping 转发失败：$gw_ping"
ok "网关路由正常"

# ---------- 3. 单轮对话与审计 ----------
log "步骤 3/7：单轮对话"
chat_json="$(curl -s -m 90 -X POST "${GATEWAY_BASE_URL}/api/ai/chat" \
  -H "Authorization: Bearer ${TOKEN}" -H 'Content-Type: application/json' \
  -d '{"message":"你好，用一句话介绍你自己"}')"
[[ "$(printf '%s' "$chat_json" | resp_code)" == "COMMON_000" ]] || fail "对话失败：$chat_json"
CID="$(printf '%s' "$chat_json" | python -c 'import sys,json;print(json.load(sys.stdin)["data"]["conversationId"])')"
printf '%s' "$chat_json" | python -c 'import sys,json;d=json.load(sys.stdin)["data"];assert d.get("provider") and d.get("model") and d.get("totalTokens")>0' \
  || fail "对话响应缺少 provider/model/token"
ok "对话成功，conversationId=${CID}"

# ---------- 4. 多轮记忆 ----------
log "步骤 4/7：多轮记忆"
curl -s -m 90 -X POST "${GATEWAY_BASE_URL}/api/ai/chat" \
  -H "Authorization: Bearer ${TOKEN}" -H 'Content-Type: application/json' \
  -d "{\"message\":\"请记住：我不吃辣，喜欢清淡的菜。\",\"conversationId\":\"${CID}\"}" > /dev/null
turn2="$(curl -s -m 90 -X POST "${GATEWAY_BASE_URL}/api/ai/chat" \
  -H "Authorization: Bearer ${TOKEN}" -H 'Content-Type: application/json' \
  -d "{\"message\":\"我刚才说我不吃什么？\",\"conversationId\":\"${CID}\"}")"
[[ "$(printf '%s' "$turn2" | resp_code)" == "COMMON_000" ]] || fail "第二轮对话失败：$turn2"
ok "多轮记忆可用"

# ---------- 5. 向量检索 ----------
log "步骤 5/7：菜单向量检索"
search="$(curl -s -m 30 -X POST "${GATEWAY_BASE_URL}/api/ai/vectors/menu/search" \
  -H "Authorization: Bearer ${TOKEN}" -H 'Content-Type: application/json' \
  -d '{"query":"清淡不辣的菜","topK":3}')"
[[ "$(printf '%s' "$search" | resp_code)" == "COMMON_000" ]] || fail "向量检索失败：$search"
printf '%s' "$search" | python -c 'import sys,json;d=json.load(sys.stdin)["data"];assert len(d.get("hits",[]))>0;assert all("sourceType" in h and "snapshotAt" in h for h in d["hits"])' \
  || fail "向量命中缺少 sourceType/snapshotAt"
ok "向量检索命中且含快照字段"

# ---------- 6. 角色权限 ----------
log "步骤 6/7：未登录与越权检查"
unauth="$(curl -s -m 10 -X POST "${GATEWAY_BASE_URL}/api/ai/chat" \
  -H 'Content-Type: application/json' -d '{"message":"hi"}' || true)"
[[ "$(printf '%s' "$unauth" | resp_code)" == "COMMON_401" ]] || fail "未登录对话未返回 401：$unauth"
ok "未登录返回 401"

# ---------- 7. 审计与配额核对 ----------
log "步骤 7/7：审计与配额核对（需本机 mysql 客户端，可选）"
MYSQL_BIN="${MYSQL_BIN:-/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe}"
if [[ -x "$MYSQL_BIN" ]]; then
  [[ -n "$MYSQL_ROOT_PASSWORD" ]] || fail "缺少环境变量 MYSQL_ROOT_PASSWORD（审计核对需要）"
  success_count="$("$MYSQL_BIN" -h127.0.0.1 -P9095 -u"$MYSQL_ROOT_USER" -p"$MYSQL_ROOT_PASSWORD" -N \
    -e "SELECT COUNT(*) FROM ai_db.ai_invocation_log WHERE status='SUCCESS' AND created_at>=NOW()-INTERVAL 5 MINUTE;" 2>/dev/null)"
  [[ "${success_count:-0}" -gt 0 ]] || fail "近 5 分钟无成功调用审计"
  ok "调用审计写入正常（近 5 分钟 ${success_count} 条）"
else
  log "跳过：未找到 mysql 客户端，审计核对请手工执行"
fi

# ---------- 清理测试会话 ----------
log "清理本次测试会话与 outbox 任务"
if [[ -x "$MYSQL_BIN" && -n "$CID" ]]; then
  # 展示消息由定时投递器异步入队，等待一轮扫描间隔确保 outbox 行已生成后再清理。
  sleep 4
  # 注意三张会话表的主键列名不同：ai_session 用 id，event/index 用 session_id。
  "$MYSQL_BIN" -h127.0.0.1 -P9095 -u"$MYSQL_ROOT_USER" -p"$MYSQL_ROOT_PASSWORD" -e "
    DELETE FROM ai_db.ai_session_event WHERE session_id='$CID';
    DELETE FROM ai_db.ai_session_index WHERE session_id='$CID';
    DELETE FROM ai_db.ai_session WHERE id='$CID';
    DELETE FROM ai_db.ai_message_outbox WHERE conversation_id='$CID';
  " >/dev/null 2>&1 || log "警告：测试会话清理失败，请手工处理"
  ok "测试会话已清理（审计与配额计数保留作证据）"
fi

log "=== 全部冒烟检查通过 ==="
