# -*- coding: utf-8 -*-
"""核查 comment_db / notification_db 待扩列的当前定义。"""
import pymysql

def show(conn, schema, table, column):
    cur = conn.cursor()
    cur.execute(
        "SELECT column_type, is_nullable, column_default, column_comment "
        "FROM information_schema.columns "
        "WHERE table_schema=%s AND table_name=%s AND column_name=%s",
        (schema, table, column),
    )
    row = cur.fetchone()
    print(f"{schema}.{table}.{column}: {row}")
    cur.close()

comment = pymysql.connect(host="127.0.0.1", port=9095, user="comment_service",
                          password="comment_password_dev_2026", charset="utf8mb4")
notification = pymysql.connect(host="127.0.0.1", port=9095, user="notification_service",
                               password="notification_password_dev_2026", charset="utf8mb4")
show(comment, "comment_db", "comments", "author_name")
show(comment, "comment_db", "window_reviews", "author_name")
show(comment, "comment_db", "review_discussion", "author_name")
show(notification, "notification_db", "order_chat_message", "sender_name")
comment.close()
notification.close()
