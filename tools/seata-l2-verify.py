# -*- coding: utf-8 -*-
"""Seata L2 真事务验收脚本（升级文档 §6：下单成功提交 + 异常回滚 + undo_log 检查）。

流程：
1. 从 .env 取一个 CUSTOMER 测试账号，走 auth-service 真实登录（验证码答案从 Redis 直读）。
2. 提交样：POST /orders 下单 1 份在售菜品 → 校验 orders/order_items 落库、库存扣减、
   全局事务提交后 undo_log 清空。
3. 回滚样：下单数量远超库存 → stock-service 拒绝 → 校验订单未落库、库存不变、
   全局回滚后 undo_log 清空。

只读校验 + 两条真实下单请求；回滚样不产生任何持久化副作用。
凭据全部来自仓库 .env，不在脚本内硬编码，也不在输出中打印明文密码。
"""
import json
import os
import socket
import time
import urllib.error
import urllib.request
import uuid

import pymysql

ROOT = r"E:\order_system_cloud"
AUTH_BASE = "http://127.0.0.1:9094/auth"
ORDER_BASE = "http://127.0.0.1:9091/orders"
PRODUCT_ID = 77          # 在售菜品「手撕包菜」，库存 105
WINDOW_ID = 1
RESULTS = []


def load_env():
    env = {}
    with open(os.path.join(ROOT, ".env"), "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                k, v = line.split("=", 1)
                env[k.strip()] = v.strip()
    return env


ENV = load_env()


# ---------- Redis（原生 RESP GET，避免依赖 redis-py） ----------

class MiniRedis:
    """极简 RESP 客户端，仅支持 AUTH + GET（带引号转义），满足直读验证码答案。"""

    def __init__(self, host, port, password):
        self.sock = socket.create_connection((host, port), timeout=5)
        self.sock.sendall(f"AUTH {password}\r\n".encode())
        self._read()
        self.sock.sendall(b"SELECT 0\r\n")
        self._read()

    def _read(self):
        data = self.sock.recv(65536)
        return data

    def get(self, key):
        # RESP 内联命令：key 不含空格/换行，直接文本发送。
        self.sock.sendall(f"GET {key}\r\n".encode())
        raw = b""
        while b"\r\n" not in raw:
            raw += self._read()
        line, _, rest = raw.partition(b"\r\n")
        if not line.startswith(b"$"):
            return None
        length = int(line[1:])
        if length < 0:
            return None
        while len(rest) < length + 2:
            rest += self._read()
        value = rest[:length]
        # 值可能带 JSON 序列化包装的引号，统一剥掉一层。
        text = value.decode("utf-8", errors="replace")
        if text.startswith('"') and text.endswith('"'):
            text = json.loads(text)
        return text


# ---------- HTTP ----------

def http_json(method, url, payload=None, headers=None):
    data = json.dumps(payload).encode() if payload is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return resp.status, json.loads(resp.read().decode())
    except urllib.error.HTTPError as e:
        body = e.read().decode(errors="replace")
        try:
            return e.code, json.loads(body)
        except json.JSONDecodeError:
            return e.code, {"raw": body[:300]}


def ok(body):
    """统一响应体成功判定：code 形如 COMMON_000 / ORDER_000。"""
    code = body.get("code")
    return isinstance(code, str) and code.endswith("_000")


# ---------- 数据库快照 ----------

def db_conn():
    return pymysql.connect(host="127.0.0.1", port=9095, user="root",
                           password=ENV["MYSQL_ROOT_PASSWORD"], charset="utf8mb4",
                           autocommit=True)


def snapshot(conn):
    cur = conn.cursor()
    cur.execute(
        "SELECT available_qty FROM stock_db.stock WHERE product_id=%s", (PRODUCT_ID,))
    stock = cur.fetchone()[0]
    cur.execute("SELECT COALESCE(MAX(order_id),0) FROM order_db.orders")
    max_order = cur.fetchone()[0]
    undo = {}
    for db in ("order_db", "stock_db"):
        cur.execute(f"SELECT COUNT(*) FROM {db}.undo_log")
        undo[db] = cur.fetchone()[0]
    return {"stock": stock, "max_order": max_order, "undo": undo}


def check(name, ok, detail):
    RESULTS.append((name, ok, detail))
    print(("PASS " if ok else "FAIL ") + name + " | " + detail)


def wait_undo_clean(conn, timeout=10):
    """等 AT 分支事务二阶段清理 undo_log（提交/回滚均为异步）。"""
    deadline = time.time() + timeout
    while time.time() < deadline:
        cur = conn.cursor()
        counts = []
        for db in ("order_db", "stock_db"):
            cur.execute(f"SELECT COUNT(*) FROM {db}.undo_log")
            counts.append(cur.fetchone()[0])
        if sum(counts) == 0:
            return True
        time.sleep(0.5)
    return False


# ---------- 主流程 ----------

def pick_customer_account():
    """优先用命令行传入的账号（L2 临时验证账号）；否则从 .env 挑 CUSTOMER。"""
    import sys
    if len(sys.argv) >= 3:
        return {"account": sys.argv[1], "password": sys.argv[2], "name": "cli-arg"}
    for i in range(1, 21):
        prefix = f"TEST_ACCOUNT_{i:02d}"
        if prefix + "_ROLE" in ENV and ENV[prefix + "_ROLE"] == "CUSTOMER":
            return {"account": ENV[prefix + "_EMAIL"] or ENV[prefix + "_USER_NO"],
                    "password": ENV[prefix + "_PASSWORD"],
                    "name": ENV.get(prefix + "_USERNAME", prefix)}
    return None


def login(account, password):
    status, body = http_json("GET", AUTH_BASE + "/captcha")
    assert status == 200 and ok(body), f"取验证码失败: {status} {body}"
    captcha_id = body["data"]["captchaId"]
    redis = MiniRedis("127.0.0.1", 9096, ENV["REDIS_PASSWORD"])
    answer = redis.get("auth:captcha:" + captcha_id)
    assert answer, "Redis 中未读到验证码答案"
    status, body = http_json("POST", AUTH_BASE + "/login", {
        "account": account, "password": password,
        "captchaId": captcha_id, "captchaCode": answer,
    })
    assert status == 200 and ok(body), f"登录失败: {status} {json.dumps(body, ensure_ascii=False)[:200]}"
    data = body["data"]
    return data["accessToken"], data.get("roleCode")


def place_order(token, idem_key, quantity):
    headers = {"Authorization": "Bearer " + token, "Idempotency-Key": idem_key}
    payload = {"windowId": WINDOW_ID,
               "items": [{"productId": PRODUCT_ID, "quantity": quantity}]}
    return http_json("POST", ORDER_BASE, payload, headers)


def main():
    conn = db_conn()
    account = pick_customer_account()
    assert account, ".env 中没有 CUSTOMER 测试账号"
    token, role = login(account["account"], account["password"])
    print(f"登录成功：account={account['account']} role={role}")

    # ---- 样 1：成功提交 ----
    before = snapshot(conn)
    status, body = place_order(token, str(uuid.uuid4()), 1)
    print("下单响应:", status, json.dumps(body, ensure_ascii=False)[:200])
    ok_created = status in (200, 201) and ok(body)
    check("下单成功(提交样)", ok_created, f"HTTP {status}")
    time.sleep(3)  # 等二阶段提交清理 undo_log
    after = snapshot(conn)
    new_max = after["max_order"]
    check("订单已落库", new_max > before["max_order"],
          f"max_order {before['max_order']} -> {new_max}")
    cur = conn.cursor()
    cur.execute("SELECT COUNT(*) FROM order_db.order_items WHERE order_id=%s", (new_max,))
    items = cur.fetchone()[0]
    check("订单明细已落库", ok_created and items >= 1, f"order_items={items}")
    check("库存扣减 1", after["stock"] == before["stock"] - 1,
          f"{before['stock']} -> {after['stock']}")
    undo_clean = wait_undo_clean(conn)
    check("提交后 undo_log 清空", undo_clean,
          f"order_db={after['undo']['order_db']} stock_db={after['undo']['stock_db']}(终态)")

    # ---- 样 2：库存不足回滚 ----
    rollback_before = snapshot(conn)
    status, body = place_order(token, str(uuid.uuid4()), 999999)
    print("超量下单响应:", status, json.dumps(body, ensure_ascii=False)[:200])
    check("超量下单被拒(回滚样)", status >= 400 or not ok(body),
          f"HTTP {status}")
    time.sleep(5)  # 等二阶段回滚
    rollback_after = snapshot(conn)
    cur = conn.cursor()
    cur.execute("SELECT COUNT(*) FROM order_db.orders WHERE order_id>%s",
                (rollback_before["max_order"],))
    rows = cur.fetchone()[0]
    check("回滚后订单未落库", rows == 0, f"新增订单行={rows}")
    check("回滚后库存不变", rollback_after["stock"] == rollback_before["stock"],
          f"{rollback_before['stock']} -> {rollback_after['stock']}")
    undo_clean2 = wait_undo_clean(conn)
    check("回滚后 undo_log 清空", undo_clean2,
          f"order_db={rollback_after['undo']['order_db']} stock_db={rollback_after['undo']['stock_db']}(终态)")

    conn.close()
    failed = [r for r in RESULTS if not r[1]]
    print(f"\n== L2 结论：{len(RESULTS) - len(failed)}/{len(RESULTS)} 通过 ==")
    for name, passed, _ in failed:
        print("未通过:", name)


if __name__ == "__main__":
    main()
