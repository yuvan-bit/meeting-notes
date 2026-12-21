import asyncio

from uvicorn.middleware.proxy_headers import ProxyHeadersMiddleware


def forwarded_client(peer, forwarded):
    observed = {}

    async def app(scope, receive, send):
        observed.update(scope)

    middleware = ProxyHeadersMiddleware(app, trusted_hosts="127.0.0.1")
    scope = {"type": "http", "scheme": "http", "client": (peer, 1234),
             "headers": [(b"x-forwarded-for", forwarded.encode()),
                         (b"x-forwarded-proto", b"https")]}
    asyncio.run(middleware(scope, None, None))
    return observed


def test_only_loopback_proxy_can_supply_client_address():
    proxied = forwarded_client("127.0.0.1", "203.0.113.8")
    assert proxied["client"][0] == "203.0.113.8"
    assert proxied["scheme"] == "https"
    direct = forwarded_client("100.64.0.2", "203.0.113.8")
    assert direct["client"][0] == "100.64.0.2"
    assert direct["scheme"] == "http"
