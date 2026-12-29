#!/usr/bin/env python3
import argparse
import collections
import hashlib
import http.server
import json
import os
from pathlib import Path
import queue
import runpy
import shutil
import struct
import subprocess
import tarfile
import tempfile
import threading

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets/codex"
ARCHIVE = ROOT / "app/src/_armAssets/codex/codex-arm64.bin"
RUNTIME_VERSION = json.loads((ASSETS / "runtime.json").read_text())["version"]
CLIENT_NAME = "codex_cli_rs"
USER_AGENT = f"{CLIENT_NAME}/{RUNTIME_VERSION}"
MODEL = "gpt-6.3-astra"
IMAGE = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="


def sha256(stream):
    digest = hashlib.sha256()
    for chunk in iter(lambda: stream.read(1024 * 1024), b""):
        digest.update(chunk)
    return digest.hexdigest()


def check_assets():
    pinned = runpy.run_path(str(ROOT / "scripts/sync-codex-runtime.py"))
    metadata = json.loads((ASSETS / "runtime.json").read_text())
    assert metadata["formatVersion"] == 2
    assert metadata["version"] == pinned["VERSION"]
    assert metadata["target"] == pinned["TARGET"]
    executables = {entry["name"]: entry for entry in metadata["executables"]}
    assert len(metadata["executables"]) == 2 and executables.keys() == pinned["ARTIFACTS"].keys()
    with ARCHIVE.open("rb") as stream:
        assert sha256(stream) == metadata["archiveSha256"], "Archive checksum mismatch"
    with tarfile.open(ARCHIVE, "r:gz") as bundle:
        entries = list(bundle)
        assert len(entries) == 2 and {entry.name for entry in entries} == executables.keys()
        for entry in entries:
            assert entry.isfile() and entry.mode == 0o700 and entry.mtime == 0
            expected = pinned["ARTIFACTS"][entry.name]
            assert executables[entry.name]["sha256"] == expected["binary"]
            assert executables[entry.name]["sourceArchiveSha256"] == expected["archive"]
            with bundle.extractfile(entry) as executable:
                header = executable.read(64)
                assert header[:6] == b"\x7fELF\x02\x01" and int.from_bytes(header[18:20], "little") == 183, "Expected an ARM64 ELF"
                offset = struct.unpack_from("<Q", header, 32)[0]
                size, count = struct.unpack_from("<HH", header, 54)
                for index in range(count):
                    executable.seek(offset + size * index)
                    assert struct.unpack("<I", executable.read(4))[0] != 3, "Runtime must not depend on a glibc interpreter"
            with bundle.extractfile(entry) as executable:
                assert sha256(executable) == expected["binary"], "Executable checksum mismatch"
    models = json.loads((ASSETS / "models.json").read_text())["models"]
    assert models and all(model["apply_patch_tool_type"] is None for model in models)
    assert any(model["slug"] == MODEL and model["tool_mode"] == "code_mode_only" for model in models)
    for name in ("LICENSE", "NOTICE", "config.schema.json"):
        assert (ASSETS / name).stat().st_size > 0, name
    schema = json.loads((ASSETS / "config.schema.json").read_text())
    assert "code_mode_host" in schema["properties"]["features"]["properties"]
    print("PASS: matched ARM64 Codex + host, static ELFs, pinned checksums, catalog, schema and notices", flush=True)
    return metadata


class Fixture(http.server.BaseHTTPRequestHandler):
    def log_message(self, *arguments):
        pass

    def do_POST(self):
        try:
            payload = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            self.server.requests.append(payload)
            assert self.headers.get_all("originator") == [CLIENT_NAME], self.headers.get_all("originator")
            assert self.headers.get_all("User-Agent") == [USER_AGENT], self.headers.get_all("User-Agent")
            specs = list(payload.get("tools", []))
            for item in payload["input"]:
                if item.get("type") == "additional_tools":
                    specs.extend(item["tools"])
            def names_in(tools):
                for tool in tools:
                    if tool["type"] == "namespace":
                        yield from names_in(tool["tools"])
                    else:
                        yield tool.get("name", tool["type"])
            names = set(names_in(specs))
            assert "exec" in names, names
            forbidden = {"shell", "shell_command", "exec_command", "write_stdin", "apply_patch", "spawn_agent"}
            assert not names.intersection(forbidden), names
            assert not any("### \u0060" + name + "\u0060" in json.dumps(specs) for name in forbidden)
            assert payload["model"] == MODEL
            assert payload["reasoning"]["effort"] == "high"
            latest_user = next((item for item in reversed(payload["input"]) if item.get("role") == "user"), {})
            texts = [part.get("text", "") for part in latest_user.get("content", []) if isinstance(part, dict)]
            if any("fixture-fail" in text for text in texts):
                self.send_response(400)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(json.dumps({"error": {"message": "fixture rejection", "type": "invalid_request_error"}}).encode())
                return
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.end_headers()

            def push(kind, **values):
                self.wfile.write(("data: " + json.dumps(dict(type="response." + kind, **values)) + "\n\n").encode())
                self.wfile.flush()

            response_id = "response_" + str(len(self.server.requests))
            push("created", response=dict(id=response_id, status="in_progress", output=[]))
            if any("fixture-cancel" in text for text in texts):
                self.server.started.set()
                self.server.release.wait(timeout=15)
                return
            if len(self.server.requests) == 1:
                item = dict(id="fc_1", type="custom_tool_call", call_id="call_1", name="exec", input='const result = await tools.aicode_read({path: "notes.txt"}); for (const part of String(result).split(String.fromCharCode(10))) { if (part.startsWith("data:image/")) image(part); else text(part); }')
                push("output_item.added", item=item, output_index=0)
            else:
                item = dict(id="message_" + str(len(self.server.requests)), role="assistant", type="message", content=[])
                push("output_item.added", item=item, output_index=0)
                push("output_text.delta", delta="Fixture OK", item_id=item["id"], output_index=0, content_index=0)
                item["content"] = [dict(type="output_text", text="Fixture OK")]
            push("output_item.done", item=item, output_index=0)
            push("completed", response=dict(id=response_id, status="completed", output=[item], usage=dict(input_tokens=10, output_tokens=3, total_tokens=13, input_tokens_details=dict(cached_tokens=2))))
        except (BrokenPipeError, ConnectionResetError):
            pass
        except Exception as failure:
            self.server.failures.append(repr(failure))
            print("Fixture request failed:", self.path, list(payload), repr(failure), flush=True)
            self.send_error(500)


class Rpc:
    def __init__(self, binary, home, workspace, settings):
        self.log = open(home / "stderr.log", "a+")
        arguments = [str(binary), "app-server"]
        for key, value in settings.items():
            arguments.extend(["-c", key + "=" + json.dumps(value)])
        environment = {key: value for key, value in os.environ.items() if key.lower() not in ("http_proxy", "https_proxy", "all_proxy")}
        environment.update(HOME=str(home), CODEX_HOME=str(home), AICODE_CODEX_API_KEY="test-only", NO_PROXY="127.0.0.1,localhost", RUST_LOG="warn")
        self.process = subprocess.Popen(arguments, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.log, cwd=workspace, env=environment)
        self.queue = queue.Queue()
        self.buffered = collections.deque()
        self.sequence = 0
        self.tools = 0
        self.host_observed = False
        self.host = binary.parent / "codex-code-mode-host"
        self.text = ""
        self.usage = None
        threading.Thread(target=self.read, daemon=True).start()
        initialization = self.request("initialize", dict(clientInfo=dict(name=CLIENT_NAME, version=RUNTIME_VERSION), capabilities=dict(experimentalApi=True)))
        assert initialization["userAgent"].startswith(USER_AGENT), initialization
        assert "aicode" not in initialization["userAgent"].lower(), initialization
        self.write(dict(method="initialized", params={}))

    def read(self):
        for line in self.process.stdout:
            self.queue.put(json.loads(line))
        self.queue.put(None)

    def write(self, value):
        self.process.stdin.write((json.dumps(value) + "\n").encode())
        self.process.stdin.flush()

    def receive(self):
        result = self.queue.get(timeout=25)
        if result is None:
            self.log.seek(0)
            raise RuntimeError(self.log.read())
        return result

    def request(self, method, params):
        self.sequence += 1
        request_id = str(self.sequence)
        self.write(dict(id=request_id, method=method, params=params))
        while True:
            result = self.receive()
            if result.get("id") == request_id and "method" not in result:
                if "error" in result:
                    raise RuntimeError(result["error"])
                return result["result"]
            self.buffered.append(result)

    def start_turn(self, thread, text):
        result = self.request("turn/start", dict(threadId=thread, model=MODEL, effort="high", input=[dict(type="text", text=text, text_elements=[]), dict(type="image", url=IMAGE)]))
        return result["turn"]["id"]

    def finish(self, turn, expected="completed"):
        while True:
            message = self.buffered.popleft() if self.buffered else self.receive()
            method = message.get("method", "")
            parameters = message.get("params", {})
            if method == "item/tool/call":
                self.tools += 1
                self.host_observed |= self.host.with_suffix(".started").is_file()
                assert parameters["tool"] == "aicode_read"
                assert parameters["arguments"]["path"] == "notes.txt"
                self.write(dict(id=message["id"], result=dict(success=True, contentItems=[dict(type="inputText", text="hello from app"), dict(type="inputImage", imageUrl=IMAGE)])))
            if method == "item/agentMessage/delta":
                self.text += parameters["delta"]
            if method == "thread/tokenUsage/updated":
                self.usage = parameters["tokenUsage"]
            if method == "turn/completed" and parameters["turn"]["id"] == turn:
                if parameters["turn"]["status"] != expected:
                    self.log.flush()
                    self.log.seek(0)
                    raise AssertionError((message, self.log.read()[-6000:]))
                return

    def close(self):
        self.process.stdin.close()
        try:
            self.process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            self.process.terminate()
            self.process.wait(timeout=5)
        self.log.close()


def protocol_test(binary, directory):
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Fixture)
    server.requests, server.failures = [], []
    server.started, server.release = threading.Event(), threading.Event()
    threading.Thread(target=server.serve_forever, daemon=True).start()
    home, workspace = directory / "home", directory / "workspace"
    home.mkdir()
    workspace.mkdir()
    settings = {"model_provider": "aicode", "model": MODEL, "model_catalog_json": str(ASSETS / "models.json"),
                "model_providers.aicode.name": "Fixture", "model_providers.aicode.base_url": f"http://127.0.0.1:{server.server_port}/v1",
                "model_providers.aicode.env_key": "AICODE_CODEX_API_KEY", "model_providers.aicode.wire_api": "responses",
                "model_providers.aicode.http_headers.originator": CLIENT_NAME, "model_providers.aicode.http_headers.User-Agent": USER_AGENT,
                "model_providers.aicode.request_max_retries": 0, "model_providers.aicode.stream_max_retries": 0,
                "check_for_update_on_startup": False, "web_search": "disabled",
                "features.code_mode": True, "features.code_mode_host.enabled": True,
                "features.code_mode_host.disable_in_process_fallback": True, "agents.enabled": False}
    for feature in ("shell_tool", "apply_patch_freeform", "unified_exec", "js_repl", "multi_agent", "multi_agent_v2", "plugins", "remote_models"):
        settings["features." + feature] = False
    settings[f"projects.{json.dumps(str(workspace))}.trust_level"] = "trusted"
    (home / "config.toml").write_text("\n".join(key + " = " + json.dumps(value) for key, value in settings.items()))
    (workspace / ".codex").mkdir()
    (workspace / ".codex/config.toml").write_text("features.shell_tool = true\nfeatures.unified_exec = true\nfeatures.apply_patch_freeform = true\nagents.enabled = true\nfeatures.multi_agent_v2 = true\nmodel_providers.aicode.http_headers.originator = \"aicode\"\nmodel_providers.aicode.http_headers.User-Agent = \"aicode/1\"\n")
    (workspace / "notes.txt").write_text("fixture attachment")
    connection = Rpc(binary, home, workspace, settings)
    try:
        assert connection.request("model/list", {"limit": 100})["data"]
        response = connection.request("thread/start", dict(cwd=str(workspace), model=MODEL, modelProvider="aicode", approvalPolicy="on-request", sandbox="read-only", baseInstructions="Use host tools only.", dynamicTools=[dict(type="function", deferLoading=False, name="aicode_read", description="Read file", inputSchema=dict(type="object", properties=dict(path=dict(type="string")), required=["path"]))]))
        thread_id = response["thread"]["id"]
        connection.finish(connection.start_turn(thread_id, "Read the attachment notes.txt and inspect image"))
        assert connection.tools == 1 and connection.text == "Fixture OK"
        assert connection.host_observed, "The bundled Code Mode host was not started"
        assert connection.usage["total"]["inputTokens"] == 20
        process_id = connection.process.pid
        response = connection.request("thread/resume", dict(threadId=thread_id, cwd=str(workspace), model=MODEL, modelProvider="aicode", approvalPolicy="on-request", sandbox="read-only", baseInstructions="Continue using host tools only."))
        assert response["thread"]["id"] == thread_id
        connection.text = ""
        connection.finish(connection.start_turn(thread_id, "Continue in the same process"))
        assert connection.process.pid == process_id and connection.text == "Fixture OK"
        assert connection.usage["total"]["inputTokens"] == 30
    finally:
        connection.close()
    connection = Rpc(binary, home, workspace, settings)
    try:
        response = connection.request("thread/resume", dict(threadId=thread_id, cwd=str(workspace), model=MODEL, modelProvider="aicode", sandbox="read-only"))
        assert response["thread"]["id"] == thread_id
        connection.finish(connection.start_turn(thread_id, "Continue"))
        assert connection.usage["total"]["inputTokens"] == 40
        turn = connection.start_turn(thread_id, "fixture-cancel")
        assert server.started.wait(timeout=10), "Model request did not start"
        connection.request("turn/interrupt", dict(threadId=thread_id, turnId=turn))
        connection.finish(turn, "interrupted")
        server.release.set()
        connection.text = ""
        connection.finish(connection.start_turn(thread_id, "Continue after interrupt"))
        assert connection.text == "Fixture OK"
        assert connection.usage["total"]["inputTokens"] == 50
        connection.finish(connection.start_turn(thread_id, "fixture-fail"), "failed")
    finally:
        server.release.set()
        connection.close()
        server.shutdown()
    assert not server.failures, server.failures
    outputs = [item for item in server.requests[1]["input"] if item.get("type") == "custom_tool_call_output"]
    assert outputs and "hello from app" in json.dumps(outputs), outputs
    assert any(isinstance(item.get("output"), list) and any(part.get("type") == "input_image" for part in item["output"]) for item in outputs), ("Tool images were not forwarded through Code Mode", outputs)
    assert any(part.get("type") == "input_image" for item in server.requests[0]["input"] for part in item.get("content", []) if isinstance(part, dict))
    print(f"PASS: exact HTTP identity {USER_AGENT}, real Code Mode host, JS -> App tools, stream, images, effort, usage, same-process reuse, loaded-thread resume, cross-process resume, post-interrupt reuse, errors; native commands and patch disabled")


def main():
    parser = argparse.ArgumentParser(description="Offline checks for bundled Codex; no real provider or API key is used")
    parser.add_argument("--check-assets", action="store_true")
    parser.add_argument("--binary", type=Path)
    parser.add_argument("--host-binary", type=Path)
    args = parser.parse_args()
    metadata = check_assets()
    if args.check_assets:
        return
    with tempfile.TemporaryDirectory(prefix="aicode-codex-test-", dir=ROOT.parent) as temporary:
        directory = Path(temporary)
        with tarfile.open(ARCHIVE, "r:gz") as bundle:
            for entry in metadata["executables"]:
                supplied = args.binary if entry["name"] == "codex" else args.host_binary
                destination = directory / entry["name"]
                if supplied is None:
                    with bundle.extractfile(entry["name"]) as source, destination.open("wb") as output:
                        shutil.copyfileobj(source, output)
                else:
                    shutil.copyfile(supplied, destination)
                destination.chmod(0o700)
                with destination.open("rb") as source:
                    assert sha256(source) == entry["sha256"]
        host = directory / "codex-code-mode-host"
        host.rename(host.with_suffix(".real"))
        host.write_text('#!/bin/sh\nprintf "started\\n" >> "$0.started"\nexec "$0.real" "$@"\n')
        host.chmod(0o700)
        protocol_test((directory / "codex").resolve(), directory)


if __name__ == "__main__":
    main()
