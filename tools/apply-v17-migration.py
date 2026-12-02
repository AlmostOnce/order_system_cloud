# -*- coding: utf-8 -*-
"""执行 user_db V17 迁移：users.sessions_revoked_at（会话失效原因标记）。

约定（AGENTS.md 数据库迁移执行约定）：
- 执行前备份 users 表（备份落 backup/，已被 .gitignore 排除）；
- 先查核现有结构，具备幂等跳过能力；
- 执行后核验列结构，并用 HEX 比对注释编码（C3 开头即双重编码乱码）；
- 凭据从仓库 .env 读取，不落日志。
"""
import os
import sys
from datetime import datetime

import pymysql
from dotenv import load_dotenv

REPO = r"E:\order_system_cloud"
load_dotenv(os.path.join(REPO, ".env"))
BACKUP_DIR = os.path.join(REPO, "backup")


def backup_users(conn):
    os.makedirs(BACKUP_DIR, exist_ok=True)
    ts = datetime.now().strftime("%Y%m%d-%H%M%S")
    path = os.path.join(BACKUP_DIR, f"user_db-users-pre-v17-{ts}.sql")
    cur = conn.cursor()
    cur.execute("SELECT COUNT(*) FROM users")
    (total,) = cur.fetchone()
    with open(path, "w", encoding="utf-8") as f:
        f.write("-- 备份于 V17 迁移前，纯数据恢复用途\nSET NAMES utf8mb4;\n")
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


def main():
    conn = pymysql.connect(
        host="127.0.0.1", port=9095,
        user=os.environ["USER_DB_USERNAME"], password=os.environ["USER_DB_PASSWORD"],
        database="user_db", charset="utf8mb4",
    )
    cur = conn.cursor()
    try:
        backup_users(conn)

        cur.execute(
            "SELECT COUNT(*) FROM information_schema.columns "
            "WHERE table_schema='user_db' AND table_name='users' AND column_name='sessions_revoked_at'"
        )
        if cur.fetchone()[0] > 0:
            print("V17: sessions_revoked_at already present, skip")
        else:
            cur.execute(
                "ALTER TABLE users ADD COLUMN sessions_revoked_at DATETIME NULL "
                "COMMENT '最近一次被管理员强制下线的时间；其它凭据版本变更（改密/邮箱验证/注销/改角色）一律清空' "
                "AFTER banned_until"
            )
            conn.commit()
            print("V17: applied")

        cur.execute(
            "SELECT column_name, column_type, HEX(LEFT(column_comment, 6)) "
            "FROM information_schema.columns "
            "WHERE table_schema='user_db' AND table_name='users' AND column_name='sessions_revoked_at'"
        )
        name, ctype, hexv = cur.fetchone()
        ok = hexv[:2].upper() == "E6"  # 「最」字 UTF-8 首字节 E6
        print(f"verify: {name} {ctype} hex[:6]={hexv} {'OK' if ok else 'BAD'}")
        print("ALL DONE")
    except Exception:
        conn.rollback()
        raise
    finally:
        cur.close()
        conn.close()


if __name__ == "__main__":
    sys.exit(main())
