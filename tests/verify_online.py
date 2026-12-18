"""Check a fresh online-mode store, optionally through an existing HTTPS endpoint."""
import base64
import json
import os
from pathlib import Path
import socket
import subprocess
import tempfile
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[1]


def request(base, path, body=None, token="", headers=None):
    data = None if body is None else json.dumps(body).encode()
    req = Request(base + path, data, {
        "Content-Type": "application/json",
        **({"Authorization": "Bearer " + token} if token else {}),
        **(headers or {}),
    })
    try:
        with urlopen(req, timeout=60 if base.startswith("https://") else 10) as response:
            result = response.read()
            if response.headers.get_content_type() == "application/json":
                result = json.loads(result)
            return response.status, result, response.headers
    except HTTPError as error:
        return error.code, error.read(), error.headers


def verify(public, admin, *, local_proxy=False):
    def ok(path, body=None, token=""):
        code, result, _ = request(public, path, body, token)
        assert code == 200, (path, code, result)
        return result

    assert ok("/health")["store"]
    assert request(public, "/admin")[0] == 404
    assert request(public, "/manage/session")[0] == 404
    assert request(public, "/manage/setup", {"name": "test", "password": "SecureTest123"})[0] == 404
    assert request(admin, "/admin")[0] == 200
    assert request(admin, "/manage/session")[1]["setup"]
    assert request(admin, "/register", {"name": "private", "password": "SecureTest123"})[0] == 404
    assert request(public, "/login", {"name": "seller", "password": "Campus123"})[0] == 401
    assert request(public, "/register", {"name": "weak", "password": "123"})[0] == 400
    password = "1234"
    seller = ok("/register", {"name": "online-seller", "password": password})["token"]
    seller = ok("/login", {"name": "online-seller", "password": password})["token"]
    buyer = ok("/register", {"name": "online-buyer", "password": password})["token"]
    assert ok("/goods", token=buyer)["total"] == 0
    image = (ROOT / "tests/fixture.jpg").read_bytes()
    good = ok("/goods", {
        "title": "公网联调教材", "description": "两端同步验证", "price": 3000,
        "categoryId": "study-books", "quality": "全新",
        "images": [base64.b64encode(image).decode()],
    }, seller)
    item = f"/goods/{good['id']}"
    assert ok("/goods", token=buyer)["items"][0]["id"] == good["id"]
    assert len(ok(item + "/image", token=buyer)) == len(image)
    thumb = ok(item + "/image?thumb=1", token=buyer)
    assert thumb.startswith(b"\xff\xd8") and len(thumb) < len(image)
    assert len(ok("/favorites", {"add": [good["id"]]}, buyer)) == 1
    ok(item + "/messages", {"body": "图书馆见"}, buyer)
    ok(item + "/messages", {"buyer": "online-buyer", "body": "周五可以"}, seller)
    assert len(ok(item + "/messages", token=buyer)) == 2
    order = ok(item + "/order", {}, buyer)
    path = f"/orders/{order['id']}"
    def check_listing(visible):
        for who in (seller, buyer):
            for query in ("", "?sort=new", "?sort=priceAsc", "?sort=wants", "?categoryId=study"):
                page = ok("/goods" + query, token=who)
                assert page["total"] == int(visible) and not page["more"], page
                assert [row["id"] for row in page["items"]] == ([good["id"]] if visible else [])

    assert order["state"] == "待付款"
    check_listing(True)
    assert request(public, path + "/pay", {}, seller)[0] == 403
    check_listing(True)
    assert ok(path + "/pay", {}, buyer)["state"] == "已付款"
    check_listing(False)
    assert ok(item, token=seller)["sold"] == 0
    assert request(public, item + "/order", {}, buyer)[0] == 409
    assert request(public, path + "/ship", {}, buyer)[0] == 403
    ok(path + "/ship", {}, seller)
    check_listing(False)
    assert ok(path + "/confirm", {}, buyer)["state"] == "已完成"
    check_listing(False)
    assert ok("/profile", token=buyer)["counts"] == {"bought": 1, "sold": 0, "favorites": 1}
    assert ok("/profile", token=seller)["counts"] == {"bought": 0, "sold": 1, "favorites": 0}
    if local_proxy:
        for attempt in range(5):
            assert request(public, "/login", {"name": "missing", "password": password},
                           headers={"CF-Connecting-IP": "192.0.2.1", "X-Forwarded-Proto": "https"})[0] == 401
        code, _, h = request(public, "/login", {"name": "missing", "password": password},
                             headers={"CF-Connecting-IP": "192.0.2.1", "X-Forwarded-Proto": "https"})
        assert code == 429 and int(h["Retry-After"]) > 0
        assert request(public, "/login", {"name": "missing", "password": password},
                       headers={"CF-Connecting-IP": "192.0.2.2", "X-Forwarded-Proto": "https"})[0] == 401
    print("PASS clean online store, port separation, registration, image, favorites, chat and simulated trade")


def available_ports():
    with socket.socket() as public, socket.socket() as admin:
        public.bind(("127.0.0.1", 0))
        admin.bind(("127.0.0.1", 0))
        return public.getsockname()[1], admin.getsockname()[1]


if __name__ == "__main__":
    endpoint = os.environ.get("CAMPUS_PUBLIC_TEST_URL")
    if endpoint:
        verify(endpoint, os.environ.get("CAMPUS_PUBLIC_ADMIN_URL", "http://127.0.0.1:18788"))
    else:
        with tempfile.TemporaryDirectory() as folder:
            public, admin = available_ports()
            classpath = os.environ.get("CAMPUS_SERVER_CLASSPATH", str(ROOT / "server/build/install/server/lib/*"))
            settings = subprocess.run(["java", "-XshowSettings:properties", "-version"],
                                      capture_output=True, text=True, errors="replace", check=True)
            home = next(line.split("=", 1)[1].strip() for line in settings.stderr.splitlines()
                        if line.strip().startswith("java.home ="))
            java = Path(home) / "bin" / ("java.exe" if os.name == "nt" else "java")
            server = subprocess.Popen([str(java), "-cp", classpath, "market.ServerKt",
                                       str(Path(folder) / "online.db"), str(public), "6", str(admin)])
            try:
                base = f"http://127.0.0.1:{public}"
                for _ in range(80):
                    if server.poll() is not None:
                        raise RuntimeError("Online server stopped")
                    try:
                        if request(base, "/health")[0] == 200:
                            break
                    except OSError:
                        time.sleep(0.15)
                verify(base, f"http://127.0.0.1:{admin}", local_proxy=True)
            finally:
                server.terminate()
                server.wait(timeout=10)
