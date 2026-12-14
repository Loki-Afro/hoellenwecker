import hmac
import ipaddress
import json
import logging
import os
import re
import socket
import sqlite3
import ssl
import threading
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from state import Conflict, State

PHONE_ROUTES = {
    ("GET", "/v1/status"): "status",
    ("POST", "/v1/start"): "start",
    ("POST", "/v1/stop"): "stop",
    ("POST", "/v1/extend"): "extend",
}
LAN_ROUTE = {("POST", "/v1/check-in"): "check-in"}
PRIVATE_LANS = tuple(ipaddress.ip_network(network) for network in (
    "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16",
))


class Server(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 32

    def __init__(self, address, state, tls, routes, lan=None, token=None):
        self.state = state
        self.tls = tls
        self.routes = routes
        self.lan = lan
        self.token = token
        self.clients = threading.BoundedSemaphore(32)
        super().__init__(address, Handler)

    def verify_request(self, request, address):
        return self.lan is None or ipaddress.ip_address(address[0]) in self.lan

    def process_request(self, request, address):
        if not self.clients.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, address)
        except BaseException:
            self.clients.release()
            raise

    def process_request_thread(self, request, address):
        try:
            request.settimeout(8)
            with self.tls.wrap_socket(request, server_side=True) as secure:
                self.finish_request(secure, address)
        except OSError:
            pass
        except Exception:
            self.handle_error(request, address)
        finally:
            request.close()
            self.clients.release()


class Handler(BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        # Paths and credentials supplied by clients are excluded from logs.
        return

    def do_GET(self):
        self.dispatch()

    def do_POST(self):
        self.dispatch()

    def dispatch(self):
        try:
            body = self.read_body() if self.command == "POST" else b""
        except ValueError as error:
            self.reply(400, {"error": str(error)})
            return

        action = self.server.routes.get((self.command, self.path))
        if action is None:
            self.reply(404, {"error": "Not found"})
            return
        if self.server.token is not None:
            header = self.headers.get("Authorization", "").encode("utf-8", errors="replace")
            if not hmac.compare_digest(header, self.server.token):
                self.reply(401, {"error": "Unauthorized"})
                return

        try:
            payload = self.decode_payload(body)
            self.validate(action, payload)
            result = self.server.state.apply(action, payload)
        except ValueError as error:
            self.reply(400, {"error": str(error)})
        except Conflict as error:
            self.reply(409, {"error": str(error)})
        except (OSError, sqlite3.Error):
            logging.exception("Request could not be completed")
            self.reply(503, {"error": "Service unavailable"})
        else:
            self.reply(200, result)

    def read_body(self):
        lengths = self.headers.get_all("Content-Length", [])
        if len(lengths) != 1 or self.headers.get("Transfer-Encoding"):
            raise ValueError("Content-Length is required")
        length = int(lengths[0])
        if not 0 <= length <= 2048:
            raise ValueError("Request body is too large")
        body = self.rfile.read(length)
        if len(body) != length:
            raise ValueError("Incomplete request body")
        return body

    @staticmethod
    def decode_payload(body):
        try:
            payload = json.loads(body or b"{}")
        except (ValueError, RecursionError):
            raise ValueError("Invalid JSON") from None
        if not isinstance(payload, dict):
            raise ValueError("Expected a JSON object")
        return payload

    @staticmethod
    def validate(action, payload):
        if action == "check-in":
            boot = payload.get("boot_id")
            if not isinstance(boot, str) or not re.fullmatch(r"[a-f0-9-]{36}", boot):
                raise ValueError("Invalid boot ID")
            if str(uuid.UUID(boot)) != boot:
                raise ValueError("Invalid boot ID")
        if "revision" in payload and type(payload["revision"]) is not int:
            raise ValueError("Invalid revision")
        if action == "extend":
            fields = payload.keys() & {"seconds", "until"}
            if len(fields) != 1:
                raise ValueError("Provide either seconds or until")
            value = payload[fields.pop()]
            if type(value) is not int or value <= 0:
                raise ValueError("Invalid extension")

    def reply(self, status, payload):
        content = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(content)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(content)


def tls_context(cert, key, client_ca=None):
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.minimum_version = ssl.TLSVersion.TLSv1_2
    tls.load_cert_chain(cert, key)
    if client_ca is not None:
        tls.load_verify_locations(cafile=client_ca)
        tls.verify_mode = ssl.CERT_REQUIRED
    return tls


def main():
    env = os.environ
    lan = ipaddress.IPv4Network(env["HW_LAN_NETWORK"])
    lan_ip = ipaddress.IPv4Address(env["HW_LAN_BIND"])
    if lan_ip not in lan or not any(lan.subnet_of(private) for private in PRIVATE_LANS):
        raise ValueError("The LAN listener requires an address in a private IPv4 subnet")
    token = env["HW_PC_TOKEN"]
    if re.fullmatch(r"[0-9a-f]{64}", token) is None:
        raise ValueError("HW_PC_TOKEN must contain 64 lowercase hexadecimal characters")

    mac = env["HW_PC_MAC"]
    if re.fullmatch(r"(?:[a-fA-F0-9]{2}:){5}[a-fA-F0-9]{2}", mac) is None:
        raise ValueError("Invalid Wake-on-LAN MAC")
    packet = b"\xff" * 6 + bytes.fromhex(mac.replace(":", "")) * 16
    broadcast = str(ipaddress.IPv4Address(env.get("HW_WOL_BROADCAST", str(lan.broadcast_address))))

    def wake():
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sender:
            sender.settimeout(2)
            sender.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            sender.bind((str(lan_ip), 0))
            sender.sendto(packet, (broadcast, 9))

    state = State(env.get("HW_STATE_DB", "/data/state.db"), wake)
    phone_tls = tls_context(env["HW_TLS_CERT"], env["HW_TLS_KEY"], env["HW_PHONE_CA"])
    lan_tls = tls_context(env["HW_LAN_TLS_CERT"], env["HW_LAN_TLS_KEY"])
    with Server(
        (str(lan_ip), int(env.get("HW_LAN_PORT", "16667"))),
        state, lan_tls, LAN_ROUTE, lan, f"Bearer {token}".encode("ascii"),
    ) as pc, Server(
        (env.get("HW_PUBLIC_BIND", "0.0.0.0"), int(env.get("HW_PUBLIC_PORT", "16666"))),
        state, phone_tls, PHONE_ROUTES,
    ) as phone:
        threading.Thread(target=pc.serve_forever, daemon=True).start()
        logging.warning("HTTPS listeners ready")
        phone.serve_forever()


if __name__ == "__main__":
    main()
