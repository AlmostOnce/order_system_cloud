#!/usr/bin/env python3
"""清空菜单压测相关的 Redis 缓存，用于跑冷缓存轮次。

键名与 product-service 的 ProductCacheKeys 保持一致：
- product:windows:active:v4      启用窗口摘要列表
- product:menu:window:v5:*       窗口菜单正文
- product:null:menu:window:*     窗口不存在的空值标记
- product:lock:menu:window:*     菜单重建分布式锁（正常不会出现）

依赖：仅 Python 3 标准库。用 KEYS 扫描，只适合开发环境的少量键，
不要在生产或大键空间上执行。
"""

import argparse
import os
import socket

KEY_PATTERNS = (
    "product:windows:active:v4",
    "product:menu:window:v5:*",
    "product:null:menu:window:*",
    "product:lock:menu:window:*",
)


def encode_command(*parts: str) -> bytes:
    """把命令编码为 RESP 协议。"""
    chunks = [b"*", str(len(parts)).encode("ascii"), b"\r\n"]
    for part in parts:
        raw = str(part).encode("utf-8")
        chunks.extend([b"$", str(len(raw)).encode("ascii"), b"\r\n", raw, b"\r\n"])
    return b"".join(chunks)


def read_reply(reader):
    """读取一条 RESP 回复，支持状态、整数、批量字符串与数组。"""
    line = reader.readline()
    if not line:
        raise RuntimeError("Redis 连接在读取回复前关闭")
    prefix = line[:1]
    if prefix == b"+":
        return line[1:-2].decode("utf-8", "replace")
    if prefix == b"-":
        raise RuntimeError("Redis 返回错误：" + line[1:-2].decode("utf-8", "replace"))
    if prefix == b":":
        return int(line[1:-2])
    if prefix == b"$":
        size = int(line[1:-2])
        if size == -1:
            return None
        data = reader.read(size)
        if not _consume_crlf(reader):
            raise RuntimeError("批量字符串缺少结尾 CRLF")
        return data.decode("utf-8", "replace")
    if prefix == b"*":
        count = int(line[1:-2])
        if count == -1:
            return None
        return [read_reply(reader) for _ in range(count)]
    raise RuntimeError("收到非预期回复格式：" + repr(line))


def _consume_crlf(reader) -> bool:
    """消费批量字符串末尾的 CRLF。"""
    return reader.read(2) == b"\r\n"


def main() -> None:
    parser = argparse.ArgumentParser(description="清空菜单压测相关的 Redis 缓存")
    parser.add_argument("--host", default="127.0.0.1", help="Redis 地址")
    parser.add_argument("--port", type=int, default=9096, help="Redis 端口")
    parser.add_argument("--password", default=os.environ.get("REDIS_PASSWORD", "order_redis_dev_2026"),
                        help="Redis 密码，默认读 REDIS_PASSWORD")
    parser.add_argument("--dry-run", action="store_true", help="只打印将要清理的键模式")
    args = parser.parse_args()

    if args.dry_run:
        for pattern in KEY_PATTERNS:
            print(pattern)
        return

    with socket.create_connection((args.host, args.port), timeout=10) as sock:
        sock.settimeout(30)
        reader = sock.makefile("rb")
        if args.password:
            sock.sendall(encode_command("AUTH", args.password))
            read_reply(reader)

        total = 0
        for pattern in KEY_PATTERNS:
            sock.sendall(encode_command("KEYS", pattern))
            keys = read_reply(reader)
            if not keys:
                print(f"{pattern}: 0 个键")
                continue
            payload = b"".join(encode_command("DEL", key) for key in keys)
            sock.sendall(payload)
            deleted = 0
            for _ in keys:
                deleted += int(read_reply(reader))
            total += deleted
            print(f"{pattern}: 删除 {deleted} 个键")
        print(f"合计删除 {total} 个键")


if __name__ == "__main__":
    main()
