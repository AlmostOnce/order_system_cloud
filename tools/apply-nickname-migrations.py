# -*- coding: utf-8 -*-
"""执行违规昵称处置迁移：user_db V18 + comment_db V8 + notification_db V13。

约定（AGENTS.md 数据库迁移执行约定）：
- user_db 先备份 users 与 user_violation（备份落 backup/，已被 .gitignore 排除）；
- comment_db / notification_db 仅扩列宽（VARCHAR 加宽为原地低风险操作），备份数据量核对即可；
- 全部幂等：列已是目标宽度 / 表已存在则跳过；
- 执行后 HEX 核验注释编码（C3 开头即双重编码乱码）。
"""
import os
import sys
from datetime import datetime

import pymysql
from dotenv import load_dotenv

REPO = r"E:\order_system_cloud"
load_dotenv(os.path.join(REPO, ".env"))
BACKUP_DIR = os.path.join(REPO, "backup")


def backup_tables(conn, schema, tables):
    os.makedirs(BACKUP_DIR, exist_ok=True)
    ts = datetime.now().strftime("%Y%m%d-%H%M%S")
    cur = conn.cursor()
    for table in tables:
        cur.execute(f"SELECT COUNT(*) FROM {table}")
        (total,) = cur.fetchone()
        path = os.path.join(BACKUP_DIR, f"{schema}-{table}-pre-v18-{ts}.sql")
        with open(path, "w", encoding="utf-8") as f:
            f.write(f"-- 备份于 {schema} V18 批次迁移前，纯数据恢复用途\nSET NAMES utf8mb4;\n")
            cur.execute(f"SELECT * FROM {table}")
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
                f.write(f"INSERT INTO {table} ({', '.join(cols)}) VALUES ({', '.join(vals)});\n")
        print(f"backup ok: {path} ({total} rows)")
    cur.close()


def column_width(cur, schema, table, column):
    cur.execute(
        "SELECT COLUMN_TYPE FROM information_schema.columns "
        "WHERE table_schema=%s AND table_name=%s AND column_name=%s",
        (schema, table, column),
    )
    row = cur.fetchone()
    return row[0] if row else None


def table_exists(cur, schema, table):
    cur.execute(
        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=%s AND table_name=%s",
        (schema, table),
    )
    return cur.fetchone()[0] > 0


def hex_check(cur, schema, table, column, expect_first):
    cur.execute(
        "SELECT HEX(LEFT(column_comment, 3)) FROM information_schema.columns "
        "WHERE table_schema=%s AND table_name=%s AND column_name=%s",
        (schema, table, column),
    )
    row = cur.fetchone()
    hexv = row[0] if row else ""
    ok = hexv.upper().startswith(expect_first)
    print(f"  verify {schema}.{table}.{column} hex[:3]={hexv} {'OK' if ok else 'BAD'}")
    return ok


def verify(cur, schema, table, column, expect_first):
    w = column_width(cur, schema, table, column)
    print(f"  width {schema}.{table}.{column} = {w}")
    assert w is not None, f"{schema}.{table}.{column} 不存在"
    width_num = int(w.split("(")[1].split(")")[0])
    assert width_num == 128, f"{schema}.{table}.{column} 宽度仍为 {w}"
    return hex_check(cur, schema, table, column, expect_first)


def main():
    all_ok = True

    # --- user_db V18 ---
    user = pymysql.connect(
        host="127.0.0.1", port=9095,
        user=os.environ["USER_DB_USERNAME"], password=os.environ["USER_DB_PASSWORD"],
        database="user_db", charset="utf8mb4",
    )
    cur = user.cursor()
    try:
        backup_tables(user, "user_db", ["users", "user_violation"])
        w = column_width(cur, "user_db", "users", "username")
        if w == "varchar(128)":
            print("V18: users.username already 128, skip")
        else:
            cur.execute(
                "ALTER TABLE users MODIFY COLUMN username VARCHAR(128) NOT NULL "
                "COMMENT '用户展示昵称，不再作为登录账号'"
            )
            user.commit()
            print("V18: users.username widened")
        if table_exists(cur, "user_db", "nickname_blacklist"):
            print("V18: nickname_blacklist already exists, skip")
        else:
            cur.execute(
                """
                CREATE TABLE nickname_blacklist (
                    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
                    term        VARCHAR(64)  NOT NULL COMMENT '词条原文，按录入时的写法保存',
                    normalized  VARCHAR(64)  NOT NULL COMMENT '匹配用：NFKC + 去全部空白/零宽 + 小写',
                    source      VARCHAR(16)  NOT NULL DEFAULT 'MANUAL' COMMENT 'MANUAL 人工录入 / RESET 处置自动收录',
                    enabled     TINYINT      NOT NULL DEFAULT 1 COMMENT '1 生效 / 0 停用（误收录时用）',
                    note        VARCHAR(255) NOT NULL DEFAULT '' COMMENT '备注，如"误判，2026-12-05 停用"',
                    operator_id BIGINT       NOT NULL DEFAULT 0 COMMENT '录入人；自动收录时为执行处置的管理员',
                    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
                    updated_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                    PRIMARY KEY (id),
                    UNIQUE KEY uk_nickname_blacklist_normalized (normalized),
                    KEY idx_nickname_blacklist_enabled (enabled)
                ) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
                  COMMENT = '昵称黑名单词条：处置自动收录 + 人工补录'
                """
            )
            user.commit()
            print("V18: nickname_blacklist created")
        # user_violation 注释修正（幂等：直接重写）
        cur.execute(
            "ALTER TABLE user_violation MODIFY COLUMN type VARCHAR(32) NOT NULL "
            "COMMENT '违规类型：AVATAR 违规头像 / NICKNAME 违规昵称，分开计数'"
        )
        cur.execute(
            "ALTER TABLE user_violation MODIFY COLUMN detail VARCHAR(255) NOT NULL DEFAULT '' "
            "COMMENT '处置摘要：头像存被封的原文件键，昵称存 旧值=>新值'"
        )
        user.commit()
        print("V18: user_violation comments updated")
        all_ok &= verify(cur, "user_db", "users", "username", "E7")
        all_ok &= hex_check(cur, "user_db", "nickname_blacklist", "term", "E8")
    except Exception:
        user.rollback()
        raise
    finally:
        cur.close()
        user.close()

    # --- comment_db V8 ---
    comment = pymysql.connect(
        host="127.0.0.1", port=9095,
        user=os.environ["COMMENT_DB_USERNAME"], password=os.environ["COMMENT_DB_PASSWORD"],
        database="comment_db", charset="utf8mb4",
    )
    cur = comment.cursor()
    try:
        targets = [
            ("comments", "author_name", "评价时的用户昵称快照"),
            ("window_reviews", "author_name", "评价时的用户昵称"),
            ("review_discussion", "author_name", "评论时的展示名快照：学生昵称或商家档口名"),
        ]
        for table, column, comment_text in targets:
            w = column_width(cur, "comment_db", table, column)
            if w == "varchar(128)":
                print(f"V8: {table}.{column} already 128, skip")
                continue
            cur.execute(
                f"ALTER TABLE {table} MODIFY COLUMN {column} VARCHAR(128) NOT NULL COMMENT '{comment_text}'"
            )
            comment.commit()
            print(f"V8: {table}.{column} widened")
            all_ok &= verify(cur, "comment_db", table, column, "E8")
    except Exception:
        comment.rollback()
        raise
    finally:
        cur.close()
        comment.close()

    # --- notification_db V13 ---
    notification = pymysql.connect(
        host="127.0.0.1", port=9095,
        user=os.environ.get("NOTIFICATION_DB_USERNAME", "notification_service"),
        password=os.environ.get("NOTIFICATION_DB_PASSWORD", "notification_password_dev_2026"),
        database="notification_db", charset="utf8mb4",
    )
    cur = notification.cursor()
    try:
        w = column_width(cur, "notification_db", "chat_messages", "sender_name")
        if w == "varchar(128)":
            print("V13: chat_messages.sender_name already 128, skip")
        else:
            cur.execute(
                "ALTER TABLE chat_messages MODIFY COLUMN sender_name VARCHAR(128) NOT NULL "
                "COMMENT '发送人昵称快照'"
            )
            notification.commit()
            print("V13: chat_messages.sender_name widened")
        all_ok &= verify(cur, "notification_db", "chat_messages", "sender_name", "E5")
    except Exception:
        notification.rollback()
        raise
    finally:
        cur.close()
        notification.close()

    print("ALL OK" if all_ok else "ENCODING CHECK FAILED")
    return 0 if all_ok else 1


if __name__ == "__main__":
    sys.exit(main())
