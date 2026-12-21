from pathlib import Path
import json

from server.processing import RemoteResult
from server.providers.long_summary import LongSummaryProvider, split_text


class ShortSummary:
    def __init__(self): self.inputs=[]
    def submit(self,stage,source,key):
        self.inputs.append(source.read_bytes().decode("utf-8"))
        return RemoteResult("succeeded",text="# 汇总\n有依据的行动。")


def test_unicode_chunking_is_lossless_with_byte_limits():
    value=("中文😀 paragraph\n"*1000)+"尾部必须保留"
    parts=split_text(value,128)
    assert "".join(parts)==value
    assert all(0<len(p.encode())<=128 for p in parts)


def test_long_input_every_chunk_survives_restart_and_final_reduction(settings,tmp_path):
    source=tmp_path/"transcript.txt"
    original="".join(f"第{i}段原始内容。\n" for i in range(100))
    source.write_bytes(original.encode("utf-8"))
    delegate=ShortSummary()
    provider=LongSummaryProvider(settings,delegate,chunk_bytes=240)
    result=provider.submit("summarize",source,"operation")
    for _ in range(100):
        if result.status=="succeeded": break
        assert result.status=="waiting"
        provider=LongSummaryProvider(settings,delegate,chunk_bytes=240)
        result=provider.poll(result.task_id)
    assert result.status=="succeeded"
    chunks=split_text(original,240)
    assert delegate.inputs[:len(chunks)]==chunks
    assert "尾" not in original or any("尾" in text for text in delegate.inputs)
    count=len(delegate.inputs)
    assert provider.poll(result.task_id).text==result.text
    assert len(delegate.inputs)==count


def test_crash_after_submission_mark_does_not_repeat_paid_request(settings,tmp_path):
    source=tmp_path/"transcript.txt"
    source.write_text("合成资料",encoding="utf-8")
    class Unknown:
        calls=0
        def submit(self,*args):
            self.calls+=1
            raise TimeoutError()
    delegate=Unknown()
    provider=LongSummaryProvider(settings,delegate)
    result=provider.submit("summarize",source,"once")
    assert result.status=="uncertain"
    for _ in range(3):
        provider=LongSummaryProvider(settings,delegate)
        assert provider.lookup("once").status=="uncertain"
        assert provider.poll(result.task_id).status=="uncertain"
    assert delegate.calls==1


def test_explicit_rate_limit_retains_progress_and_retry(settings,tmp_path):
    source=tmp_path/"transcript.txt"
    source.write_text("合成资料",encoding="utf-8")
    class RateLimited:
        calls=0
        def submit(self,*args):
            self.calls+=1
            return RemoteResult("retry",retry_after=33) if self.calls==1 else RemoteResult("succeeded",text="结果")
    delegate=RateLimited()
    provider=LongSummaryProvider(settings,delegate)
    first=provider.submit("summarize",source,"limited")
    assert first.status=="waiting" and first.retry_after==33
    assert provider.poll(first.task_id).status=="succeeded"


def test_crlf_source_reaches_provider_without_translation(settings,tmp_path):
    source=tmp_path/"transcript.txt"
    raw=("第一行。\r\n第二行。\n末尾😀"*70).encode("utf-8")
    source.write_bytes(raw)
    delegate=ShortSummary()
    provider=LongSummaryProvider(settings,delegate,chunk_bytes=240)
    result=provider.submit("summarize",source,"crlf")
    pieces=split_text(raw.decode("utf-8"),240)
    for _ in range(len(pieces)-1):
        result=provider.poll(result.task_id)
    assert "".join(delegate.inputs).encode("utf-8")==raw


def test_failed_reduction_is_durable_and_never_resubmits(settings,tmp_path):
    source=tmp_path/"transcript.txt"
    source.write_bytes(("长资料。"*100).encode())
    class NoReduction:
        calls=0
        def submit(self,stage,source,key):
            self.calls+=1
            return RemoteResult("succeeded",text="不缩短的结果"*25)
    delegate=NoReduction()
    provider=LongSummaryProvider(settings,delegate,chunk_bytes=240)
    result=provider.submit("summarize",source,"no-reduce")
    for _ in range(100):
        if result.status=="failed":break
        result=provider.poll(result.task_id)
    assert result.error_code=="summary_did_not_reduce"
    count=delegate.calls
    assert LongSummaryProvider(settings,delegate,chunk_bytes=240).poll(result.task_id).status=="failed"
    assert delegate.calls==count


def test_corrupted_journal_does_not_start_new_request(settings,tmp_path):
    source=tmp_path/"transcript.txt"
    source.write_bytes(b"safe")
    delegate=ShortSummary()
    provider=LongSummaryProvider(settings,delegate)
    result=provider.submit("summarize",source,"corrupt")
    journal=provider._folder(result.task_id)/"state.json"
    journal.write_text(json.dumps({"version":1,"inputs":["safe"]}),encoding="utf-8")
    assert provider.poll(result.task_id).status=="uncertain"
    assert len(delegate.inputs)==1
