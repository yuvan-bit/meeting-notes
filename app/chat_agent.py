from __future__ import annotations

import argparse
import logging
import os
import socket
import sys
import threading
import time
from dataclasses import dataclass
from logging.handlers import RotatingFileHandler
from pathlib import Path

from . import config
from .chat.prompt import timezone_name
from .chat.scheduler import acquire_chat_lock, clear_yield, request_yield
from .chat.store import ChatProfile, load_profile
from .chat.worker import ChatWorker
from .cloud.client import CloudClient, CloudError
from .cloud.config import (
    CHAT_AGENT_LOCK,
    CHAT_LOG_FILE,
    YIELD_FILE,
    mask_token,
    resolve_server_url,
)
from .cloud.idle import PROCESSING_REASON, evaluate_idle
from .cloud.ollama import ensure_ollama, ollama_running, stop_ollama
from .cloud.store import load_agent
from .locks import ProcessingBusy, single_instance

logger = logging.getLogger("chat_agent")


def _optional_float(name: str, default: float | None) -> float | None:
    raw = os.environ.get(name)
    if raw is None:
        return default
    value = raw.strip().lower()
    if not value or value in {"off", "none", "false"}:
        return None
    return float(value)


@dataclass(frozen=True)
class ChatAgentSettings:
    model: str = config.FAST_LLM
    drain_max: int = 3
    meeting_wait_seconds: int = 600
    heartbeat_seconds: int = 60
    poll_wait_seconds: int = 30
    keep_alive: str = "5s"
    num_ctx: int = 8192
    num_predict: int = 1200
    idle_seconds: int = 120
    require_ac: bool = False
    cpu_max_percent: float | None = 30.0
    gpu_max_util: float | None = 20.0

    @classmethod
    def from_env(cls) -> "ChatAgentSettings":
        return cls(
            model=os.environ.get("MEETING_CHAT_LLM", config.FAST_LLM),
            drain_max=max(1, min(10, int(os.environ.get("MEETING_CHAT_DRAIN_MAX", "3")))),
            meeting_wait_seconds=max(
                0, int(os.environ.get("MEETING_CHAT_MEETING_WAIT", "600"))
            ),
            heartbeat_seconds=max(
                15, int(os.environ.get("MEETING_CHAT_HEARTBEAT_SECONDS", "60"))
            ),
            poll_wait_seconds=max(
                5, min(30, int(os.environ.get("MEETING_CHAT_POLL_WAIT", "30")))
            ),
            # 用户工作/游戏时不要长期占用显存：短 keep-alive，处理完尽快卸载。
            keep_alive=os.environ.get("MEETING_CHAT_KEEP_ALIVE", "5s"),
            num_ctx=max(2048, int(os.environ.get("MEETING_CHAT_NUM_CTX", "8192"))),
            num_predict=max(
                128, int(os.environ.get("MEETING_CHAT_NUM_PREDICT", "1200"))
            ),
            idle_seconds=max(
                0, int(os.environ.get("MEETING_CHAT_IDLE_SECONDS", "120"))
            ),
            require_ac=os.environ.get("MEETING_CHAT_REQUIRE_AC", "0").strip().lower()
            in {"1", "true", "yes", "on"},
            cpu_max_percent=_optional_float("MEETING_CHAT_CPU_MAX", 30.0),
            gpu_max_util=_optional_float("MEETING_CHAT_GPU_MAX", 20.0),
        )

    def user_busy_reasons(self) -> list[str]:
        status = evaluate_idle(self)
        return [reason for reason in status.reasons if reason != PROCESSING_REASON]


class ChatAgent:
    def __init__(
        self,
        credentials,
        settings: ChatAgentSettings | None = None,
        *,
        client: CloudClient | None = None,
        worker: ChatWorker | None = None,
        profile: ChatProfile | None = None,
        yield_path: Path = YIELD_FILE,
        lock_timeout: float | None = None,
    ) -> None:
        self.credentials = credentials
        self.settings = settings or ChatAgentSettings.from_env()
        self.client = client or CloudClient(credentials.server_url, credentials.token)
        self.profile = profile or load_profile()
        self.worker = worker or ChatWorker(
            self.settings.model,
            keep_alive=self.settings.keep_alive,
            num_ctx=self.settings.num_ctx,
            num_predict=self.settings.num_predict,
            user_names=self.profile.user_names,
            aliases=self.profile.aliases,
        )
        self.yield_path = yield_path
        self.lock_timeout = (
            self.settings.meeting_wait_seconds
            if lock_timeout is None
            else max(0.0, lock_timeout)
        )

    def close(self) -> None:
        self.client.close()

    def tick(self) -> str:
        blocking = self.settings.user_busy_reasons()
        if blocking:
            logger.info("用户正在使用电脑，暂不运行聊天模型：%s", "；".join(blocking))
            return "user_busy"
        try:
            with acquire_chat_lock(
                timeout_seconds=self.lock_timeout,
                on_wait=lambda: request_yield(self.yield_path, "chat"),
            ):
                clear_yield(self.yield_path)
                return self._drain_locked()
        except ProcessingBusy:
            request_yield(self.yield_path, "chat")
            logger.info("会议任务占用算力，已写入让路请求，等待下一轮")
            return "busy"

    def _drain_locked(self) -> str:
        processed = 0
        started_ollama = False
        try:
            while processed < self.settings.drain_max:
                blocking = self.settings.user_busy_reasons()
                if blocking:
                    logger.info(
                        "用户恢复使用电脑，停止本轮聊天处理：%s",
                        "；".join(blocking),
                    )
                    break
                batch = self.client.next_chat_batch()
                if batch is None:
                    break
                if not started_ollama:
                    was_running = ollama_running()
                    if not ensure_ollama():
                        self._fail(batch["batch_id"], "Ollama 未就绪")
                        processed += 1
                        break
                    started_ollama = not was_running
                self._process_batch(batch)
                processed += 1
        finally:
            if started_ollama:
                stop_ollama()
        return "processed" if processed else "empty"

    def _process_batch(self, batch: dict) -> None:
        batch_id = str(batch.get("batch_id") or "")
        stop = threading.Event()

        def heartbeat() -> None:
            while not stop.wait(self.settings.heartbeat_seconds):
                try:
                    self.client.chat_heartbeat(batch_id)
                except CloudError as exc:
                    logger.warning("聊天批次心跳失败：%s %s", batch_id, exc)

        thread = threading.Thread(
            target=heartbeat, name=f"chat-heartbeat-{batch_id}", daemon=True
        )
        thread.start()
        try:
            result = self.worker.process(batch)
            response = self.client.submit_chat_result(batch_id, result)
            logger.info(
                "聊天批次完成：%s 动作=%d 新建=%s 警告=%d 延迟=%sms",
                batch_id,
                len(result.get("actions") or []),
                response.get("todos_created", 0),
                len(response.get("warnings") or []),
                result.get("latency_ms", 0),
            )
        except Exception as exc:
            logger.warning("聊天批次失败：%s %s", batch_id, str(exc)[:300])
            self._fail(batch_id, str(exc))
        finally:
            stop.set()
            thread.join(timeout=2)

    def _fail(self, batch_id: str, error: str) -> None:
        try:
            self.client.fail_chat_batch(batch_id, error)
        except CloudError as exc:
            logger.warning("回传聊天批次失败：%s %s", batch_id, exc)

    def send_health(self, queue_depth: int = 0) -> None:
        running = ollama_running()
        try:
            self.client.agent_health(
                {
                    "ollama_ok": running,
                    "model": self.settings.model,
                    "queue_depth": queue_depth,
                }
            )
        except CloudError as exc:
            logger.warning("上报聊天代理健康失败：%s", exc)


def setup_logging(verbose: bool = False) -> None:
    logger.setLevel(logging.DEBUG if verbose else logging.INFO)
    logger.propagate = False
    if logger.handlers:
        return
    formatter = logging.Formatter(
        "%(asctime)s %(levelname)s %(message)s", "%Y-%m-%d %H:%M:%S"
    )
    console = logging.StreamHandler()
    console.setFormatter(formatter)
    logger.addHandler(console)
    try:
        file_handler = RotatingFileHandler(
            CHAT_LOG_FILE, maxBytes=2 * 1024 * 1024, backupCount=3, encoding="utf-8"
        )
        file_handler.setFormatter(formatter)
        logger.addHandler(file_handler)
    except OSError:
        pass


def _load_or_exit():
    try:
        credentials = load_agent()
    except Exception as exc:
        print(f"读取配对信息失败：{exc}")
        raise SystemExit(2)
    if credentials is None:
        print("尚未配对。请先运行：python -m app.cloud_agent pair --url ... --code ...")
        raise SystemExit(2)
    if credentials.role != "pc":
        print("当前配对身份不是 PC，请在电脑上重新配对。")
        raise SystemExit(2)
    return credentials


def _wait_notifications(
    client: CloudClient, settings: ChatAgentSettings, since: int
) -> tuple[bool, int]:
    try:
        response = client.chat_notifications(since, wait=settings.poll_wait_seconds)
    except CloudError as exc:
        logger.warning("聊天通知长轮询失败：%s", exc)
        return False, since
    version = int(response.get("version") or since)
    return bool(response.get("changed")), version


def cmd_run(args: argparse.Namespace) -> int:
    credentials = _load_or_exit()
    settings = ChatAgentSettings.from_env()
    with single_instance(CHAT_AGENT_LOCK) as acquired:
        if not acquired:
            print("已有聊天代理在运行，本次退出。")
            return 2
        agent = ChatAgent(credentials, settings)
        logger.info(
            "聊天代理启动：%s 设备=%s 模型=%s 时区=%s",
            credentials.server_url,
            credentials.device_name,
            settings.model,
            timezone_name(),
        )
        try:
            since = int(agent.client.chat_notifications(0, wait=0).get("version") or 0)
        except CloudError:
            since = 0
        last_health = 0.0
        try:
            while True:
                try:
                    agent.tick()
                except CloudError as exc:
                    logger.warning("服务器暂不可用：%s", exc)
                except Exception:
                    logger.exception("聊天代理轮次异常")
                if time.time() - last_health >= 60:
                    agent.send_health()
                    last_health = time.time()
                if args.once:
                    break
                changed, since = _wait_notifications(agent.client, settings, since)
                if changed:
                    continue
        except KeyboardInterrupt:
            logger.info("收到中断，聊天代理退出")
        finally:
            agent.close()
    return 0


def cmd_status(args: argparse.Namespace) -> int:
    server_url = resolve_server_url(args.url)
    try:
        credentials = load_agent()
    except Exception as exc:
        print(f"读取配对信息失败：{exc}")
        return 2
    if credentials is None:
        print("尚未配对。")
        return 2
    settings = ChatAgentSettings.from_env()
    url = server_url or credentials.server_url
    print(f"服务器：{url}")
    print(f"设备：{credentials.device_name}（{credentials.device_id}）")
    print(f"令牌：{mask_token(credentials.token)}")
    print(f"聊天模型：{settings.model}")
    print(f"时区：{timezone_name()}")
    print(f"Ollama：{'运行中' if ollama_running() else '未运行'}")
    blocking = settings.user_busy_reasons()
    print(
        "用户活动门控："
        + ("可运行" if not blocking else "暂停（" + "；".join(blocking) + "）")
    )
    with CloudClient(url, credentials.token) as client:
        try:
            me = client.me()
            print(f"服务端身份：{me.get('name')} / {me.get('role')}")
        except CloudError as exc:
            print(f"服务端身份校验失败：{exc}")
            return 1
        try:
            response = client.chat_notifications(0, wait=0)
            print(f"聊天通道版本：{response.get('version')}")
        except CloudError as exc:
            print(f"聊天通道不可用：{exc}")
            return 1
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="python -m app.chat_agent",
        description="聊天待办 PC 代理：领取聊天批次，调用本地小模型生成待办",
    )
    sub = parser.add_subparsers(dest="command", required=True)
    run = sub.add_parser("run", help="常驻运行")
    run.add_argument("--once", action="store_true", help="只执行一轮后退出")
    run.set_defaults(func=cmd_run)
    status = sub.add_parser("status", help="查看聊天代理状态")
    status.add_argument("--url", default="", help="覆盖已保存的服务器地址")
    status.set_defaults(func=cmd_status)
    return parser


def main(argv: list[str] | None = None) -> int:
    try:
        sys.stdout.reconfigure(encoding="utf-8")
    except (AttributeError, ValueError):
        pass
    args = build_parser().parse_args(argv)
    setup_logging()
    return int(args.func(args))


if __name__ == "__main__":
    raise SystemExit(main())
