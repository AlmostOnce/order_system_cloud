"""在独立测试环境执行 AI 功能冒烟，输出不含令牌和对话正文的 JSON 结果。"""

import json
import os
import time
import urllib.request
from pathlib import Path


def main():
    """验证普通对话、流式回答和反馈汇总前的赞踩更新，失败时返回非零状态。"""
    base = os.environ.get("AI_SMOKE_BASE_URL", "").rstrip("/")
    token = os.environ.get("AI_SMOKE_TOKEN", "")
    report = {"checks": [], "success": False}
    path = Path(os.environ.get("AI_SMOKE_REPORT", "artifacts/ai-smoke.json"))

    def request(route, body=None, access_token=None):
        """使用测试环境已有令牌请求统一接口，错误正文不写入报告。"""
        headers = {"Authorization": "Bearer " + (access_token or token)}
        if body is not None:
            headers["Content-Type"] = "application/json"
        data = json.dumps(body, ensure_ascii=False).encode() if body is not None else None
        return urllib.request.urlopen(urllib.request.Request(base + route, data=data, headers=headers), timeout=140)

    def check(name, action):
        """记录检查耗时和结果，失败立即终止后续写操作。"""
        start = time.monotonic()
        try:
            result = action()
        except Exception as exc:
            report["checks"].append({"name": name, "ok": False, "errorType": type(exc).__name__})
            raise
        report["checks"].append({"name": name, "ok": True, "durationMs": int((time.monotonic() - start) * 1000)})
        return result

    def json_call(route, body=None, access_token=None):
        """解析统一响应，业务失败按检查失败处理。"""
        with request(route, body, access_token) as response:
            envelope = json.load(response)
        if envelope.get("code") != "COMMON_000":
            raise ValueError("业务响应失败")
        return envelope.get("data")

    def stream():
        """读取 SSE 事件，要求先有正文增量且最终收到完成事件。"""
        with request("/api/ai/chat/stream", {"message": "请用一句话介绍点餐助手"}) as response:
            content = response.read().decode("utf-8")
        events = content.replace("\r\n", "\n").split("\n\n")
        if not any("event:delta" in event and "data:" in event for event in events):
            raise ValueError("缺少正文增量")
        if not any("event:done" in event for event in events):
            raise ValueError("缺少完成事件")

    try:
        if not base or not token:
            raise ValueError("缺少测试环境地址或令牌")
        check("gateway-ping", lambda: json_call("/api/ai/ping"))
        chat = check("chat", lambda: json_call("/api/ai/chat", {"message": "请简短介绍点餐助手"}))
        if not chat or not chat.get("answer") or not chat.get("invocationId"):
            raise ValueError("对话缺少回答或调用编号")
        followup = check("conversation", lambda: json_call("/api/ai/chat", {
            "message": "请继续介绍", "conversationId": chat["conversationId"]
        }))
        if not followup or followup.get("conversationId") != chat["conversationId"]:
            raise ValueError("会话标识不一致")
        vectors = check("menu-vector", lambda: json_call("/api/ai/vectors/menu/search", {
            "query": "清淡菜品", "topK": 3
        }))
        if not isinstance(vectors.get("hits"), list):
            raise ValueError("向量响应缺少候选列表")
        check("stream", stream)
        invocation = chat["invocationId"]
        first = check("like", lambda: json_call("/api/ai/feedback", {"invocationId": invocation, "rating": 1}))
        repeated = check("repeat", lambda: json_call("/api/ai/feedback", {"invocationId": invocation, "rating": 1}))
        changed = check("dislike", lambda: json_call("/api/ai/feedback",
                                                       {"invocationId": invocation, "rating": -1, "reason": "自动化验证"}))
        if not first or first.get("id") != repeated.get("id") or first.get("id") != changed.get("id"):
            raise ValueError("反馈记录未保持幂等")
        admin_token = os.environ.get("AI_SMOKE_ADMIN_TOKEN", "")
        if admin_token:
            summary = check("feedback-summary", lambda: json_call(
                "/api/ai/admin/feedback/summary?days=7", access_token=admin_token))
            if not isinstance(summary.get("items"), list):
                raise ValueError("反馈汇总响应无效")
        else:
            report["checks"].append({"name": "feedback-summary", "skipped": True})
        report["success"] = True
    except Exception as exc:
        report["errorType"] = type(exc).__name__
    finally:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print(json.dumps(report, ensure_ascii=False))
    return 0 if report["success"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
