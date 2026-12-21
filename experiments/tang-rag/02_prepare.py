"""阶段 1：把开源唐诗数据清洗成 poems.jsonl（一首一行）。

职责：
    1. 只读取「全唐诗」目录下的 poet.tang.*.json（诗作）与 authors.tang.json（小传），
       同目录中的宋诗、唐诗补录、三百首等文件一律不读取；
    2. 繁体转简体（OpenCC t2s），同时保留繁体原文，便于回溯核对；
    3. 打平字段、推断体裁、标记重出诗，产出 JSONL 与统计报告。

边界：
    - 不切块（阶段 2 负责），不入库（阶段 3 负责）；
    - 不修改 ai-service 任何代码，不写任何业务表与业务集合。

输出：
    data/poems.jsonl        每行一首诗
    data/prepare_stats.json 统计结果（条数、缺失、体裁分布、字数分位）
"""

import hashlib
import io
import json
import re
import statistics
from collections import Counter

from opencc import OpenCC

import config

# 单个 OpenCC 实例可复用，转换调用是纯函数，不涉及并发状态
_T2S = OpenCC("t2s")

# HTML 标签清洗：开源数据中偶有 <br/> 之类的残留
_HTML_TAG_RE = re.compile(r"<[^>]+>")

# 诗句中用于切分「句」的标点：逗号、顿号、分号、问号、感叹号。
# 目的只是数清每句字数以推断五言/七言，不追求语言学严谨。
_CLAUSE_SPLIT_RE = re.compile(r"[，、；？！,;?!]")

# 统计句长时只数汉字：句尾的「。」「」等标点不能计入，
# 否则五言句会被算成 6 字，体裁判断全部落到 other。
_CJK_ONLY_RE = re.compile(r"[^\u3400-\u4dbf\u4e00-\u9fff]")


def to_simple(text: str) -> str:
    """繁体转简体；输入为 None 时返回空串，避免下游到处判空。"""
    if not text:
        return ""
    return _T2S.convert(str(text))


def clean_text(text: str) -> str:
    """去掉 HTML 标签并压缩异常空白。

    只做这两件事：多余的空白会污染向量与 BM25 分词，标签则是纯脏数据。
    不删除标点，因为标点是判断句长与阅读节奏的依据。
    """
    if not text:
        return ""
    text = _HTML_TAG_RE.sub("", str(text))
    text = text.replace("\u3000", " ")          # 全角空格统一成半角
    text = re.sub(r"[ \t]+", " ", text)         # 连续空格压成一个
    return text.strip()


def make_poem_id(source_id: str, author_raw: str, title_raw: str, first_line: str) -> str:
    """生成稳定且可复现的诗 ID。

    优先使用源数据自带的 uuid（全唐诗文件里每首都有 id 字段），它本身稳定；
    缺失时退化为「作者 + 标题 + 首句」的 sha1 前 16 位，保证同一份数据重复运行得到同样的 ID。
    ID 会拼进 chunk_id（tang:{poem_id}:{chunk_index}），因此长度受 VARCHAR(64) 约束。
    """
    if source_id:
        return str(source_id)
    raw = f"{author_raw}|{title_raw}|{first_line}"
    return hashlib.sha1(raw.encode("utf-8")).hexdigest()[:16]


def infer_genre(paragraphs: list) -> str:
    """按句数与每句字数推断体裁。

    规则（够用即可，推断不出的记 other）：
        - 每句字数统一为 5 或 7 时才谈格律；
        - 4 句 → 绝句，8 句 → 律诗，多于 8 句 → 排律；
        - 字数不统一或句数怪异 → other（古体、杂言都可能落到这里）。
    只读 paragraphs，不看标题，避免「其一」「其二」这类标题干扰。
    """
    clauses = []
    for para in paragraphs:
        for piece in _CLAUSE_SPLIT_RE.split(clean_text(para)):
            # 去掉标点后只留汉字，避免句尾句号把五言算成六字
            cjk = _CJK_ONLY_RE.sub("", piece)
            if cjk:
                clauses.append(cjk)
    if not clauses:
        return "other"

    lengths = {len(c) for c in clauses}
    if len(lengths) != 1:
        return "other"
    per_clause = lengths.pop()
    if per_clause not in (5, 7):
        return "other"

    prefix = "五言" if per_clause == 5 else "七言"
    line_count = len(clauses)
    if line_count == 4:
        return prefix + "绝句"
    if line_count == 8:
        return prefix + "律诗"
    if line_count > 8:
        return prefix + "排律"
    return "other"


def load_author_desc() -> dict:
    """读取诗人小传，返回 {简体姓名: 简体小传}。

    小传在检索时可作为补充上下文（阶段 6 用），也用于统计缺失情况。
    姓名为空或小传为空的记录直接跳过，不留空值占位。
    """
    path = config.DATASET_DIR / config.AUTHOR_FILE
    if not path.exists():
        print(f"[warn] 小传文件不存在：{path}")
        return {}
    with io.open(path, "r", encoding="utf-8") as fp:
        raw = json.load(fp)
    result = {}
    for item in raw:
        name = to_simple(clean_text(item.get("name", "")))
        desc = to_simple(clean_text(item.get("desc", "")))
        if name and desc:
            result[name] = desc
    return result


def iter_poem_files():
    """按文件名排序列出唐诗文件。

    严格只匹配 poet.tang.*.json：宋诗是 poet.song.*.json，
    文件名前缀不同，天然被排除；这里再用 glob 精确限定一次，避免误读。
    """
    files = sorted(config.DATASET_DIR.glob(config.POEM_GLOB))
    return files


def main() -> None:
    if not config.DATASET_DIR.exists():
        raise SystemExit(f"数据集目录不存在：{config.DATASET_DIR}")

    config.DATA_DIR.mkdir(parents=True, exist_ok=True)
    author_desc = load_author_desc()
    files = iter_poem_files()
    print(f"唐诗文件 {len(files)} 个，作者小传 {len(author_desc)} 条")

    stats = {
        "source_files": len(files),
        "raw_records": 0,
        "written": 0,
        "dropped_too_short": 0,
        "dropped_no_body": 0,
        "missing_author": 0,
        "missing_title": 0,
        "missing_author_desc": 0,
    }
    genre_counter = Counter()
    char_lengths = []
    # 重出诗检测：同一「标题 + 首句」出现在不同作者名下。
    # 这里只标记不删除——异文与作者归属本身就是数据信息，删了不可恢复。
    dup_index = {}
    dup_rows = []

    with io.open(config.POEMS_PATH, "w", encoding="utf-8", newline="\n") as out:
        for path in files:
            with io.open(path, "r", encoding="utf-8") as fp:
                records = json.load(fp)
            for rec in records:
                stats["raw_records"] += 1

                author_raw = clean_text(rec.get("author", ""))
                title_raw = clean_text(rec.get("title", ""))
                paragraphs = rec.get("paragraphs") or []

                # 正文：逐段清洗后按换行拼接，保留原始分行，切块时按段落处理
                body_raw = "\n".join(clean_text(p) for p in paragraphs if clean_text(p))
                if not body_raw:
                    stats["dropped_no_body"] += 1
                    continue

                # 去除所有空白后不足 5 字视为残篇/解析碎片
                compact = re.sub(r"\s", "", body_raw)
                if len(compact) < 5:
                    stats["dropped_too_short"] += 1
                    continue

                body = to_simple(body_raw)
                title = to_simple(title_raw)
                author = to_simple(author_raw)
                first_line = body.split("\n")[0] if body else ""

                if not author:
                    stats["missing_author"] += 1
                if not title:
                    stats["missing_title"] += 1

                desc = author_desc.get(author, "")
                if not desc:
                    stats["missing_author_desc"] += 1

                tags_raw = rec.get("tags") or []
                tags = [to_simple(clean_text(t)) for t in tags_raw]
                tags = [t for t in tags if t]

                poem_id = make_poem_id(
                    rec.get("id", ""), author_raw, title_raw, first_line
                )
                genre = infer_genre(paragraphs)

                # 重出诗：键用简体标题 + 简体首句；同键不同作者才标记
                dup_key = f"{title}|{first_line}"
                prior = dup_index.get(dup_key)
                is_duplicate = False
                if prior is not None and prior != author:
                    is_duplicate = True
                    dup_rows.append(poem_id)
                else:
                    dup_index.setdefault(dup_key, author)

                row = {
                    "poem_id": poem_id,
                    "title": title,
                    "title_raw": title_raw,
                    "author": author,
                    "author_raw": author_raw,
                    "body": body,
                    "char_len": len(compact),
                    "genre": genre,
                    "tags": tags,
                    "dynasty": "唐",
                    "author_desc": desc,
                    "is_duplicate": is_duplicate,
                }
                out.write(json.dumps(row, ensure_ascii=False) + "\n")

                stats["written"] += 1
                genre_counter[genre] += 1
                char_lengths.append(row["char_len"])

    stats["duplicates"] = len(dup_rows)
    stats["genre_distribution"] = dict(genre_counter.most_common())
    if char_lengths:
        char_lengths.sort()
        stats["char_len"] = {
            "min": char_lengths[0],
            "p50": statistics.median(char_lengths),
            "p90": char_lengths[int(len(char_lengths) * 0.9)],
            "max": char_lengths[-1],
        }

    with io.open(config.PREPARE_STATS_PATH, "w", encoding="utf-8") as fp:
        json.dump(stats, fp, ensure_ascii=False, indent=2)

    print(json.dumps(stats, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
