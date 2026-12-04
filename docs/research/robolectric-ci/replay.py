#!/usr/bin/env python3
"""Replay the Robolectric SDK outage in the actual Gradle test workers (JDK 21)."""
import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import os
from pathlib import Path
import re
import shutil
import ssl
import subprocess
from threading import Thread
from time import monotonic
from urllib.request import urlopen

PRIMARY = "repo1.maven.org"
MIRROR = "maven-central.storage-download.googleapis.com"
SDK = re.compile(r"/maven2/org/robolectric/android-all(?:-instrumented)?/[\w.-]+/[\w.-]+\.(?:jar|pom)(?:\.sha512)?")


class SdkServer(ThreadingHTTPServer):
    mode: str
    requests: list[tuple[str, str, int]]
    tls: ssl.SSLContext


class SdkRequest(BaseHTTPRequestHandler):
    def do_GET(self):
        assert isinstance(self.server, SdkServer)
        if not SDK.fullmatch(self.path):
            self.send_error(403)
            return
        if self.server.mode in ("warm", "blocked") or self.headers.get("Host") == PRIMARY:
            self.send_error(429 if self.server.mode == "cold" else 503)
            return
        if self.headers.get("Host") != MIRROR:
            self.send_error(403)
            return
        with urlopen(f"https://{MIRROR}{self.path}", timeout=90) as response:
            self.send_response(response.status)
            self.send_header("Content-Length", response.headers["Content-Length"])
            self.end_headers()
            shutil.copyfileobj(response, self.wfile)

    def log_request(self, code="-", size="-"):
        assert isinstance(self.server, SdkServer)
        self.server.requests.append((self.headers.get("Host", ""), self.path, int(code)))


class Connect(BaseHTTPRequestHandler):
    def do_CONNECT(self):
        assert isinstance(self.server, SdkServer)
        if self.path not in (f"{PRIMARY}:443", f"{MIRROR}:443"):
            self.send_error(403)
            return
        self.send_response_only(200)
        self.end_headers()
        self.connection.settimeout(120)
        with self.server.tls.wrap_socket(self.connection, server_side=True) as conn:
            SdkRequest(conn, self.client_address, self.server)

    def log_message(self, format, *args):
        pass


INIT = """
gradle.projectsEvaluated {
    rootProject.project(':app').tasks.withType(Test).configureEach {
        systemProperty 'maven.repo.local', System.getenv('REPLAY_M2')
        systemProperty 'robolectric.logging.enabled', 'true'
        if (System.getenv('REPLAY_MIRROR')) {
            systemProperty 'robolectric.dependency.repo.url', System.getenv('REPLAY_MIRROR')
        } else {
            systemProperty 'robolectric.dependency.proxy.host', '127.0.0.1'
            systemProperty 'robolectric.dependency.proxy.port', System.getenv('REPLAY_PORT')
            systemProperty 'javax.net.ssl.trustStore', System.getenv('REPLAY_TRUST')
            systemProperty 'javax.net.ssl.trustStorePassword', 'changeit'
        }
        reports.junitXml.outputLocation.set(file(System.getenv('REPLAY_OUTPUT')).toPath().resolve(name).toFile())
        outputs.upToDateWhen { false }
    }
}
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("baseline", "cold", "warm", "blocked"))
    parser.add_argument("output", type=Path)
    parser.add_argument("--m2", type=Path, help="Existing cache; required in warm mode, optional for baseline")
    args, gradle = parser.parse_known_args()
    if gradle[:1] == ["--"]:
        gradle = gradle[1:]
    if not gradle or (args.mode == "warm" and args.m2 is None) or (args.mode in ("cold", "blocked") and args.m2):
        parser.error("Pass Gradle tasks after --; warm requires --m2, cold and blocked start with an empty cache")
    output = args.output.resolve()
    output.mkdir()
    m2 = args.m2.resolve(strict=True) if args.m2 else output / "m2"
    def jars():
        return sorted((m2 / "org/robolectric").glob("android-all*/*/*.jar"))

    before = jars()
    if args.mode == "warm" and not before:
        parser.error("warm mode needs at least one restored SDK jar")
    (output / "replay.init.gradle").write_text(INIT)
    env = dict(os.environ, REPLAY_M2=str(m2), REPLAY_OUTPUT=str(output), REPLAY_MIRROR="")
    with SdkServer(("127.0.0.1", 0), Connect) as server:
        server.mode, server.requests = args.mode, []
        worker = None
        if args.mode == "baseline":
            env["REPLAY_MIRROR"] = f"https://{MIRROR}/maven2"
        else:
            cert, key, store = (output / name for name in ("cert.pem", "key.pem", "trust.p12"))
            subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                            "-subj", f"/CN={PRIMARY}", "-addext", f"subjectAltName=DNS:{PRIMARY},DNS:{MIRROR}",
                            "-out", cert, "-keyout", key], check=True, capture_output=True)
            subprocess.run(["keytool", "-importcert", "-noprompt", "-alias", "sdk-replay", "-file", cert,
                            "-keystore", store, "-storepass", "changeit"], check=True)
            server.tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            server.tls.load_cert_chain(cert, key)
            key.unlink()
            env.update(REPLAY_PORT=str(server.server_port), REPLAY_TRUST=str(store))
            worker = Thread(target=server.serve_forever, daemon=True)
            worker.start()
        start = monotonic()
        try:
            result = subprocess.run(["./gradlew", "--console=plain", "--no-build-cache", "--no-configuration-cache",
                                     "-I", output / "replay.init.gradle", *gradle], env=env)
        finally:
            if worker is not None:
                server.shutdown()
                worker.join()
            print(f"Gradle wall time: {monotonic() - start:.1f}s", flush=True)
    for host, path, code in sorted(set(server.requests)):
        print(f"SDK HTTP {code} {host}{path}")
    after = jars()
    for jar in after:
        print(f"SDK local {jar.relative_to(m2)} {jar.stat().st_size} bytes")
    if result.returncode:
        return result.returncode
    if args.mode == "cold" and (not after or any(
        (PRIMARY, path, 429) not in server.requests or (MIRROR, path, 200) not in server.requests
        for jar in after for path in [f"/maven2/{jar.relative_to(m2).as_posix()}"]
    )):
        parser.error("cold run did not prove primary 429, mirror jar download and local installation")
    if args.mode in ("warm", "blocked") and (server.requests or before != after):
        parser.error("SDK-offline run tried the network or changed the SDK inventory")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
