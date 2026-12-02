# -*- coding: utf-8 -*-
"""执行违规处置方案迁移：user_db V15（users.banned_until）+ V16（user_violation 表）。

约定（AGENTS.md 数据库迁移执行约定）：
- 执行前备份 users 表（含密码哈希等敏感数据，备份文件落 backup/ 且已被 .gitignore 排除）；
- 每条迁移先查核现有结构，具备幂等跳过能力，重复运行不产生副作用；
- 执行后核验列/表结构，并用 HEX 比对注释编码（C3 开头即双重编码乱码）；
- 凭据从仓库 .env 读取，不落日志。
"""
import os
import sys
from datetime import datetime

import pymysql
from dotenv import load_dotenv

REPO = r"E:\order_system_cloud"
load_dotenv(os.path.join(REPO, ".env"))

# 备份目录在 .gitignore（backup/*.sql），备份文件含真实用户数据，禁止入库
BACKUP_DIR = os.path.join(REPO, "backup")


def backup_users(conn):
    """pymysql 导出 users 全量数据为 SQL 文本备份（mysqldump 被沙箱限制时的替代路径）。"""
    os.makedirs(BACKUP_DIR, exist_ok=True)
    ts = datetime.now().strftime("%Y%m%d-%H%M%S")
    path = os.path.join(BACKUP_DIR, f"user_db-users-pre-v15-{ts}.sql")
    cur = conn.cursor()
    cur.execute("SELECT COUNT(*) FROM users")
    (total,) = cur.fetchone()
    with open(path, "w", encoding="utf-8") as f:
        f.write("-- 备份于 V15 迁移前，纯数据恢复用途\nSET NAMES utf8mb4;\n")
        cur.execute("SELECT * FROM users")
        cols = [d[0] for d in cur.description]
        f.write(f"-- 列: {', '.join(cols)}\n")
        for row in cur.fetchall():
            vals = []
            for v in row:
                if v is None:
                    vals.append("NULL")
                elif isinstance(v, (int, float)):
                    vals.append(str(v))
                else:
                    vals.append("'" + str(v).replace("\\", "\\\\").replace("'", "\\'") + "'")
            f.write(f"INSERT INTO users ({', '.join(cols)}) VALUES ({', '.join(vals)});\n")
    cur.close()
    print(f"backup ok: {path} ({total} rows)")
    return path


def column_exists(cur, table, column):
    cur.execute(
        "SELECT COUNT(*) FROM information_schema.columns "
        "WHERE table_schema=%s AND table_name=%s AND column_name=%s",
        ("user_db", table, column),
    )
    return cur.fetchone()[0] > 0


def table_exists(cur, table):
    cur.execute(
        "SELECT COUNT(*) FROM information_schema.tables "
        "WHERE table_schema=%s AND table_name=%s",
        ("user_db", table),
    )
    return cur.fetchone()[0] > 0


def verify_encoding(cur):
    """按 AGENTS.md 约定用 HEX 比对注释编码：正常中文以 E4-E9 开头，C3 开头即双重编码。"""
    cur.execute(
        "SELECT column_name, HEX(column_comment) FROM information_schema.columns "
        "WHERE table_schema='user_db' AND table_name='users' AND column_name='banned_until'"
    )
    name, hexc = cur.fetchone()
    ok = hexc and hexc[:2].upper() not in ("C3",) and len(hexc) > 0
    print(f"verify banned_until.comment: {name} hex[:12]={hexc[:12]} {'OK' if ok else 'BAD'}")
    cur.execute("SHOW CREATE TABLE user_violation")
    print(cur.fetchone()[1][:600])


def main():
    conn = pymysql.connect(
        host="127.0.0.1", port=9095,
        user=os.environ["USER_DB_USERNAME"], password=os.environ["USER_DB_PASSWORD"],
        database="user_db", charset="utf8mb4",
    )
    cur = conn.cursor()
    try:
        backup_users(conn)

        # V15：banned_until 列 + 索引（幂等跳过）
        if column_exists(cur, "users", "banned_until"):
            print("V15: banned_until already present, skip")
        else:
            cur.execute(
                "ALTER TABLE users ADD COLUMN banned_until DATETIME NULL "
                "COMMENT '封禁截止时间：仅 status=0 时有意义；NULL 表示永久封禁'"
            )
            cur.execute("ALTER TABLE users ADD INDEX idx_users_banned_until (banned_until)")
            conn.commit()
            print("V15: applied")

        # V16：user_violation 前科表（幂等跳过）
        if table_exists(cur, "user_violation"):
            print("V16: user_violation already present, skip")
        else:
            cur.execute(
                """
                CREATE TABLE user_violation (
                    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
                    user_id     BIGINT       NOT NULL COMMENT '违规用户 ID',
                    type        VARCHAR(32)  NOT NULL COMMENT '违规类型，当前仅 AVATAR（违规头像）',
                    detail      VARCHAR(255) NOT NULL DEFAULT '' COMMENT '处置摘要（如被封的原文件键）',
                    action      VARCHAR(32)  NOT NULL COMMENT '本次执行的处罚：WARN / AUTO_BAN_7D / NONE',
                    operator_id BIGINT       NOT NULL COMMENT '触发处置的管理员用户 ID',
                    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '记录时间，30 天滚动窗口按服务器时间计算',
                    PRIMARY KEY (id),
                    KEY idx_user_violation_user_type_time (user_id, type, created_at)
                ) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
                  COMMENT = '违规前科记录：处罚升级制的计数来源'
                """
            )
            conn.commit()
            print("V16: applied")

        verify_encoding(cur)
        print("ALL DONE")
    except Exception:
        conn.rollback()
        raise
    finally:
        cur.close()
        conn.close()


if __name__ == "__main__":
    sys.exit(main())
