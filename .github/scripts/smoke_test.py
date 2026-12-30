"""Checks release zips the way smithy-vscode consumes them.

    smoke_test.py layout ZIP...      Check each zip's name, layout, and the VERSION file.
    smoke_test.py launch ZIP         Extract the zip, start the server over stdio, and send
                                     initialize, hover, formatting, shutdown, and exit.
    smoke_test.py extract ZIP DIR    Check the zip's layout and extract it into DIR, keeping
                                     file modes, the way smithy-vscode installs it.
"""

import json
import os
import queue
import re
import subprocess
import sys
import tempfile
import threading
import zipfile
from pathlib import Path

PLATFORMS = {"linux-x86_64", "linux-aarch64", "darwin-x86_64", "darwin-aarch64", "windows-x86_64"}
TIMEOUT_SECONDS = 60

MODEL = """$version: "2"

namespace smoke

structure   Foo {
    bar: Bar
}

string Bar
"""
# The `Bar` in `bar: Bar`.
HOVER_POSITION = {"line": 5, "character": 10}


def fail(message):
    print(f"::error::{message}")
    sys.exit(1)


def read_version():
    version = (Path(__file__).resolve().parents[2] / "VERSION").read_text().strip()
    if not re.fullmatch(r"\d+\.\d+\.\d+", version):
        fail(f"VERSION must be a bare version like 1.2.3, got '{version}'")
    return version


def check_layout(zip_path, version):
    match = re.fullmatch(r"smithy-language-server-(.+)\.zip", zip_path.name)
    if not match or match.group(1) not in PLATFORMS:
        fail(f"{zip_path.name} must be named smithy-language-server-<platform>.zip, "
             f"with a platform in {sorted(PLATFORMS)}")
    names = set(zipfile.ZipFile(zip_path).namelist())
    for required in ("bin/smithy-language-server", "bin/smithy-language-server.bat",
                     f"lib/smithy-language-server-{version}.jar"):
        if required not in names:
            fail(f"{zip_path.name} must contain {required} at the zip root")
    print(f"{zip_path.name} has the expected layout")


def extract(zip_path, destination):
    with zipfile.ZipFile(zip_path) as archive:
        for info in archive.infolist():
            path = Path(archive.extract(info, destination))
            # zipfile drops Unix permissions; restore them so the launcher and JRE stay executable.
            mode = (info.external_attr >> 16) & 0o777
            if mode and os.name != "nt":
                path.chmod(mode)


class Server:
    def __init__(self, command):
        self.process = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        self.messages = queue.Queue()
        self.next_id = 1
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self):
        stdout = self.process.stdout
        try:
            while True:
                length = None
                while True:
                    line = stdout.readline()
                    if not line:
                        self.messages.put(EOFError("server closed stdout"))
                        return
                    line = line.decode("ascii", "replace").rstrip("\r\n")
                    if not line:
                        break
                    name, _, value = line.partition(":")
                    if name.lower() == "content-length":
                        length = int(value)
                    elif name.lower() != "content-type":
                        raise ValueError(f"unexpected output on stdout: {line!r}")
                if length is None:
                    raise ValueError("message without Content-Length")
                self.messages.put(json.loads(stdout.read(length)))
        except Exception as error:  # noqa: BLE001 - surfaced to the main thread
            self.messages.put(error)

    def _send(self, message):
        body = json.dumps({"jsonrpc": "2.0", **message}).encode("utf-8")
        self.process.stdin.write(f"Content-Length: {len(body)}\r\n\r\n".encode("ascii") + body)
        self.process.stdin.flush()

    def notify(self, method, params=None):
        message = {"method": method}
        if params is not None:
            message["params"] = params
        self._send(message)

    def request(self, method, params=None):
        request_id = self.next_id
        self.next_id += 1
        message = {"id": request_id, "method": method}
        if params is not None:
            message["params"] = params
        self._send(message)
        while True:
            try:
                message = self.messages.get(timeout=TIMEOUT_SECONDS)
            except queue.Empty:
                fail(f"No response to {method} within {TIMEOUT_SECONDS} seconds")
            if isinstance(message, Exception):
                fail(f"Reading the response to {method} failed: {message}")
            if "method" in message:
                if "id" in message:
                    # A request from the server, like client/registerCapability.
                    self._send({"id": message["id"], "result": None})
                continue
            if message.get("id") == request_id:
                if "error" in message:
                    fail(f"{method} returned an error: {message['error']}")
                return message.get("result")


def launch(zip_path, version):
    platform = re.fullmatch(r"smithy-language-server-(.+)\.zip", zip_path.name).group(1)
    # On Windows, killing the .bat after a failure can leave java.exe holding files in temp.
    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as temp:
        temp = Path(temp)
        server_dir = temp / "server"
        extract(zip_path, server_dir)
        launcher = server_dir / "bin" / (
            "smithy-language-server.bat" if platform.startswith("windows") else "smithy-language-server")

        project = temp / "project"
        (project / "model").mkdir(parents=True)
        (project / "smithy-build.json").write_text('{"version": "1.0", "sources": ["model"]}\n')
        model = project / "model" / "main.smithy"
        model.write_text(MODEL, newline="\n")
        model_uri = model.as_uri()

        server = Server([str(launcher), "0"])
        try:
            result = server.request("initialize", {
                "processId": os.getpid(),
                "rootUri": project.as_uri(),
                "workspaceFolders": [{"uri": project.as_uri(), "name": "project"}],
                "capabilities": {},
            })
            server_info = (result or {}).get("serverInfo") or {}
            if server_info != {"name": "smithy-language-server", "version": version}:
                fail(f"initialize returned serverInfo {server_info}, expected "
                     f"smithy-language-server {version}")
            print(f"initialize returned smithy-language-server {version}")
            server.notify("initialized", {})
            server.notify("textDocument/didOpen", {"textDocument": {
                "uri": model_uri, "languageId": "smithy", "version": 1, "text": MODEL}})

            hover = server.request("textDocument/hover", {
                "textDocument": {"uri": model_uri}, "position": HOVER_POSITION})
            contents = json.dumps((hover or {}).get("contents"))
            if "string Bar" not in contents:
                fail(f"hover on Bar returned {contents}, expected it to contain 'string Bar'")
            print("hover returned the target shape")

            edits = server.request("textDocument/formatting", {
                "textDocument": {"uri": model_uri},
                "options": {"tabSize": 4, "insertSpaces": True}})
            new_text = (edits or [{}])[0].get("newText", "")
            if "structure Foo {" not in new_text:
                fail(f"formatting returned {edits}, expected 'structure Foo {{'")
            print("formatting returned the formatted model")

            server.request("shutdown")
            server.notify("exit")
            try:
                code = server.process.wait(timeout=TIMEOUT_SECONDS)
            except subprocess.TimeoutExpired:
                fail(f"Server did not exit within {TIMEOUT_SECONDS} seconds of exit")
            if code != 0:
                fail(f"Server exited with code {code} after exit")
            print("Server exited with code 0")
        finally:
            if server.process.poll() is None:
                server.process.kill()
                server.process.wait()


def main():
    if len(sys.argv) < 3 or sys.argv[1] not in ("layout", "launch", "extract"):
        fail(__doc__)
    version = read_version()
    if sys.argv[1] == "extract":
        if len(sys.argv) != 4:
            fail("extract takes one zip and a directory")
        zip_path, destination = Path(sys.argv[2]), Path(sys.argv[3])
        check_layout(zip_path, version)
        extract(zip_path, destination)
        print(f"Extracted {zip_path.name} into {destination}")
        return
    zips = [Path(arg) for arg in sys.argv[2:]]
    if sys.argv[1] == "layout":
        names = {path.name for path in zips}
        expected = {f"smithy-language-server-{platform}.zip" for platform in PLATFORMS}
        if names != expected:
            fail(f"Expected zips {sorted(expected)}, got {sorted(names)}")
        for path in zips:
            check_layout(path, version)
        print(f"VERSION is {version}")
    else:
        if len(zips) != 1:
            fail("launch takes one zip")
        check_layout(zips[0], version)
        launch(zips[0], version)


if __name__ == "__main__":
    main()
