"""Minimal, TLS-only SMTP delivery for account verification messages."""
from __future__ import annotations

import smtplib
import ssl
from email.message import EmailMessage

from .config import Settings


class EmailDeliveryError(RuntimeError):
    """A verification message could not be delivered."""


def send_registration_code(settings: Settings, recipient: str, code: str) -> None:
    if not settings.email_verification_enabled:
        raise EmailDeliveryError("email_verification_not_configured")
    message = EmailMessage()
    message["Subject"] = "聆序账号注册验证码"
    message["From"] = settings.email_sender
    message["To"] = recipient
    message.set_content(
        f"你的聆序注册验证码是：{code}\n\n"
        "验证码 10 分钟内有效，最多可尝试 5 次。验证邮箱不会自动创建账号；"
        "只有在应用中完成注册后，账号才会建立。\n"
        "如果这不是你发起的请求，请忽略此邮件。"
    )
    try:
        with smtplib.SMTP_SSL(
            settings.email_smtp_host,
            settings.email_smtp_port,
            timeout=settings.email_smtp_timeout_seconds,
            context=ssl.create_default_context(),
        ) as smtp:
            smtp.login(settings.email_smtp_username, settings.email_smtp_password)
            smtp.send_message(message)
    except (OSError, smtplib.SMTPException) as exc:
        # Do not propagate provider responses: they can contain recipient or
        # server details, and must never be written to normal API logs.
        raise EmailDeliveryError("registration_email_delivery_failed") from None
