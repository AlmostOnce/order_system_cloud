# -*- coding: utf-8 -*-
"""Apply B4 migration: file_db V2 (file_blacklist).

Run from repo root with .env present.

History: this script originally also applied user_db V10 (content_restricted);
that feature was removed by decision on 2026-12-01 and the column rolled back
(`ALTER TABLE users DROP COLUMN content_restricted`). Only the file_db V2
blacklist table survives.
"""
import os
import sys

import pymysql

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ENV_PATH = os.path.join(ROOT, ".env")
HOST, PORT = "127.0.0.1", 9095


def load_env():
    env = {}
    with open(ENV_PATH, encoding="utf-8") as fh:
        for line in fh:
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, _, value = line.partition("=")
            env[key.strip()] = value.strip()
    return env


def connect(env, user_key, pwd_key, database):
    return pymysql.connect(
        host=HOST,
        port=PORT,
        user=env[user_key],
        password=env[pwd_key],
        database=database,
        charset="utf8mb4",
    )


def table_exists(conn, table):
    with conn.cursor() as cur:
        cur.execute(
            "SELECT COUNT(*) FROM information_schema.TABLES "
            "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = %s",
            (table,),
        )
        return cur.fetchone()[0] > 0


def main():
    env = load_env()
    applied = []

    # --- file_db V2: create file_blacklist (pure additive DDL, no backup needed) ---
    conn = connect(env, "FILE_DB_USERNAME", "FILE_DB_PASSWORD", "file_db")
    try:
        if table_exists(conn, "file_blacklist"):
            print("file_db.file_blacklist already exists, skip")
        else:
            with conn.cursor() as cur:
                cur.execute("SET NAMES utf8mb4")
                cur.execute(
                    """
                    CREATE TABLE `file_blacklist` (
                        `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '黑名单记录主键',
                        `object_key` VARCHAR(128) NOT NULL COMMENT '被封禁内容的对象键（SHA-256 摘要派生），唯一',
                        `reason` VARCHAR(255) NOT NULL DEFAULT '' COMMENT '封禁原因，供审计与排障使用',
                        `operator_id` BIGINT NULL COMMENT '执行封禁的管理员用户 ID',
                        `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '封禁时间',
                        PRIMARY KEY (`id`),
                        UNIQUE KEY `uk_file_blacklist_object_key` (`object_key`)
                    ) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
                      COMMENT = '文件内容黑名单：按对象键封禁，阻止同一内容再次上传'
                    """
                )
            conn.commit()
            applied.append("file_db: file_blacklist created")
    finally:
        conn.close()

    print("APPLIED:", applied)
    return 0


if __name__ == "__main__":
    sys.exit(main())
