# -*- coding: utf-8 -*-
"""查看 notification_db 聊天相关表结构。"""
import pymysql

conn = pymysql.connect(host="127.0.0.1", port=9095, user="notification_service",
                       password="notification_password_dev_2026", charset="utf8mb4")
cur = conn.cursor()
cur.execute(
    "SELECT table_name, column_name, column_type, column_comment "
    "FROM information_schema.columns WHERE table_schema='notification_db' "
    "ORDER BY table_name, ordinal_position"
)
current = None
for t, c, ty, cm in cur.fetchall():
    if t != current:
        print(f"--- {t} ---")
        current = t
    print(f"  {c} {ty}  {cm}")
conn.close()
