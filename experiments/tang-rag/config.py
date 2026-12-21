"""唐诗 RAG 实验的全局配置。

职责：集中收敛所有可调参数（数据目录、Milvus 连接、embedding 模型、批次大小），
避免各脚本各自硬编码。任何脚本都必须从这里取值，改参数只改这一处。

边界：本文件不连接任何服务、不做任何 I/O，只声明常量；
      所有实验脚本导入它，但不得反向依赖其他脚本。
"""

import os
from pathlib import Path

# ---------- 目录布局 ----------
# BASE_DIR 指向本实验目录（experiments/tang-rag），所有相对产物都基于它，
# 这样无论从哪个工作目录启动脚本，产物位置都固定不变。
BASE_DIR = Path(__file__).resolve().parent
DATA_DIR = BASE_DIR / "data"
EVAL_DIR = BASE_DIR / "eval"

# ---------- 数据集位置 ----------
# 原始数据为开源仓库 chinese-poetry 的「全唐诗」目录。
# 用环境变量覆盖，便于换机器时不改代码；默认指向本机已下载的位置。
DATASET_DIR = Path(
    os.environ.get(
        "TANG_DATASET_DIR",
        r"F:\chinese-poetry-master\chinese-poetry-master\全唐诗",
    )
)

# 只摄入唐诗：poet.tang.*.json 为诗作，authors.tang.json 为诗人小传。
# 同目录下还有 poet.song.*.json（宋诗）与唐诗补录、三百首等文件，
# 本实验按需求严格排除，不读取、不合并。
POEM_GLOB = "poet.tang.*.json"
AUTHOR_FILE = "authors.tang.json"

# ---------- 中间产物 ----------
POEMS_PATH = DATA_DIR / "poems.jsonl"          # 阶段 1：一首一行
CHUNKS_PATH = DATA_DIR / "chunks.jsonl"        # 阶段 2：一块一行
PREPARE_STATS_PATH = DATA_DIR / "prepare_stats.json"
CHUNK_STATS_PATH = DATA_DIR / "chunk_stats.json"
PROGRESS_PATH = DATA_DIR / "index_progress.json"   # 阶段 3：断点续跑进度
FAILED_PATH = DATA_DIR / "failed_chunks.jsonl"     # 阶段 3：失败清单

# ---------- Milvus ----------
MILVUS_URI = os.environ.get("MILVUS_URI", "http://127.0.0.1:19530")
# 集合名带 lab 后缀，明确与生产集合 ai_menu_vectors_v2 / ai_knowledge_vectors_v1 隔离。
COLLECTION_NAME = "tang_poetry_vectors_lab_v1"

# ---------- Ollama ----------
OLLAMA_BASE_URL = os.environ.get("OLLAMA_BASE_URL", "http://127.0.0.1:11434")
EMBED_MODEL = "qwen3-embedding:0.6b"
EMBED_DIM = 1024  # 入库前必须校验：维度不符直接终止，避免灌出无法查询的集合

# 生成用对话模型：取本机已拉取的 qwen3 小模型，够做约束式回答实验。
CHAT_MODEL = os.environ.get("TANG_CHAT_MODEL", "qwen3:1.7b")

# ---------- 批量与重试 ----------
# 每批 10 条：与生产侧调用批量 embedding 的习惯保持一致，
# 同时避免单批过大导致 Ollama 超时或返回顺序错位。
EMBED_BATCH = 10
EMBED_RETRY = 3          # 单批失败重试次数，超过则记入失败清单，不阻塞后续批次
EMBED_TIMEOUT = 180      # 单次 HTTP 超时（秒），长文本与冷启动模型都需要余量

# 长诗切块参数：正文超过 SHORT_POEM_MAX_CHARS 才切，按句窗口 CHUNK_SENTENCES 加重叠 CHUNK_OVERLAP。
SHORT_POEM_MAX_CHARS = 300
CHUNK_SENTENCES = 10
CHUNK_OVERLAP = 2

# 检索与融合参数
TOP_K = 5
RRF_K = 60
