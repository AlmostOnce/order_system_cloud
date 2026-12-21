"""阶段 7：跑评估集，输出可重复的指标。

职责：
    对 eval/queries.jsonl 中的每类查询分别算指标，并把结果写进 eval/results.md：
    - quote / theme：Recall@1/5/10 与 MRR，分别对纯向量、纯 BM25、RRF 三路统计；
    - filter：TopK 结果中同时满足作者与体裁的比例（过滤是否真的生效）；
    - refuse：RAG 回答是否拒答（检查是否出现拒答措辞，而不是看答案像不像）。

边界：
    指标只依赖固定查询集与固定检索配置，不调用模型自评，保证可重复；
    refuse 类要调用本地对话模型，可用 --skip-rag 跳过。

用法：
    python 08_evaluate.py
    python 08_evaluate.py --skip-rag
"""

import argparse
import importlib.util
import io
import json
from pathlib import Path

import config


def _load_script(filename: str, module_name: str):
    """按文件路径加载数字开头的脚本，复用其检索实现。"""
    path = Path(__file__).resolve().parent / filename
    spec = importlib.util.spec_from_file_location(module_name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


# 复用阶段 5、6 的实现，避免评估脚本另写一套检索逻辑导致口径不一致
_hybrid = _load_script("06_hybrid.py", "tang_hybrid")
_rag = _load_script("07_rag.py", "tang_rag")

# RAG 回答里出现这些措辞即视为正确拒答；这与提示词中的标准动作一一对应
REFUSAL_MARKERS = ["未在资料中", "没有找到", "不在唐诗资料范围", "无法回答", "资料中没有"]


def read_ingested_limit() -> int:
    """读已入库块数。

    BM25 检索全量文本，而 Milvus 可能只导入了前 N 块。
    为了让三路检索在同一语料上比较，这里把 BM25 语料也截到同样的 N 条；
    否则 BM25 会凭「库里根本没有的块」赢下指标，结论不成立。
    """
    path = config.PROGRESS_PATH
    if not path.exists():
        return 10 ** 9
    with io.open(path, "r", encoding="utf-8") as fp:
        return int(json.load(fp).get("next_line", 0)) or 10 ** 9


def load_queries() -> list:
    """读取评估查询集，保持文件顺序。"""
    rows = []
    with io.open(config.EVAL_DIR / "queries.jsonl", "r", encoding="utf-8") as fp:
        for line in fp:
            line = line.strip()
            if line:
                rows.append(json.loads(line))
    return rows


def match(hit: dict, query: dict) -> bool:
    """判断一条检索结果是否算命中。

    quote / theme 按期望 poem_id 判定（一首诗被切成多块时，任一一块命中即可）；
    filter 按作者 + 体裁判定，因为这类查询考察的是过滤是否生效。
    """
    if query["type"] in ("quote", "theme"):
        return hit.get("poem_id") in set(query.get("expected_poem_ids") or [])
    if query["type"] == "filter":
        return hit.get("author") == query.get("expect_author") and hit.get("genre") == query.get("expect_genre")
    return False


def first_hit_rank(hits: list, query: dict):
    """返回第一个命中结果的名次（从 1 开始），没命中返回 None。"""
    for rank, hit in enumerate(hits, start=1):
        if match(hit, query):
            return rank
    return None


def eval_retrieval(queries: list, index, topk_max: int, corpus_size: int) -> dict:
    """统计 quote / theme / filter 三类指标。

    Recall@K：TopK 里只要有一块命中即算召回，适合「找得到这首诗」这种目标；
    MRR：只看第一个命中的名次，衡量排序质量，避免 Top10 里命中却排在后面被高估。
    """
    channels = {
        "纯向量": lambda q: _hybrid.vector_search(q["query"], topk=topk_max, author=q.get("expect_author", ""), genre=q.get("expect_genre", "")),
        "纯BM25": lambda q: index.search(q["query"], topk=topk_max, author=q.get("expect_author", ""), genre=q.get("expect_genre", "")),
        "RRF混合": lambda q: _hybrid.hybrid_search(q["query"], index, topk=topk_max, author=q.get("expect_author", ""), genre=q.get("expect_genre", "")),
    }

    summary = {}
    details = []
    for name, runner in channels.items():
        recall = {1: 0, 5: 0, 10: 0}
        mrr_sum = 0.0
        filtered_total = 0
        filtered_ok = 0
        evaluated = 0
        for query in queries:
            hits = runner(query)
            if query["type"] == "filter":
                # filter 类不看 poem_id，检查返回结果是否都满足过滤条件
                filtered_total += len(hits)
                filtered_ok += sum(
                    1 for h in hits
                    if h.get("author") == query.get("expect_author") and h.get("genre") == query.get("expect_genre")
                )
                continue
            evaluated += 1
            rank = first_hit_rank(hits, query)
            for k in recall:
                if rank is not None and rank <= k:
                    recall[k] += 1
            if rank is not None:
                mrr_sum += 1.0 / rank
            details.append({
                "channel": name,
                "query": query["query"],
                "type": query["type"],
                "rank": rank,
                "top1": (hits[0].get("title") if hits else None),
                "top1_author": (hits[0].get("author") if hits else None),
            })
        summary[name] = {
            "evaluated": evaluated,
            "recall@1": round(recall[1] / evaluated, 3) if evaluated else 0.0,
            "recall@5": round(recall[5] / evaluated, 3) if evaluated else 0.0,
            "recall@10": round(recall[10] / evaluated, 3) if evaluated else 0.0,
            "mrr": round(mrr_sum / evaluated, 3) if evaluated else 0.0,
            "filter_pass_rate": round(filtered_ok / filtered_total, 3) if filtered_total else None,
            "corpus_size": corpus_size,
        }
    return {"summary": summary, "details": details}


def eval_refusal(queries: list) -> dict:
    """对 refuse 类问题跑 RAG，检查模型是否老实拒答。

    判定用措辞匹配而不是模型自评：措辞来自提示词里约定的标准动作，
    可重复、可核对；答案若编出诗句，通常不会出现这些措辞。
    """
    results = []
    ok = 0
    for query in queries:
        result = _rag.answer(query["query"], _hybrid.get_index())
        text = result["answer"]
        refused = any(marker in text for marker in REFUSAL_MARKERS)
        ok += 1 if refused else 0
        results.append({
            "query": query["query"],
            "refused": refused,
            "answer": text[:120],
        })
    return {
        "total": len(queries),
        "refused": ok,
        "accuracy": round(ok / len(queries), 3) if queries else None,
        "details": results,
    }


def write_report(payload: dict) -> Path:
    """把指标写成 Markdown，便于前后对比。

    报告只放数字与「当前配置」，结论解释留给人读，
    避免把一次实验的偶然结果写成通行结论。
    """
    path = config.EVAL_DIR / "results.md"
    lines = ["# 唐诗 RAG 评估结果", ""]
    lines.append(f"- 集合：`{config.COLLECTION_NAME}`")
    lines.append(f"- 向量模型：`{config.EMBED_MODEL}`（{config.EMBED_DIM} 维）")
    lines.append(f"- 生成模型：`{config.CHAT_MODEL}`")
    lines.append(f"- 切块参数：短诗 <= {config.SHORT_POEM_MAX_CHARS} 字整首一块，长诗窗口 {config.CHUNK_SENTENCES} 联、重叠 {config.CHUNK_OVERLAP} 联")
    lines.append("")
    lines.append("## 检索指标")
    lines.append("")
    lines.append("| 通道 | 语料块数 | Recall@1 | Recall@5 | Recall@10 | MRR | 过滤命中率 |")
    lines.append("|---|---|---|---|---|---|---|")
    for name, stat in payload["retrieval"]["summary"].items():
        filter_rate = stat["filter_pass_rate"]
        lines.append(
            f"| {name} | {stat['corpus_size']} | {stat['recall@1']} | {stat['recall@5']} | "
            f"{stat['recall@10']} | {stat['mrr']} | {filter_rate if filter_rate is not None else '-'} |"
        )
    lines.append("")
    if payload.get("refusal"):
        ref = payload["refusal"]
        lines.append("## 拒答")
        lines.append("")
        lines.append(f"- 应拒答 {ref['total']} 条，正确拒答 {ref['refused']} 条，准确率 {ref['accuracy']}")
        lines.append("")
        for item in ref["details"]:
            mark = "拒答" if item["refused"] else "未拒答"
            lines.append(f"- {mark}：{item['query']} -> {item['answer']}")
        lines.append("")
    lines.append("## 未命中明细（RRF 混合）")
    lines.append("")
    misses = [d for d in payload["retrieval"]["details"] if d["channel"] == "RRF混合" and d["rank"] is None]
    if not misses:
        lines.append("无")
    else:
        for item in misses:
            top1 = f"{item['top1']}·{item['top1_author']}" if item["top1"] else "-"
            lines.append(f"- [{item['type']}] {item['query']} -> Top1 为 {top1}")
    lines.append("")
    with io.open(path, "w", encoding="utf-8") as fp:
        fp.write("\n".join(lines))
    return path


def main() -> None:
    parser = argparse.ArgumentParser(description="唐诗 RAG 评估")
    parser.add_argument("--skip-rag", action="store_true", help="跳过拒答评估，不调用生成模型")
    parser.add_argument("--topk", type=int, default=10, help="检索上限，Recall@K 的 K 不超过它")
    args = parser.parse_args()

    queries = load_queries()
    limit = read_ingested_limit()

    # BM25 语料与已入库规模对齐，保证三路检索在同一批块上比较
    rows = _hybrid.load_corpus()[:limit]
    index = _hybrid.Bm25Index(rows)
    print(f"[info] BM25 语料 {len(rows)} 块，评估查询 {len(queries)} 条")

    retrieval = eval_retrieval(queries, index, args.topk, len(rows))
    refusal = None
    if not args.skip_rag:
        refuse_queries = [q for q in queries if q["type"] == "refuse"]
        refusal = eval_refusal(refuse_queries)

    path = write_report({"retrieval": retrieval, "refusal": refusal})
    print(json.dumps(retrieval["summary"], ensure_ascii=False, indent=2))
    if refusal:
        print(json.dumps({k: v for k, v in refusal.items() if k != "details"}, ensure_ascii=False))
    print(f"[info] 报告已写入 {path}")


if __name__ == "__main__":
    main()
