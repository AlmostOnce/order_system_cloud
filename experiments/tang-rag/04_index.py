"""阶段 3：建 Milvus 集合并把 chunks.jsonl 全部向量化入库。

职责：
    1. 按计划一次性定好 schema（Milvus 建后不能加字段，必须先想清楚）；
    2. 调 Ollama 批量 embedding，每批 10 条，首批强制校验维度 1024；
    3. 以 chunk_id 幂等 upsert，支持中断后用 data/index_progress.json 断点续跑；
    4. 失败批重试 3 次，仍失败记入 data/failed_chunks.jsonl，不阻塞后续批次；
    5. 完成后对比集合行数与 chunks.jsonl 行数。

边界：
    集合名固定为 config.COLLECTION_NAME（tang_poetry_vectors_lab_v1），
    与生产集合完全隔离；脚本不读写任何业务表。

用法：
    python 04_index.py            建集合（已存在则复用）并继续入库
    python 04_index.py --limit 1000  只导前 1000 块，先打通检索与 RAG 链路
    python 04_index.py --recreate 先删集合再重建（谨慎：会重算全部向量）
"""

import io
import json
import sys
import time

import requests
from pymilvus import DataType, MilvusClient

import config


def build_index_params():
    """声明向量索引与标量索引。

    向量索引用 HNSW + COSINE：唐诗短文本语义相似度用余弦更稳，
    M=16 / efConstruction=200 是中小规模集合的常用折中。
    标量字段建 INVERTED 索引，否则 author/genre 过滤会退化为全表扫描，
    几万条时查询会明显变慢。
    """
    index_params = MilvusClient.prepare_index_params()
    index_params.add_index(
        field_name="vector",
        index_type="HNSW",
        metric_type="COSINE",
        params={"M": 16, "efConstruction": 200},
    )
    for field in ("author", "genre", "tags"):
        index_params.add_index(field_name=field, index_type="INVERTED")
    return index_params


def ensure_collection(client: MilvusClient, recreate: bool) -> None:
    """确保集合存在，schema 与计划一致。

    recreate=True 时先 drop 再建；否则集合已存在就直接复用（不校验字段差异，
    因为本实验 schema 是定稿的，改字段应走 --recreate 全量重算）。
    """
    exists = client.has_collection(config.COLLECTION_NAME)
    if exists and recreate:
        client.drop_collection(config.COLLECTION_NAME)
        print(f"[info] 已删除旧集合 {config.COLLECTION_NAME}")
        exists = False
    if exists:
        print(f"[info] 复用已有集合 {config.COLLECTION_NAME}")
        return

    schema = client.create_schema(auto_id=False, enable_dynamic_field=False)
    # 主键：幂等键，长度足够容纳 tang:{uuid}:{idx}
    schema.add_field("chunk_id", DataType.VARCHAR, max_length=64, is_primary=True)
    schema.add_field("vector", DataType.FLOAT_VECTOR, dim=config.EMBED_DIM)
    schema.add_field("text", DataType.VARCHAR, max_length=2048)
    schema.add_field("poem_id", DataType.VARCHAR, max_length=64)
    schema.add_field("title", DataType.VARCHAR, max_length=128)
    schema.add_field("author", DataType.VARCHAR, max_length=128)
    schema.add_field("genre", DataType.VARCHAR, max_length=32)
    schema.add_field("tags", DataType.VARCHAR, max_length=128)
    schema.add_field("dynasty", DataType.VARCHAR, max_length=16)
    schema.add_field("chunk_index", DataType.INT64)
    schema.add_field("chunk_total", DataType.INT64)

    client.create_collection(
        collection_name=config.COLLECTION_NAME,
        schema=schema,
        index_params=build_index_params(),
    )
    print(f"[info] 已创建集合 {config.COLLECTION_NAME}")


def embed_batch(texts: list) -> list:
    """调用 Ollama 批量 embedding，返回与输入等长的向量列表。

    失败由调用方重试；这里只负责单次请求与结构校验。
    返回条数与输入不一致会直接抛错——错位灌库比失败更危险，
    因为它会把 A 文本的向量绑到 B 记录上，且难以事后发现。
    """
    resp = requests.post(
        f"{config.OLLAMA_BASE_URL}/api/embed",
        json={"model": config.EMBED_MODEL, "input": texts},
        timeout=config.EMBED_TIMEOUT,
    )
    resp.raise_for_status()
    vectors = resp.json().get("embeddings") or []
    if len(vectors) != len(texts):
        raise RuntimeError(f"embedding 返回条数不符：期望 {len(texts)}，实际 {len(vectors)}")
    return vectors


def embed_with_retry(texts: list):
    """带重试的批量 embedding。

    重试是必要的：Ollama 首次加载模型或显存抖动时会短暂失败，
    但重试次数必须封顶（EMBED_RETRY），否则单批卡住会让整个入库停滞。
    最终失败返回 None，由调用方记入失败清单并继续下一批。
    """
    for attempt in range(1, config.EMBED_RETRY + 1):
        try:
            return embed_batch(texts)
        except Exception as exc:  # noqa: BLE001 网络与模型错误都可能出现，统一重试
            print(f"[warn] embedding 第 {attempt} 次失败：{exc}")
            if attempt < config.EMBED_RETRY:
                time.sleep(2 * attempt)
    return None


def load_progress() -> dict:
    """读取断点进度：next_line 表示 chunks.jsonl 中下一个待处理的 0-based 行号。"""
    if config.PROGRESS_PATH.exists():
        with io.open(config.PROGRESS_PATH, "r", encoding="utf-8") as fp:
            return json.load(fp)
    return {"next_line": 0, "done": False}


def save_progress(progress: dict) -> None:
    """每批成功后落盘进度。

    写临时文件再替换，避免进程在写一半时被杀导致进度文件损坏、
    进而重复处理或错误跳过整段数据。
    """
    tmp = config.PROGRESS_PATH.with_suffix(".json.tmp")
    with io.open(tmp, "w", encoding="utf-8") as fp:
        json.dump(progress, fp, ensure_ascii=False)
    tmp.replace(config.PROGRESS_PATH)


def parse_args():
    """解析命令行参数。

    --recreate 重建集合（会重算全部向量）；
    --limit N  只处理前 N 个块，用于先小批量验证检索与 RAG 链路，
               不改变块的顺序，之后再跑全量会从断点继续。
    """
    recreate = "--recreate" in sys.argv
    limit = None
    if "--limit" in sys.argv:
        idx = sys.argv.index("--limit")
        if idx + 1 >= len(sys.argv):
            raise SystemExit("--limit 需要一个数字参数")
        limit = int(sys.argv[idx + 1])
    return recreate, limit


def main() -> None:
    recreate, limit = parse_args()
    if not config.CHUNKS_PATH.exists():
        raise SystemExit(f"缺少 {config.CHUNKS_PATH}，请先运行 03_chunk.py")

    client = MilvusClient(uri=config.MILVUS_URI)
    ensure_collection(client, recreate)
    if recreate and config.PROGRESS_PATH.exists():
        config.PROGRESS_PATH.unlink()

    # 先把所有块读进内存：约 6 万条、每条约 200 字节，占用完全可接受，
    # 换来的是可以按行号断点续跑，而不必每批重新扫文件。
    rows = []
    with io.open(config.CHUNKS_PATH, "r", encoding="utf-8") as fp:
        for line in fp:
            rows.append(json.loads(line))
    total = len(rows)
    # 本次处理的上界：--limit 时只跑前 N 条，否则跑完全部
    end = min(total, limit) if limit else total

    progress = load_progress()
    start = int(progress.get("next_line", 0))
    if start >= end:
        print(f"[info] 目标区间已处理完（上界 {end} 条），跳过入库")
        return
    print(f"[info] 块总数 {total}，本次区间 {start}~{end}")

    dim_checked = start > 0  # 断点续跑时首批已校验过维度
    written = 0

    with io.open(config.FAILED_PATH, "a", encoding="utf-8", newline="\n") as failed_fp:
        for offset in range(start, end, config.EMBED_BATCH):
            batch = rows[offset:min(offset + config.EMBED_BATCH, end)]
            texts = [r["text"] for r in batch]

            # 首批（或重建后首批）先校验维度：维度不符就立刻终止，
            # 否则整批写入会全部因 schema 不匹配而失败，白跑几小时。
            if not dim_checked:
                vectors = embed_with_retry(texts[:1])
                if vectors is None:
                    raise SystemExit("embedding 首批失败，终止入库")
                actual_dim = len(vectors[0])
                if actual_dim != config.EMBED_DIM:
                    raise SystemExit(
                        f"向量维度不符：期望 {config.EMBED_DIM}，实际 {actual_dim}，请检查模型配置"
                    )
                print(f"[info] 维度校验通过：{actual_dim}")
                dim_checked = True
                vectors = embed_with_retry(texts)
            else:
                vectors = embed_with_retry(texts)

            if vectors is None:
                # 整批失败：逐条记录，进度照常前进，避免一批坏数据卡死整个流程
                for r in batch:
                    failed_fp.write(json.dumps(
                        {"chunk_id": r["chunk_id"], "reason": "embedding 重试耗尽"},
                        ensure_ascii=False) + "\n")
                progress = {"next_line": offset + len(batch), "done": False}
                save_progress(progress)
                continue

            data = []
            for r, vec in zip(batch, vectors):
                data.append({
                    "chunk_id": r["chunk_id"],
                    "vector": vec,
                    "text": r["text"],
                    "poem_id": r["poem_id"],
                    "title": r["title"],
                    "author": r["author"],
                    "genre": r["genre"],
                    "tags": r["tags"],
                    "dynasty": r["dynasty"],
                    "chunk_index": r["chunk_index"],
                    "chunk_total": r["chunk_total"],
                })

            # upsert 而非 insert：同一 chunk_id 重复执行只覆盖，不产生重复行
            client.upsert(collection_name=config.COLLECTION_NAME, data=data)
            written += len(data)
            progress = {"next_line": offset + len(batch), "done": False}
            save_progress(progress)
            print(f"[info] 已写入 {offset + len(batch)}/{end}")

    client.flush(config.COLLECTION_NAME)
    # flush 后统计行数：只有与目标区间对上，才说明没有丢批
    client.load_collection(config.COLLECTION_NAME)
    stats = client.get_collection_stats(config.COLLECTION_NAME)
    row_count = int(stats.get("row_count", 0))
    print(f"[info] 本次写入 {written} 条，集合行数 {row_count}，目标上界 {end}")
    if row_count < end:
        print(f"[warn] 集合行数少于目标上界，差额 {end - row_count}，请查看 {config.FAILED_PATH}")

    # done 只在整个数据集都处理完时为真；--limit 试跑时保持 False，便于之后续跑全量
    progress["done"] = row_count >= total
    progress["row_count"] = row_count
    save_progress(progress)
    if progress["done"]:
        print("[info] 全量入库完成")
    elif limit:
        print(f"[info] 已按 --limit 写入前 {end} 条，之后可去掉参数续跑全量")
    else:
        print("[warn] 未达预期行数，可重跑续传")


if __name__ == "__main__":
    main()
