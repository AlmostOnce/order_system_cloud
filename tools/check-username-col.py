# -*- coding: utf-8 -*-
"""核查 users.username 与 user_violation 当前列定义。"""
import pymysql

conn = pymysql.connect(host="127.0.0.1", port=9095, user="user_service",
                       password="user_password_dev_2026", database="user_db", charset="utf8mb4")
cur = conn.cursor()
cur.execute(
    "SELECT column_name, column_type, is_nullable, column_default, column_comment "
    "FROM information_schema.columns WHERE table_schema='user_db' "
    "AND ((table_name='users' AND column_name='username') "
    "OR (table_name='user_violation' AND column_name IN ('type','detail')))"
)
for r in cur.fetchall():
    print(r)
cur.execute("SHOW INDEX FROM users WHERE Key_name='uk_users_username'")
for r in cur.fetchall():
    print("idx:", r[2], r[3], r[4], "prefix=", r[7])
conn.close()
