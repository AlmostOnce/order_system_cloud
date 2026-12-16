#!/usr/bin/env python3
"""为登录压测预置图片验证码答案。

登录接口强制要求 captchaId + captchaCode，答案只存在于 Redis 的
auth:captcha:<captchaId> 键中，且校验时 GETDEL 一次性消费；图片答案无法在
JMeter 中直接识别。本脚本按与 auth-service 相同的格式预置答案，并输出
captcha.csv 供 JMeter 的 CSV Data Set 逐行读取。

只用于本地/开发压测环境。预置的答案等同于绕过图片识别，不绕过验证码校验
本身：每次登录仍会执行真实的 Redis GETDEL 与大小写无关比对。

依赖：仅 Python 3 标准库，不需要 redis-cli 或 redis-py。
"""

import argparse
import csv
import os
import random
import socket
import uuid

# 与 CaptchaServiceImpl.CHARACTER_POOL 保持一致，避免生成服务不可能产出的字符。
CHARACTER_POOL = "23456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
CAPTCHA_KEY_PREFIX = "auth:captcha:"


def encode_command(*parts: str) -> bytes:
    """把命令编码为 RESP 协议，字符串按 UTF-8 字节发送。"""
    chunks = [b"*", str(len(parts)).encode("ascii"), b"\r\n"]
    for part in parts:
        raw = str(part).encode("utf-8")
        chunks.extend([b"$", str(len(raw)).encode("ascii"), b"\r\n", raw, b"\r\n"])
    return b"".join(chunks)


def read_reply(reader) -> str:
    """读取一条 Redis 简单回复；错误回复直接转成异常。"""
    line = reader.readline()
    if not line:
        raise RuntimeError("Redis 连接在读取回复前关闭")
    if line.startswith(b"+"):
        return line[1:-2].decode("utf-8", "replace")
    if line.startswith(b"-"):
        raise RuntimeError("Redis 返回错误：" + line[1:-2].decode("utf-8", "replace"))
    raise RuntimeError("收到非预期回复格式：" + repr(line))


def build_pairs(count: int, length: int):
    """生成 (captchaId, captchaCode) 列表；答案按服务实现统一存小写。"""
    pairs = []
    for _ in range(count):
        captcha_id = uuid.uuid4().hex
        answer = "".join(random.choice(CHARACTER_POOL) for _ in range(length))
        pairs.append((captcha_id, answer.lower()))
    return pairs


def seed(pairs, host: str, port: int, password: str, ttl: int) -> None:
    """通过原生 socket 批量执行 SETEX，使用管道减少往返次数。"""
    with socket.create_connection((host, port), timeout=10) as sock:
        sock.settimeout(30)
        reader = sock.makefile("rb")
        if password:
            sock.sendall(encode_command("AUTH", password))
            read_reply(reader)

        chunk_size = 500
        for start in range(0, len(pairs), chunk_size):
            chunk = pairs[start:start + chunk_size]
            payload = b"".join(
                encode_command("SETEX", CAPTCHA_KEY_PREFIX + captcha_id, str(ttl), code)
                for captcha_id, code in chunk
            )
            sock.sendall(payload)
            for _ in chunk:
                if read_reply(reader) != "OK":
                    raise RuntimeError("SETEX 未返回 OK，预置中止")
            print(f"已预置 {min(start + chunk_size, len(pairs))}/{len(pairs)} 条")


def write_csv(pairs, out_path: str) -> None:
    """输出无表头 CSV，列名在 JMX 的 CSVDataSet 中声明。"""
    with open(out_path, "w", encoding="utf-8", newline="") as handle:
        writer = csv.writer(handle, lineterminator="\n")
        writer.writerows(pairs)


def main() -> None:
    parser = argparse.ArgumentParser(description="为登录压测预置 Redis 验证码并生成 captcha.csv")
    parser.add_argument("--count", type=int, default=1000, help="需要的验证码个数，必须不少于压测总请求数")
    parser.add_argument("--length", type=int, default=4, help="验证码字符数，与服务配置一致（默认 4）")
    parser.add_argument("--ttl", type=int, default=600, help="Redis 键有效期秒数，需大于压测时长（默认 600）")
    parser.add_argument("--host", default="127.0.0.1", help="Redis 地址")
    parser.add_argument("--port", type=int, default=9096, help="Redis 端口（开发环境 9096）")
    parser.add_argument("--password", default=os.environ.get("REDIS_PASSWORD", "order_redis_dev_2026"),
                        help="Redis 密码，默认读环境变量 REDIS_PASSWORD")
    parser.add_argument("--out", default="captcha.csv", help="输出 CSV 路径")
    parser.add_argument("--dry-run", action="store_true", help="只生成 CSV，不连接 Redis")
    args = parser.parse_args()

    if args.count < 1 or args.length < 3 or args.length > 8 or args.ttl < 1:
        parser.error("count/ttl 必须为正数，length 必须在 3 到 8 之间")

    pairs = build_pairs(args.count, args.length)
    if not args.dry_run:
        seed(pairs, args.host, args.port, args.password, args.ttl)
    write_csv(pairs, args.out)
    print(f"已写出 {len(pairs)} 行到 {args.out}" + ("（dry-run，未写 Redis）" if args.dry_run else ""))


if __name__ == "__main__":
    main()
