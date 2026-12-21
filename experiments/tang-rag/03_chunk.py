"""阶段 2：把 poems.jsonl 切成检索块，产出 chunks.jsonl。

职责：
    短诗一首一块（占绝大多数，不切）；长诗按段落滑窗切块，块间保留少量重叠。
    块文本统一构造为「《诗题》— 作者 + 换行 + 正文」，让标题与作者进入向量，
    查询「李白的送别诗」「杜甫的秋景」时才有可用的语义信号。

边界：
    - 块边界绝不跨诗，也不把多首诗拼在一起再切；
    - 不改动 poems.jsonl，不改任何业务表与集合。

输出：
    data/chunks.jsonl     每行一个块
    data/chunk_stats.json 块数分布统计
"""

import io
import json
import statistics

import config


def split_sentences(body: str) -> list:
    """把正文切成句子序列。

    poems.jsonl 的 body 以段落为行，每段通常是一联（两句）。
    这里以「段」为切分单位：一段为一句话单位，保证切块后仍是完整的联，
    不会出现半句被截断、语义残缺的块。
    """
    return [line.strip() for line in body.split("\n") if line.strip()]


def build_chunk_text(title: str, author: str, body_part: str) -> str:
    """构造块文本：标题、作者各占一行，再接正文。

    标题与作者写进块文本是刻意的：它们参与 embedding，
    使「作者 + 题材」类查询能命中；同时块文本本身可直接作为检索结果展示。
    标题缺失时退化为「佚题」，避免出现「《》— 作者」这种空壳。
    """
    safe_title = title or "佚题"
    return f"《{safe_title}》— {author}\n{body_part}"


def chunk_poem(row: dict) -> list:
    """把一首诗转成 1..N 个块。

    短诗（正文字数 <= SHORT_POEM_MAX_CHARS）整首一块；
    长诗按 CHUNK_SENTENCES 句一个窗口切，相邻窗口重叠 CHUNK_OVERLAP 句，
    重叠是为了避免关键联句正好落在切点上、被两个块各截一半。
    窗口步长 = 窗口大小 - 重叠数，保证覆盖完整且不产生长度 1 的碎窗口。
    """
    body = row["body"]
    sentences = split_sentences(body)

    if row["char_len"] <= config.SHORT_POEM_MAX_CHARS or len(sentences) <= config.CHUNK_SENTENCES:
        windows = ["\n".join(sentences)]
    else:
        step = config.CHUNK_SENTENCES - config.CHUNK_OVERLAP
        windows = []
        start = 0
        while start < len(sentences):
            piece = sentences[start:start + config.CHUNK_SENTENCES]
            if piece:
                windows.append("\n".join(piece))
            if start + config.CHUNK_SENTENCES >= len(sentences):
                break
            start += step

    chunks = []
    total = len(windows)
    tags = ",".join(row.get("tags") or [])
    for index, body_part in enumerate(windows):
        text = build_chunk_text(row["title"], row["author"], body_part)
        chunks.append({
            # chunk_id 是入库幂等键：同一首诗同一个块序号，重复运行必得同一 ID
            "chunk_id": f"tang:{row['poem_id']}:{index}",
            "text": text,
            "poem_id": row["poem_id"],
            "title": row["title"] or "佚题",
            "author": row["author"],
            "genre": row["genre"],
            "tags": tags,
            "dynasty": row["dynasty"],
            "chunk_index": index,
            "chunk_total": total,
            "char_len": len(body_part),
        })
    return chunks


def main() -> None:
    if not config.POEMS_PATH.exists():
        raise SystemExit(f"缺少 {config.POEMS_PATH}，请先运行 02_prepare.py")

    config.DATA_DIR.mkdir(parents=True, exist_ok=True)

    total_poems = 0
    total_chunks = 0
    long_poems = 0
    long_poem_chunks = 0
    char_lengths = []
    # 块文本长度受 Milvus VARCHAR(2048) 约束，超过即写入失败，这里先统计出来
    max_text_len = 0

    with io.open(config.POEMS_PATH, "r", encoding="utf-8") as src, \
            io.open(config.CHUNKS_PATH, "w", encoding="utf-8", newline="\n") as out:
        for line in src:
            row = json.loads(line)
            total_poems += 1
            chunks = chunk_poem(row)
            if len(chunks) > 1:
                long_poems += 1
                long_poem_chunks += len(chunks)
            for c in chunks:
                out.write(json.dumps(c, ensure_ascii=False) + "\n")
                total_chunks += 1
                char_lengths.append(c["char_len"])
                max_text_len = max(max_text_len, len(c["text"]))

    stats = {
        "poems": total_poems,
        "chunks": total_chunks,
        "long_poems": long_poems,
        "chunks_from_long_poems": long_poem_chunks,
        "max_chunk_text_len": max_text_len,
    }
    if char_lengths:
        char_lengths.sort()
        stats["chunk_char_len"] = {
            "min": char_lengths[0],
            "p50": statistics.median(char_lengths),
            "p90": char_lengths[int(len(char_lengths) * 0.9)],
            "max": char_lengths[-1],
        }

    with io.open(config.CHUNK_STATS_PATH, "w", encoding="utf-8") as fp:
        json.dump(stats, fp, ensure_ascii=False, indent=2)

    print(json.dumps(stats, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
