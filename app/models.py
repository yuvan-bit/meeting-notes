"""FunASR / ModelScope 模型缓存定位。

FunASR 默认按“模型别名”去 ModelScope 拉取，即使模型已经下载到本地缓存，
`AutoModel(...)` 在构造时仍会访问一次模型站点确认文件列表。断网时这一步会失败，
并抛出一个很有误导性的 `model 'paraformer-zh' is not registered`。

这里把别名解析成本地快照目录；存在本地目录时 FunASR 的
`download_model_from_hub.download_from_ms()` 会直接跳过下载，完全离线可用。
"""

from __future__ import annotations

import os
import sys
from pathlib import Path

from . import config

# FunASR 的常用别名 → ModelScope 仓库。仅在 funasr 包不可用时作为兜底。
_FALLBACK_ALIASES = {
    "paraformer-zh": "iic/speech_seaco_paraformer_large_asr_nat-zh-cn-16k-common-vocab8404-pytorch",
    "paraformer": "iic/speech_seaco_paraformer_large_asr_nat-zh-cn-16k-common-vocab8404-pytorch",
    "paraformer-zh-streaming": "iic/speech_paraformer-large_asr_nat-zh-cn-16k-common-vocab8404-online",
    "fsmn-vad": "iic/speech_fsmn_vad_zh-cn-16k-common-pytorch",
    "ct-punc": "iic/punc_ct-transformer_cn-en-common-vocab471067-large",
    "ct-punc-c": "iic/punc_ct-transformer_cn-en-common-vocab471067-large",
    "cam++": "iic/speech_campplus_sv_zh-cn_16k-common",
    "campplus": "iic/speech_campplus_sv_zh-cn_16k-common",
}

_MODEL_MARKERS = ("config.yaml", "configuration.json")
_ALIAS_CACHE: dict[str, str] | None = None


def _alias_table() -> dict[str, str]:
    """优先使用 funasr 自带的别名表，避免两边的映射漂移。

    funasr 的 `__init__` 很重（会注册全部模型、加载 torch），所以只有它已经被导入过
    才读取它的别名表；否则用本地兜底表，保证 `--check`、代理预检这些轻量路径不背
    上几秒钟的导入开销。
    """

    global _ALIAS_CACHE
    if _ALIAS_CACHE is not None:
        return _ALIAS_CACHE

    table = dict(_FALLBACK_ALIASES)
    if "funasr" in sys.modules:
        try:
            from funasr.download.name_maps_from_hub import name_maps_ms

            table.update({str(k): str(v) for k, v in name_maps_ms.items()})
        except Exception:
            pass
    _ALIAS_CACHE = table
    return table


def _is_model_dir(path: Path) -> bool:
    return any((path / marker).is_file() for marker in _MODEL_MARKERS)


def _cache_roots(cache_root: Path | None) -> list[Path]:
    """modelscope 缓存根目录（其下直接是 `models/`）。"""

    roots: list[Path] = []
    if cache_root is not None:
        roots.append(Path(cache_root))
    roots.append(config.MODEL_DIR / "modelscope")
    env = os.environ.get("MODELSCOPE_CACHE", "").strip()
    if env:
        roots.append(Path(env))
    unique: list[Path] = []
    for root in roots:
        if root not in unique:
            unique.append(root)
    return unique


def _snapshot_dirs(repo_dir: Path) -> list[Path]:
    """modelscope 的目录布局：<repo>/snapshots/<revision>/；也兼容直接展开的旧布局。"""

    snapshots = repo_dir / "snapshots"
    candidates = []
    if snapshots.is_dir():
        candidates.extend(sorted(snapshots.iterdir(), reverse=True))
    candidates.append(repo_dir)
    return candidates


def resolve_model_dir(name: str, cache_root: Path | None = None) -> str:
    """把模型别名换成本地快照目录；找不到时原样返回，交给 FunASR 自己下载。"""

    name = (name or "").strip()
    if not name:
        return name

    direct = Path(name)
    if direct.is_dir() and _is_model_dir(direct):
        return str(direct)

    repo = _alias_table().get(name, name)
    repo_dir_name = repo.replace("/", "--")
    for root in _cache_roots(cache_root):
        models_dir = root / "models" / repo_dir_name
        if not models_dir.is_dir():
            continue
        for snapshot in _snapshot_dirs(models_dir):
            if _is_model_dir(snapshot):
                return str(snapshot)
    return name


def asr_model_names() -> tuple[str, ...]:
    return (config.ASR_MODEL, config.VAD_MODEL, config.PUNC_MODEL, config.SPK_MODEL)


def unresolved_models(cache_root: Path | None = None) -> list[str]:
    """返回本地缓存里找不到的模型别名（这些模型首次使用必须联网下载）。"""

    return [
        name
        for name in asr_model_names()
        if resolve_model_dir(name, cache_root) == name
    ]
