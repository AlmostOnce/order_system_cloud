"""阶段 5：BM25 全文检索与 RRF 混合排序。

职责：
    补上向量检索的短板——「凭一句诗找全诗」这类精确字面匹配，
    向量检索常召回一堆意象相近却不相干的诗，BM25 能直接命中原文。
    两路结果用 RRF 融合，而不是把余弦相似度和 BM25 分数直接相加，
    因为两者量纲不同，直接相加等于让分数范围大的一路主导排序。

边界：
    只读 chunks.jsonl 与 Milvus 实验集合；BM25 索引只存在内存，不落盘、不写库。

用法：
    python 06_hybrid.py "海上生明月"
    python 06_hybrid.py "寒辞去冬雪" --topk 5 --compare
"""

import argparse
import importlib.util
import json
import re
from pathlib import Path

import jieba
from rank_bm25 import BM25Okapi

import config


def _load_search_module():
    """加载 05_search.py。

    脚本名以数字开头，不是合法的 Python 模块名，无法直接 import，
    因此用 importlib 按文件路径加载，复用同一份检索实现而不是复制代码。
    """
    path = Path(__file__).resolve().parent / "05_search.py"
    spec = importlib.util.spec_from_file_location("tang_search", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


_search = _load_search_module()
vector_search = _search.search

# 只保留汉字与数字参与分词：标点在 BM25 里没有区分度，反而制造噪声
_TOKEN_KEEP_RE = re.compile(r"[\u4e00-\u9fff0-9]+")


def tokenize(text: str) -> list:
    """把诗句切成 BM25 用的词序列。

    先按非汉字字符切段，再用 jieba 精确模式分词。
    对古诗来说 jieba 的分词并不完美（「寒辞」「去冬雪」这类组合常被切碎），
    但 BM25 是字面匹配，切碎了仍然能靠单字词召回，比不切好。
    """
    pieces = _TOKEN_KEEP_RE.findall(text)
    tokens = []
    for piece in pieces:
        tokens.extend(jieba.lcut(piece))
    return [t for t in tokens if t.strip()]


def load_corpus() -> list:
    """读取全部块，构造可检索的内存语料。

    必须读全量 6 万块，而不是只读已入库的前一千块：
    BM25 检索的是文本本身，与 Milvus 里有没有向量无关。
    但为了让混合检索的两路结果可比，调用方会传入与集合一致的过滤条件。
    """
    rows = []
    with open(config.CHUNKS_PATH, "r", encoding="utf-8") as fp:
        for line in fp:
            rows.append(json.loads(line))
    return rows


class Bm25Index:
    """内存 BM25 索引。

    语料固定不变，因此索引只构建一次；后续查询复用。
    构建成本主要在 jieba 分词，全量约 6 万块，属于一次性开销。
    """

    def __init__(self, rows: list):
        self.rows = rows
        corpus_tokens = []
        for row in rows:
            # 块文本首行是「《诗题》— 作者」，也参与索引，
            # 这样查询「李白的送别诗」时作者名能贡献匹配分
            corpus_tokens.append(tokenize(row["text"]))
        self.tokenized = corpus_tokens
        self.bm25 = BM25Okapi(corpus_tokens)

    def search(self, query: str, topk: int, author: str = "", genre: str = "") -> list:
        """返回 BM25 TopK，附带元数据。

        过滤在打分之后做：先取一个较大的候选池，再按作者/体裁筛选，
        避免为每种过滤条件重建索引。候选池取 topk*20，足够覆盖常见过滤场景。
        """
        q_tokens = tokenize(query)
        if not q_tokens:
            return []
        scores = self.bm25.get_scores(q_tokens)
        pool = min(len(scores), max(topk * 20, 200))
        # 取分数最高的候选池下标
        order = sorted(range(len(scores)), key=lambda i: scores[i], reverse=True)[:pool]

        hits = []
        for idx in order:
            row = self.rows[idx]
            if author and row["author"] != author:
                continue
            if genre and row["genre"] != genre:
                continue
            hits.append({
                "score": float(scores[idx]),
                "chunk_id": row["chunk_id"],
                "title": row["title"],
                "author": row["author"],
                "genre": row["genre"],
                "text": row["text"],
                "poem_id": row["poem_id"],
                "chunk_index": row["chunk_index"],
                "chunk_total": row["chunk_total"],
            })
            if len(hits) >= topk:
                break
        return hits


_INDEX_CACHE = {}


def get_index() -> "Bm25Index":
    """进程内复用同一份 BM25 索引。

    构建一次要分词 6 万块，评估脚本会反复检索，
    重复构建纯属浪费，因此缓存到模块级变量。
    """
    if "index" not in _INDEX_CACHE:
        _INDEX_CACHE["index"] = Bm25Index(load_corpus())
    return _INDEX_CACHE["index"]


def rrf_fuse(result_lists: list, k: int = None) -> list:
    """用 RRF 融合多路检索结果。

    公式：score(d) = Σ 1 / (k + rank_i(d))，rank 从 1 开始，k 默认 60。
    k 的作用是压平名次差异：k 越大，头部与尾部的分差越小，
    防止某一路的 Top1 凭一己之力压死另一路的高质量结果。
    返回按融合分降序排列的块，保留首次出现时的元数据。
    """
    k = k or config.RRF_K
    fused = {}
    for results in result_lists:
        for rank, item in enumerate(results, start=1):
            key = item.get("chunk_id")
            if not key:
                continue
            entry = fused.setdefault(key, {"item": item, "score": 0.0})
            entry["score"] += 1.0 / (k + rank)
    ordered = sorted(fused.values(), key=lambda x: x["score"], reverse=True)
    return [dict(entry["item"], rrf_score=round(entry["score"], 6)) for entry in ordered]


def hybrid_search(query: str, index: Bm25Index, topk: int = None,
                  author: str = "", genre: str = "") -> list:
    """先各取一批，再融合，最后截断到 TopK。

    单路各取 topk*3：融合需要比最终结果更宽的候选池，
    否则 RRF 只能在对齐得很好的少量结果里做选择，发挥不出互补作用。
    """
    topk = topk or config.TOP_K
    fetch = topk * 3
    vec_hits = vector_search(query, topk=fetch, author=author, genre=genre)
    bm25_hits = index.search(query, topk=fetch, author=author, genre=genre)
    return rrf_fuse([vec_hits, bm25_hits])[:topk]


def print_list(name: str, hits: list) -> None:
    """按通道打印结果，便于肉眼对比两路的差异。"""
    print(f"--- {name} ---")
    for rank, hit in enumerate(hits, start=1):
        score = hit.get("rrf_score", hit.get("score"))
        print(f"{rank}. {score:.4f}  《{hit['title']}》· {hit['author']}")
        first_line = (hit["text"] or "").split("\n")[1] if "\n" in (hit["text"] or "") else ""
        print(f"     {first_line}")


def main() -> None:
    parser = argparse.ArgumentParser(description="BM25 + RRF 混合检索")
    parser.add_argument("query")
    parser.add_argument("--topk", type=int, default=config.TOP_K)
    parser.add_argument("--author", default="")
    parser.add_argument("--genre", default="")
    parser.add_argument("--compare", action="store_true", help="打印纯向量、纯 BM25、RRF 三组结果")
    args = parser.parse_args()

    index = Bm25Index(load_corpus())
    if args.compare:
        vec_hits = vector_search(args.query, topk=args.topk, author=args.author, genre=args.genre)
        bm25_hits = index.search(args.query, topk=args.topk, author=args.author, genre=args.genre)
        print_list("纯向量", vec_hits)
        print_list("纯 BM25", bm25_hits)
        print_list("RRF 混合", hybrid_search(args.query, index, args.topk, args.author, args.genre))
        return

    print_list("RRF 混合", hybrid_search(args.query, index, args.topk, args.author, args.genre))


if __name__ == "__main__":
    main()
