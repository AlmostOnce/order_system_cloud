# -*- coding: utf-8 -*-
"""把超过保留期的审计流水导出为冷备文件，再分批删除。

为什么需要这个脚本
------------------
audit_db.management_audit_log 是只追加表，业务侧没有任何删除路径。长期运行后
occurred_at 索引会随行数线性增长，审计查询（管理端系统日志页）的翻页与导出都会变慢，
磁盘也会持续上涨。保留期取 180 天：一个学期两次教务周期足够覆盖追责窗口，
再久远的流水属于合规归档范畴，不该继续留在在线库。

为什么不能用 audit_writer 账号
------------------------------
V1 迁移只给 audit_writer 授予 INSERT / SELECT，刻意不给 DELETE——「写审计的账号
不能删审计」是这套库的设计前提。所以归档必须由一个独立的、具备 DELETE 权限的
高权账号在库外执行，不能挂在 audit-service 里当定时任务。本脚本因此拒绝以
audit_writer 身份运行：那说明有人想绕开这个边界。

安全默认
--------
不加 --apply 时只导出与校验，一行都不删；加了 --apply 还会要求交互确认（--yes 可跳过）。
导出文件一旦生成就不再被本脚本删除，删除只针对数据库里的行。

用法
----
    # 只看会归档多少行（导出 + 校验，不删除）
    python tools/archive-audit-logs.py --days 180

    # 真正执行删除
    python tools/archive-audit-logs.py --days 180 --apply

    # 无人值守（cron），跳过交互确认
    python tools/archive-audit-logs.py --days 180 --apply --yes

连接信息取 AUDIT_ARCHIVE_DB_USERNAME / AUDIT_ARCHIVE_DB_PASSWORD，
主机与端口复用 MYSQL_HOST / MYSQL_PORT（默认 127.0.0.1:3306）。
"""
import argparse
import csv
import gzip
import hashlib
import json
import os
import sys
from datetime import datetime

import pymysql
from dotenv import load_dotenv

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
load_dotenv(os.path.join(REPO, ".env"))

SCHEMA = "audit_db"
TABLE = "management_audit_log"
DEFAULT_OUT_DIR = os.path.join(REPO, "backup", "audit-archive")

# 导出列顺序固定：冷备文件的列含义只能靠文件头维持，顺序一变旧文件就对不上。
COLUMNS = [
    "audit_id", "event_id", "request_id", "occurred_at", "service_name",
    "actor_user_id", "actor_role", "action", "target_type", "target_id",
    "outcome", "error_code", "before_state", "after_state", "client_ip", "user_agent",
]


def connection_kwargs():
    """校验归档账号并返回连接参数。

    这里拦一道账号检查，是因为用错账号的后果不对称：用 audit_writer 跑起来会在
    DELETE 上报 1142，看起来只是「权限不足」的偶发故障，实际是有人在尝试绕开
    「写审计的账号不能删审计」这条边界。直接拒绝并把原因写清楚，比让它跑到一半失败好。
    """
    user = os.environ.get("AUDIT_ARCHIVE_DB_USERNAME")
    password = os.environ.get("AUDIT_ARCHIVE_DB_PASSWORD")
    if not user or not password:
        sys.exit(
            "缺少 AUDIT_ARCHIVE_DB_USERNAME / AUDIT_ARCHIVE_DB_PASSWORD。\n"
            "归档需要 DELETE 权限，不能用 audit_writer；请单独建一个归档账号：\n"
            "  CREATE USER 'audit_archiver'@'%' IDENTIFIED BY '<强密码>';\n"
            "  GRANT SELECT, DELETE, INSERT ON audit_db.* TO 'audit_archiver'@'%';"
        )
    if user == os.environ.get("AUDIT_DB_USERNAME", "audit_writer"):
        sys.exit(
            f"拒绝执行：{user} 是服务账号，只有 INSERT/SELECT 权限。\n"
            "用服务账号删审计等于取消「写审计的账号不能删审计」这条边界，请改用归档账号。"
        )

    return {
        "host": os.environ.get("MYSQL_HOST", "127.0.0.1"),
        "port": int(os.environ.get("MYSQL_PORT", "3306")),
        "user": user,
        "password": password,
        "database": SCHEMA,
        "charset": "utf8mb4",
    }


def connect(**overrides):
    kwargs = connection_kwargs()
    kwargs.update(overrides)
    return pymysql.connect(**kwargs)


def cutoff_of(cur, days):
    """由数据库时钟算出截止时间。

    不用本机时钟：归档窗口差一天不至于出事，但「以谁的时钟为准」必须只有一个答案，
    否则跨时区或容器时区不一致时，两次运行可能算出互相矛盾的窗口。
    """
    cur.execute("SELECT DATE_SUB(NOW(3), INTERVAL %s DAY)", (days,))
    return cur.fetchone()[0]


def count_before(cur, cutoff):
    cur.execute(f"SELECT COUNT(*) FROM {TABLE} WHERE occurred_at < %s", (cutoff,))
    return cur.fetchone()[0]


def export_gzip(cutoff, path):
    """流式导出到 gzip CSV，返回（行数, 解压后 sha256）。

    用 SSCursor 逐行取，避免把几十万行一次性读进内存。
    """
    os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    rows = 0

    conn = connect(cursorclass=pymysql.cursors.SSCursor)
    try:
        with conn.cursor() as cur:
            cur.execute(
                f"SELECT {', '.join(COLUMNS)} FROM {TABLE} "
                "WHERE occurred_at < %s ORDER BY audit_id",
                (cutoff,),
            )
            # newline="" 交给 csv 模块决定行尾，否则 Windows 下会写出空行。
            with gzip.open(path, "wt", encoding="utf-8", newline="") as f:
                writer = csv.writer(f, quoting=csv.QUOTE_MINIMAL)
                writer.writerow(COLUMNS)
                for row in cur:
                    writer.writerow(["" if v is None else v for v in row])
                    rows += 1
    finally:
        conn.close()

    written, sha256 = verify_gzip(path)
    if written != rows:
        raise RuntimeError(f"导出校验失败：查询到 {rows} 行，文件里只有 {written} 行")
    return rows, sha256


def verify_gzip(path):
    """复核落盘内容：返回（实际数据行数, 解压后 sha256）。

    校验的是解压后的 CSV 而不是压缩包：gzip 头里带时间戳，同一份数据两次压缩
    字节不同，拿压缩包算哈希无法在事后复核。

    行数必须用 csv 解析来数，不能数换行符：user_agent 或 JSON 列里只要出现一个
    换行，按换行数就会把一行算成多行，校验随即失真。
    """
    digest = hashlib.sha256()
    with gzip.open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            digest.update(chunk)

    with gzip.open(path, "rt", encoding="utf-8", newline="") as f:
        reader = csv.reader(f)
        next(reader, None)  # 跳过表头
        rows = sum(1 for _ in reader)

    return rows, digest.hexdigest()


def delete_in_batches(conn, cutoff, batch_size):
    """分批删除，返回删除总行数。

    分批而不是一条 DELETE 删到底：一次性删除几十万行会长时间持锁并撑大 undo，
    期间 audit-service 的写入会被拖慢，而写入被拖慢正是审计链路最不该出问题的地方。
    """
    deleted = 0
    with conn.cursor() as cur:
        while True:
            cur.execute(
                f"DELETE FROM {TABLE} WHERE occurred_at < %s ORDER BY audit_id LIMIT %s",
                (cutoff, batch_size),
            )
            affected = cur.rowcount
            deleted += affected
            if affected:
                print(f"  已删除 {deleted} 行…")
            if affected < batch_size:
                return deleted


def record_archive(conn, cutoff, rows, path, sha256, deleted):
    """把这次归档本身写进审计表。

    归档是能改变审计留存范围的高权操作，如果它不留痕，「谁把审计删了」在事后
    就无从回答。直接写库而不是走事件链：归档在库外执行，此时 MQ 是否可用与本操作
    无关，留痕不能依赖它。
    """
    event_id = f"tools:archive-{datetime.now().strftime('%Y%m%d%H%M%S')}"
    after = json.dumps(
        {
            "cutoff": cutoff.isoformat(sep=" "),
            "exportedRows": rows,
            "deletedRows": deleted,
            "file": os.path.basename(path),
            "sha256": sha256,
        },
        ensure_ascii=False,
    )
    with conn.cursor() as cur:
        cur.execute(
            f"INSERT INTO {TABLE} (event_id, occurred_at, service_name, actor_role, "
            "action, target_type, outcome, after_state) "
            "VALUES (%s, NOW(3), %s, %s, %s, %s, %s, %s)",
            (event_id, "tools", "SYSTEM_ADMIN", "AUDIT_ARCHIVE", "AUDIT_LOG", "SUCCESS", after),
        )
    print(f"已记录归档事件 {event_id}")


def main():
    parser = argparse.ArgumentParser(description="审计流水归档：导出冷备后删除过期行")
    parser.add_argument("--days", type=int, default=180, help="保留天数，早于该天数的行会被归档")
    parser.add_argument("--apply", action="store_true", help="真正执行删除；不加只导出与校验")
    parser.add_argument("--yes", action="store_true", help="跳过交互确认，供 cron 使用")
    parser.add_argument("--batch-size", type=int, default=5000, help="每批删除行数")
    parser.add_argument("--out-dir", default=DEFAULT_OUT_DIR, help="冷备文件目录")
    args = parser.parse_args()

    if args.days < 1:
        sys.exit("--days 必须大于 0；0 会把刚写入的审计也归档掉。")

    conn = connect(autocommit=True)
    try:
        with conn.cursor() as cur:
            cutoff = cutoff_of(cur, args.days)
            total = count_before(cur, cutoff)
        print(f"截止时间 {cutoff}（保留 {args.days} 天），待归档 {total} 行")

        if total == 0:
            print("没有需要归档的流水。")
            return

        stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
        path = os.path.join(args.out_dir, f"{SCHEMA}-{TABLE}-{stamp}.csv.gz")
        rows, sha256 = export_gzip(cutoff, path)
        print(f"导出完成 {path}（{rows} 行，sha256 {sha256[:16]}…）")

        if rows != total:
            # 导出期间可能有新行越过截止时间，也可能有旧行被并发写入；数量不等就不删，
            # 宁可多留一天，也不要在「文件里没有、库里已删」的状态下丢失审计。
            print(
                f"导出行数 {rows} 与统计行数 {total} 不一致，为安全起见不执行删除。\n"
                "请确认没有并发写入后重试；冷备文件已保留。"
            )
            return

        if not args.apply:
            print(
                "\n未加 --apply，数据库未做任何删除。\n"
                f"确认冷备可用后重新执行：python tools/archive-audit-logs.py "
                f"--days {args.days} --apply"
            )
            return

        if not args.yes:
            print(
                f"\n即将从 {SCHEMA}.{TABLE} 永久删除 {rows} 行（截止 {cutoff}）。\n"
                f"冷备文件：{path}\n"
                "这一步不可回滚，只能靠上面的冷备恢复。"
            )
            if input("输入 ARCHIVE 确认：").strip() != "ARCHIVE":
                print("已取消，数据库未做任何删除。")
                return

        deleted = delete_in_batches(conn, cutoff, args.batch_size)
        print(f"删除完成，共 {deleted} 行")
        record_archive(conn, cutoff, rows, path, sha256, deleted)

        print(
            "\n恢复方法（需要时）：\n"
            f"  gunzip -c {path} > restore.csv\n"
            "  再用 LOAD DATA LOCAL INFILE 按 CSV 表头导入 management_audit_log；\n"
            "  event_id 有唯一索引，重复导入会被自动去重。"
        )
    finally:
        conn.close()


if __name__ == "__main__":
    main()
