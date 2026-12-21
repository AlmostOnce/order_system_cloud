"""阶段 6：检索增强生成（RAG），回答必须带出处且不许编造。

职责：
    先用混合检索取出 TopK 诗句，再把它们作为唯一资料交给本地对话模型，
    要求模型只依据资料回答、必须写明「《诗题》· 作者」、资料不足就说没找到。

边界：
    不训练、不微调，只做提示词约束；不把模型输出直接当事实，
    每条结论都要求对应到检索到的块，便于人工核对。

用法：
    python 07_rag.py "写秋天思乡的诗有哪些？"
    python 07_rag.py --demo    依次跑三个反例，检查是否会编造
"""

import argparse
import importlib.util
from pathlib import Path

import requests

import config


def _load_hybrid_module():
    """加载 06_hybrid.py。

    脚本名以数字开头，不能直接 import，按文件路径加载以复用同一份检索实现。
    """
    path = Path(__file__).resolve().parent / "06_hybrid.py"
    spec = importlib.util.spec_from_file_location("tang_hybrid", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


_hybrid = _load_hybrid_module()
get_index = _hybrid.get_index
hybrid_search = _hybrid.hybrid_search

# 系统提示词是这套实验的关键：把「只依据资料」写成硬约束，
# 并明确要求资料不足时的标准动作，否则小模型会顺着常识续写。
SYSTEM_PROMPT = (
    "你是唐诗资料助手。只能依据【资料】中的诗句回答问题。\n"
    "规则：\n"
    "1. 引用诗句时必须写明出处，格式为《诗题》· 作者；\n"
    "2. 资料里没有的诗、没有的作者信息，直接回答「未在资料中找到」，不要补充资料外的知识；\n"
    "3. 与唐诗无关的问题，回答「这个问题不在唐诗资料范围内」。"
)

# 三个反例：不存在的诗、超范围问题、小传缺失。
# 设计意图是验证模型在缺资料时是否老实说没有，而不是编一个像样的答案。
DEMO_CASES = [
    "李白的《静夜思其二》写了什么？",
    "今天天气怎么样？",
    "杜甫的祖父是谁？",
]


def build_context(hits: list) -> str:
    """把检索结果拼成编号资料块。

    编号是为了让模型在回答里能对上出处；块文本已包含标题与作者，
    不再额外拼标签，避免模型把标签也当成诗句内容抄进答案。
    """
    lines = []
    for idx, hit in enumerate(hits, start=1):
        lines.append(f"【资料{idx}】\n{hit['text']}")
    return "\n\n".join(lines)


def build_user_prompt(question: str, hits: list) -> str:
    """组装用户消息：问题在前，资料在后。"""
    return f"问题：{question}\n\n【资料】\n{build_context(hits)}\n\n请依据以上资料回答。"


def call_chat(prompt: str) -> str:
    """调用本地对话模型。

    temperature=0：同一问题的回答尽量稳定，评估才有可比性；
    think=False：qwen3 系列默认会先输出思考过程，本实验只要最终答案。
    """
    resp = requests.post(
        f"{config.OLLAMA_BASE_URL}/api/chat",
        json={
            "model": config.CHAT_MODEL,
            "messages": [
                {"role": "system", "content": SYSTEM_PROMPT},
                {"role": "user", "content": prompt},
            ],
            "stream": False,
            "think": False,
            "options": {"temperature": 0, "num_predict": 512},
        },
        timeout=config.EMBED_TIMEOUT,
    )
    resp.raise_for_status()
    return (resp.json().get("message") or {}).get("content", "").strip()


def answer(question: str, index, topk: int = None) -> dict:
    """完整问答流程：检索 → 组装提示 → 生成 → 附引用。"""
    hits = hybrid_search(question, index, topk=topk or config.TOP_K)
    text = call_chat(build_user_prompt(question, hits))
    return {"question": question, "answer": text, "citations": hits}


def print_answer(result: dict) -> None:
    """打印答案与引用清单：引用必须能对应到具体块，才便于核对是否编造。"""
    print(f"\n问：{result['question']}")
    print(f"答：{result['answer']}")
    print("引用：")
    for idx, hit in enumerate(result["citations"], start=1):
        print(f"  [{idx}] 《{hit['title']}》· {hit['author']}  {hit['chunk_id']}")


def main() -> None:
    parser = argparse.ArgumentParser(description="唐诗 RAG 问答")
    parser.add_argument("question", nargs="?", default="", help="问题")
    parser.add_argument("--topk", type=int, default=config.TOP_K)
    parser.add_argument("--demo", action="store_true", help="跑三个反例")
    args = parser.parse_args()

    index = get_index()
    if args.demo:
        for question in DEMO_CASES:
            print_answer(answer(question, index, args.topk))
        return

    if not args.question:
        raise SystemExit("请给出问题，或用 --demo")
    print_answer(answer(args.question, index, args.topk))


if __name__ == "__main__":
    main()
