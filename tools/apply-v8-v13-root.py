# -*- coding: utf-8 -*-
"""用 root 执行 comment_db V8 与 notification_db V13（comment_service/notification_service
账号仅授予 DML 权限，无 ALTER 权限；开发环境由 root 一次性执行）。幂等可重跑。"""
import pymysql

root = "order_root_dev_2026"

comment = pymysql.connect(host="127.0.0.1", port=9095, user="root", password=root,
                          database="comment_db", charset="utf8mb4")
cur = comment.cursor()
targets = [
    ("comments", "评价时的用户昵称快照"),
    ("window_reviews", "评价时的用户昵称"),
    ("review_discussion", "评论时的展示名快照：学生昵称或商家档口名"),
]
for table, text in targets:
    cur.execute(
        "SELECT COLUMN_TYPE FROM information_schema.columns "
        "WHERE table_schema='comment_db' AND table_name=%s AND column_name='author_name'",
        (table,),
    )
    w = cur.fetchone()[0]
    if w == "varchar(128)":
        print(f"V8 skip: {table}.author_name already 128")
        continue
    cur.execute(f"ALTER TABLE {table} MODIFY COLUMN author_name VARCHAR(128) NOT NULL COMMENT '{text}'")
    comment.commit()
    print(f"V8 applied: {table}.author_name")
cur.close()
comment.close()

notification = pymysql.connect(host="127.0.0.1", port=9095, user="root", password=root,
                               database="notification_db", charset="utf8mb4")
cur = notification.cursor()
cur.execute(
    "SELECT COLUMN_TYPE FROM information_schema.columns "
    "WHERE table_schema='notification_db' AND table_name='chat_messages' AND column_name='sender_name'"
)
w = cur.fetchone()[0]
if w == "varchar(128)":
    print("V13 skip: chat_messages.sender_name already 128")
else:
    cur.execute("ALTER TABLE chat_messages MODIFY COLUMN sender_name VARCHAR(128) NOT NULL COMMENT '发送人昵称快照'")
    notification.commit()
    print("V13 applied: chat_messages.sender_name")
cur.close()
notification.close()

# 复核宽度
check = pymysql.connect(host="127.0.0.1", port=9095, user="root", password=root, charset="utf8mb4")
cur = check.cursor()
cur.execute(
    "SELECT table_schema, table_name, column_name, column_type FROM information_schema.columns "
    "WHERE (table_schema='comment_db' AND column_name='author_name') "
    "OR (table_schema='notification_db' AND table_name='chat_messages' AND column_name='sender_name')"
)
for r in cur.fetchall():
    print("verify:", r)
cur.close()
check.close()
print("ALL DONE")
