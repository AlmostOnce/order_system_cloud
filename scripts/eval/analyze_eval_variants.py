#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""D-EVAL 离线补充归因与候选过滤变体分析。

只读取已落盘的数据集快照（search_eval_v1.json）与首轮评测结果（search_eval_results.json），
在本地复用 run_search_eval.py 中的 matches_recheck / rrf_fuse / retrieval_metrics 纯函数重算：
  1) 两路候选先经意图过滤再做 RRF 融合（避免 ES 口味标签缺失候选进入融合池稀释向量名次）；
  2) 纯向量路先按意图过滤再取 Top10（区分「口味标签索引缺失」与「向量召回本身」的影响）；
  3) 先过滤 RRF + 结果过少时回退纯向量（验证兜底策略对结果缩水的修复效果）；
  4) 统计意图硬过滤导致 0 结果的比例与口味标签缺失归因；
  5) 汇总 LLM 槽位断言失败样例，供报告归因引用，不凭印象编造案例。

用法：python scripts/eval/analyze_eval_variants.py
"""
import json
from collections import Counter
from pathlib import Path

import run_search_eval as base

HERE = Path(__file__).resolve().parent
DATA_PATH = HERE / 'data' / 'search_eval_v1.json'
RESULTS_PATH = HERE / 'results' / 'search_eval_results.json'
OUT_PATH = HERE / 'results' / 'search_eval_variants.json'

STRATEGIES = [
    'rrf_both_filtered',
    'vector_intent_filtered',
    'rrf_filtered_vector_fallback',
]


def summarize_records(records, strategy_keys):
    """与主评测脚本完全一致的 overall / single_turn / multi_turn 汇总口径。"""
    summary = {}
    for key in strategy_keys:
        summary[key] = {}
        for scope in ('all', 'single_turn', 'multi_turn'):
            rows = [r for r in records if scope == 'all'
                    or (scope == 'single_turn' and not r['hasContext'])
                    or (scope == 'multi_turn' and r['hasContext'])]
            metric_rows = [base.retrieval_metrics(r['variants'][key], r['rel']) for r in rows]
            n = len(metric_rows)
            summary[key][scope] = {
                field: round(sum(m[field] for m in metric_rows) / n, 4)
                for field in ('hit5', 'hit10', 'mrr10', 'ndcg10', 'p10', 'returned')
            }
    return summary


def actual_field_value(intent, assertion_key):
    """把断言键映射到意图中的实际字段值，便于报告展示「期望 vs 实际」。"""
    mapping = {'keywordAny': 'keywords', 'requireTaste': 'tasteTags', 'forbidExcludeTaste': 'excludeTasteTags'}
    return intent[mapping.get(assertion_key, assertion_key)]


def main():
    dataset = json.loads(DATA_PATH.read_text(encoding='utf-8'))
    result_doc = json.loads(RESULTS_PATH.read_text(encoding='utf-8'))
    products = dataset['products']
    ds_by_id = {c['id']: c for c in dataset['cases']}
    # 与生产覆盖探测一致：索引无覆盖的包含类口味标签在 recheck 阶段跳过硬过滤。
    covered_taste_tags = {t for p in products.values() for t in p['tasteTags']}

    variant_records = []
    zero_result_llm = 0
    zero_result_rule = 0
    flavor_filter_cases = 0
    flavor_filter_empty = 0

    for r in result_doc['cases']:
        prod = r['prodInput']
        raw_intent = r['llmIntent'] if r['llmIntent'] is not None else base.normalize_basic({})
        # llmIntent 在结果 JSON 中价格以字符串落盘，matches_recheck 内部用 Decimal 比较，先转回 Decimal
        intent = dict(raw_intent)
        intent['minPrice'] = base.to_decimal(intent['minPrice'])
        intent['maxPrice'] = base.to_decimal(intent['maxPrice'])
        wid, cid = prod['effectiveWindowId'], prod['effectiveCategoryId']
        kw, vec = prod['keywordPool'], prod['vectorPool']

        # 变体 A：两路候选都先过意图 recheck，再融合取前 10（无覆盖口味标签按生产口径跳过硬过滤）
        kw_ok = [k for k in kw if base.matches_recheck(k, intent, products, wid, cid,
                                                       covered_taste_tags=covered_taste_tags)]
        vec_ok = [k for k in vec if base.matches_recheck(k, intent, products, wid, cid,
                                                         covered_taste_tags=covered_taste_tags)]
        both_filtered = base.rrf_fuse(kw_ok, vec_ok, 1.0, 1.0, 60)[:10]

        # 变体 B：纯向量候选按意图 recheck 过滤后取前 10
        vec_only_filtered = vec_ok[:10]

        # 变体 C：两路过滤后 RRF 结果为空时回退到向量原序（不施加硬口味标签过滤，避免口味缺失直接空集）
        fallback = list(both_filtered)
        if not fallback:
            fallback = list(vec[:10])

        variants = {
            'rrf_both_filtered': both_filtered,
            'vector_intent_filtered': vec_only_filtered,
            'rrf_filtered_vector_fallback': fallback,
        }
        variant_records.append({'id': r['id'], 'hasContext': r['hasContext'], 'variants': variants, 'rel': r['rel']})

        es_llm_res = r['results']['intent_es_llm']
        if not es_llm_res:
            zero_result_llm += 1
        if not r['results']['intent_es_rule']:
            zero_result_rule += 1
        if intent and any(t.startswith('FLAVOR:') for t in intent['tasteTags']):
            flavor_filter_cases += 1
            if not es_llm_res:
                flavor_filter_empty += 1

    summary = summarize_records(variant_records, STRATEGIES)

    # 统计 LLM 失败断言字段分布与典型失败样例
    field_fail_counts = Counter()
    field_total_counts = Counter()
    fail_samples = []
    for r in result_doc['cases']:
        exp = r['expectIntent']
        intent = r['llmIntent']
        if intent is not None:
            intent = dict(intent, minPrice=base.to_decimal(intent['minPrice']), maxPrice=base.to_decimal(intent['maxPrice']))
        checks = base.check_assertions(intent, exp) if intent else {k: False for k in exp}
        failed = [k for k, ok in checks.items() if not ok]
        for k in exp:
            field_total_counts[k] += 1
        for k in failed:
            field_fail_counts[k] += 1
        if failed:
            fail_samples.append({
                'id': r['id'],
                'category': r['category'],
                'query': r['query'],
                'context': (ds_by_id[r['id']].get('context') or [])[-1:],
                'failedFields': failed,
                'expected': {k: exp[k] for k in failed},
                'actual': (dict((k, actual_field_value(intent, k)) for k in failed) if intent else None),
                'keywordsActual': intent['keywords'] if intent else None,
            })

    cat_slot = Counter()
    cat_slot_total = Counter()
    for r in result_doc['cases']:
        cat_slot_total[r['category']] += 1
        raw_i = r['llmIntent']
        i2 = dict(raw_i, minPrice=base.to_decimal(raw_i['minPrice']), maxPrice=base.to_decimal(raw_i['maxPrice'])) if raw_i else None
        checks = base.check_assertions(i2, r['expectIntent']) if i2 else {}
        if checks and not all(checks.values()):
            cat_slot[r['category']] += 1

    # 关键词粒度归因：keywordAny 严格口径要求模型把「黄焖鸡」作为独立列表项，
    # 但模型常完整保留原词「黄焖鸡米饭」（对检索反而更精确），补充子串包含口径避免把粒度差异误读为抽取失败。
    kw_strict = kw_relaxed = kw_total = 0
    hard_slot_cases = hard_slot_pass = 0
    all_pass_relaxed_strict = all_pass_relaxed_relaxed = 0
    for r in result_doc['cases']:
        raw_i = r['llmIntent']
        i2 = dict(raw_i, minPrice=base.to_decimal(raw_i['minPrice']), maxPrice=base.to_decimal(raw_i['maxPrice']))
        exp = r['expectIntent']
        checks = base.check_assertions(i2, exp)
        all_pass_relaxed_strict += 1 if all(checks.values()) else 0
        hard_checks = {k: v for k, v in checks.items() if k != 'keywordAny'}
        if hard_checks:
            hard_slot_cases += 1
            hard_slot_pass += 1 if all(hard_checks.values()) else 0
        relaxed_ok = all(hard_checks.values())
        if 'keywordAny' in exp:
            kws = i2['keywords']
            kw_total += 1
            kw_strict += 1 if checks['keywordAny'] else 0
            sub_ok = any(e in k for e in exp['keywordAny'] for k in kws)
            kw_relaxed += 1 if sub_ok else 0
            relaxed_ok = relaxed_ok and sub_ok
        all_pass_relaxed_relaxed += 1 if relaxed_ok else 0

    out = {
        'keywordGranularityAttribution': {
            'keywordAnyStrictExactItem': round(kw_strict / kw_total, 4),
            'keywordAnyRelaxedSubstring': round(kw_relaxed / kw_total, 4),
            'keywordAnyTotal': kw_total,
            'hardSlotAllPassExcludingKeyword': round(hard_slot_pass / hard_slot_cases, 4),
            'hardSlotCases': hard_slot_cases,
            'allAssertionsPassStrictKeyword': round(all_pass_relaxed_strict / len(result_doc['cases']), 4),
            'allAssertionsPassRelaxedKeyword': round(all_pass_relaxed_relaxed / len(result_doc['cases']), 4),
        },
        'variantRetrieval': summary,
        'baselineReference': {
            k: v['all'] for k, v in result_doc['summary']['retrieval'].items()
        },
        'hardFilterDiagnostics': {
            'intentEsLlmZeroResultCases': zero_result_llm,
            'intentEsRuleZeroResultCases': zero_result_rule,
            'llmFlavorTasteTagCases': flavor_filter_cases,
            'llmFlavorTasteTagEmptyResultCases': flavor_filter_empty,
        },
        'llmSlotFailures': {
            'failedByField': dict(field_fail_counts),
            'totalByField': dict(field_total_counts),
            'failedByCategory': {k: {'failed': cat_slot.get(k, 0), 'total': v} for k, v in cat_slot_total.items()},
            'samples': fail_samples,
        },
    }
    OUT_PATH.write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding='utf-8')
    print(json.dumps({k: v for k, v in out.items() if k != 'llmSlotFailures'}, ensure_ascii=False, indent=2))
    print('llm failures by category:', json.dumps(out['llmSlotFailures']['failedByCategory'], ensure_ascii=False))
    print('llm failures by field:', out['llmSlotFailures']['failedByField'])
    print('saved:', OUT_PATH)


if __name__ == '__main__':
    main()
