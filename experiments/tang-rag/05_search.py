"""阶段 4：向量检索与标量过滤。

职责：
    把一句自然语言查询向量化，在 Milvus 里按余弦相似度取 TopK，
    并支持按作者、体裁、题材做标量过滤。

边界：
    只读实验集合，不写任何数据；不做 BM25（那是 06_hybrid.py 的事）。

用法：
    python 05_search.py "海上生明月"
    python 05_search.py "秋天思乡" --author 杜甫 --topk 5
    python 05_search.py "送别" --genre 七言绝句
"""

import argparse

import requests
from pymilvus import MilvusClient

import config

# 检索时需要的字段：text 用于展示，其余用于给出处与过滤核对
OUTPUT_FIELDS = ["chunk_id", "text", "title", "author", "genre", "tags", "poem_id", "chunk_index", "chunk_total"]


def embed_query(text: str) -> list:
    """把查询语句转成向量。

    必须与入库使用同一模型、同一维度，否则空间不一致，相似度毫无意义。
    这里只嵌 1 条，因此不需要分批。
    """
    resp = requests.post(
        f"{config.OLLAMA_BASE_URL}/api/embed",
        json={"model": config.EMBED_MODEL, "input": [text]},
        timeout=config.EMBED_TIMEOUT,
    )
    resp.raise_for_status()
    vectors = resp.json().get("embeddings") or []
    if not vectors:
        raise RuntimeError("查询向量为空")
    if len(vectors[0]) != config.EMBED_DIM:
        raise RuntimeError(f"查询向量维度不符：{len(vectors[0])}")
    return vectors[0]


def build_expr(author: str, genre: str, tags: str) -> str:
    """拼标量过滤表达式。

    Milvus 的 expr 是字符串拼接，但这里拼的只是字段名与固定语法，
    用户输入的值一律走 in [...] 列表参数由服务端解析；
    过滤字段建了 INVERTED 索引，过滤不会退化成全表扫描。
    表达式为空时返回 None，表示不过滤。
    """
    parts = []
    if author:
        parts.append(f'author in ["{author}"]')
    if genre:
        parts.append(f'genre in ["{genre}"]')
    if tags:
        # tags 是逗号拼接字符串，用 like 做包含匹配，够实验使用
        parts.append(f'tags like "%{tags}%"')
    return " and ".join(parts) if parts else None


def search(query: str, topk: int = None, author: str = "", genre: str = "", tags: str = "") -> list:
    """执行一次向量检索，返回结果列表。

    先 load 再 search：集合未加载时直接检索会报 collection not loaded。
    load 是幂等的，重复调用没有副作用。
    """
    client = MilvusClient(uri=config.MILVUS_URI)
    client.load_collection(config.COLLECTION_NAME)

    vector = embed_query(query)
    expr = build_expr(author, genre, tags)
    results = client.search(
        collection_name=config.COLLECTION_NAME,
        data=[vector],
        limit=topk or config.TOP_K,
        # pymilvus 3.x 用 filter 传标量过滤条件（2.x 的 expr 已改名）
        filter=expr or "",
        output_fields=OUTPUT_FIELDS,
        search_params={"metric_type": "COSINE", "params": {"ef": 64}},
    )
    hits = []
    for item in results[0]:
        entity = item.get("entity") or {}
        hits.append({
            "score": round(float(item.get("distance", 0)), 4),
            # chunk_id 是混合检索做结果对齐的键，必须带出来
            "chunk_id": entity.get("chunk_id"),
            "title": entity.get("title"),
            "author": entity.get("author"),
            "genre": entity.get("genre"),
            "text": entity.get("text"),
            "poem_id": entity.get("poem_id"),
            "chunk_index": entity.get("chunk_index"),
            "chunk_total": entity.get("chunk_total"),
        })
    return hits


def print_hits(query: str, hits: list) -> None:
    """把结果打印成人能读的形式：出处在前，诗句在后。"""
    print(f"\n查询：{query}")
    for rank, hit in enumerate(hits, start=1):
        head = f"{rank}. {hit['score']:.4f}  《{hit['title']}》· {hit['author']}  [{hit['genre']}]"
        if (hit.get("chunk_total") or 1) > 1:
            head += f"  块 {hit['chunk_index'] + 1}/{hit['chunk_total']}"
        print(head)
        for line in (hit["text"] or "").split("\n")[1:]:
            print(f"     {line}")
    print()


def main() -> None:
    parser = argparse.ArgumentParser(description="唐诗向量检索")
    parser.add_argument("query", help="查询语句或诗句片段")
    parser.add_argument("--topk", type=int, default=config.TOP_K)
    parser.add_argument("--author", default="", help="按作者过滤，如 李白")
    parser.add_argument("--genre", default="", help="按体裁过滤，如 七言绝句")
    parser.add_argument("--tags", default="", help="按题材标签包含过滤，如 思乡")
    args = parser.parse_args()

    hits = search(args.query, topk=args.topk, author=args.author, genre=args.genre, tags=args.tags)
    print_hits(args.query, hits)


if __name__ == "__main__":
    main()
