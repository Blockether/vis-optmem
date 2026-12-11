"""The two implementations share tools, result data, records, locks and the HTTP protocol."""

import inspect
import json
import os
import re
import select
import shutil
import subprocess
import threading
from dataclasses import asdict
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator
from referencing import Registry, Resource
from test_extension import ENV, TAGS, load_extension

from vis_optmem.memo import Memo
from vis_optmem.remote import RemoteStore, answer
from vis_optmem.store import FileStore

ROOT = Path(__file__).resolve().parents[1]
CONTRACT = json.loads((ROOT / "vis-extension.json").read_text())


def package_result(result):
    """Give the result validator the package definitions."""
    return {**result, "$defs": CONTRACT["$defs"]}


RESULTS = {
    tool["id"]: Draft202012Validator(package_result(tool["result"]))
    for tool in CONTRACT["groups"][0]["methods"]
}
BB = ["bb", "-cp", "src:test:test-resources", "-m", "vis-optmem.bridge"]
REQUIRES_BB = pytest.mark.skipif(not shutil.which("bb"), reason="Install Babashka.")


def test_contract_matches_python():
    extension = load_extension()
    assert CONTRACT["version"] == extension.ext.version
    assert tuple(CONTRACT["permissions"]["env"]) == ENV
    assert {
        tool["id"]: tool["tag"] for tool in CONTRACT["groups"][0]["methods"]
    } == TAGS
    for tool in CONTRACT["groups"][0]["methods"]:
        method = getattr(Memo, tool["id"])
        signature = tuple(inspect.signature(method).parameters.values())[1:]
        assert tool["doc"] == inspect.getdoc(method)
        assert [p["name"] for p in tool["parameters"]] == [p.name for p in signature]
        for declared, actual in zip(tool["parameters"], signature, strict=True):
            assert declared["required"] == (actual.default is inspect.Parameter.empty)
            if not declared["required"]:
                assert declared["default"] == actual.default
        Draft202012Validator.check_schema(package_result(tool["result"]))


def test_vis_validates_the_extension_contract():
    schemas = os.environ.get("VIS_CONTRACT_SCHEMAS")
    if not schemas:
        pytest.skip("Set VIS_CONTRACT_SCHEMAS to the Vis package schema folder.")
    folder = Path(schemas)
    files = [json.loads(path.read_text()) for path in folder.glob("*.json")]
    registry = Registry().with_resources(
        (s["$id"], Resource.from_contents(s)) for s in files
    )
    Draft202012Validator(
        registry.contents("https://vis.blockether.com/schema/extension.json"),
        registry=registry,
    ).validate(CONTRACT)


def call(tool, *args, **options):
    return {"tool": tool, "args": args, "options": options}


def bb_calls(workspace, environment, calls):
    response = subprocess.run(
        BB,
        cwd=ROOT / "babashka",
        input=json.dumps(
            dict(workspace=str(workspace), environment=environment, calls=calls)
        ),
        capture_output=True,
        text=True,
        check=True,
        timeout=30,
    )
    return json.loads(response.stdout)


def python_calls(memo, calls):
    return [asdict(getattr(memo, c["tool"])(*c["args"], **c["options"])) for c in calls]


def bb_syntax(value):
    """Change only the syntax of documented next calls, not the result fields or prose."""
    if isinstance(value, dict):
        return {key: bb_syntax(item) for key, item in value.items()}
    if isinstance(value, (tuple, list)):
        return [bb_syntax(item) for item in value]
    if not isinstance(value, str):
        return value
    value = re.sub(
        r'await memo\.nap\("([0-9-]+)", "<your line>"\)',
        r'(memo/nap {:block "\1", :summary "<your line>"})',
        value,
    )
    value = re.sub(
        r"await memo\.wake\(part=(\d+), at=(\d+)\)",
        r"(memo/wake {:part \1, :at \2})",
        value,
    )
    return (
        value.replace('memo.note("<one line>")', '(memo/note "<one line>" {})')
        .replace("memo.wake()", "(memo/wake {})")
        .replace("memo.nap()", "(memo/nap {})")
    )


def check_parity(calls, python, babashka):
    for case, py, bb in zip(calls, python, babashka, strict=True):
        assert bb == {"result": bb_syntax(py)}, case
        RESULTS[case["tool"]].validate(bb["result"])


@REQUIRES_BB
def test_every_tool_has_the_same_json_and_persistent_bytes(tmp_path):
    fixture = json.loads((ROOT / "tests/fixtures/runtime-parity.json").read_text())
    source = tmp_path / "old.txt"
    source.write_text(fixture["import"], encoding="utf-8")
    calls = fixture["calls"]
    for case in calls:
        case["args"] = [
            str(source) if arg == "<import>" else arg for arg in case["args"]
        ]
    path, team = tmp_path / "personal", tmp_path / "team"
    env = {"MEMORY_DIR": "personal", "MEMORY_TEAM_DIR": "team"}
    python = python_calls(Memo(path, team_directory=team), calls)
    assert {c["tool"] for c in calls} == set(RESULTS)
    snapshot = {
        p.relative_to(tmp_path): p.read_bytes()
        for d in (path, team)
        for p in d.rglob("*")
        if p.is_file()
    }
    shutil.rmtree(path)
    shutil.rmtree(team)
    check_parity(calls, python, bb_calls(tmp_path, env, calls))
    assert snapshot == {
        p.relative_to(tmp_path): p.read_bytes()
        for d in (path, team)
        for p in d.rglob("*")
        if p.is_file()
    }
    follow_up = [
        call("wake"),
        call("recall", pattern="blue", scope="all"),
        call("config"),
    ]
    check_parity(
        follow_up,
        python_calls(Memo(path, team_directory=team), follow_up),
        bb_calls(tmp_path, env, follow_up),
    )


@REQUIRES_BB
def test_babashka_widens_python_records_and_python_can_append(tmp_path):
    path = tmp_path / "memory"
    store = FileStore(path)
    store.create()
    for filename, line, width in [
        ("LOG.txt", "#0 2000-01-01 Café records.", 320),
        ("TREE/2", "Café summary.", 288),
    ]:
        data = line.encode("utf-8")
        (path / filename).write_bytes(data.ljust(width - 1, b" ") + b"\n")
    calls = [call("note", "Deploy toward the newer host.")]
    assert bb_calls(tmp_path, {"MEMORY_DIR": str(path)}, calls)[0]["result"]["id"] == 1
    assert (path / "LOG.txt").stat().st_size == 2 * 384
    assert (path / "TREE/2").stat().st_size == 352
    assert store.entry(0).text == "Café records."
    assert store.summary(0, 2) == "Café summary."
    assert Memo(path).note("Use new software on the staging server.").id == 2
    assert (
        "Café records."
        in bb_calls(tmp_path, {"MEMORY_DIR": str(path)}, [call("wake")])[0]["result"][
            "text"
        ]
    )


@REQUIRES_BB
@pytest.mark.skipif(os.name == "nt", reason="This exercises shared UNIX flock.")
def test_babashka_and_python_wait_for_the_same_lock(tmp_path):
    import fcntl

    store = FileStore(tmp_path)
    store.create()
    bb = None
    try:
        with store.locked():
            bb = subprocess.Popen(
                [*BB, "hold-lock", str(tmp_path)],
                cwd=ROOT / "babashka",
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                text=True,
            )
            assert select.select([bb.stdout], [], [], 5)[0]
            assert bb.stdout.readline().strip() == "start"
            # The worker must not print its proof before Python releases .lock.
            assert not select.select([bb.stdout], [], [], 0.6)[0]
            assert bb.poll() is None
        assert select.select([bb.stdout], [], [], 5)[0]
        assert bb.stdout.readline().strip() == "locked"
        with (tmp_path / ".lock").open("a") as probe:
            with pytest.raises(BlockingIOError):
                fcntl.flock(probe.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        bb.communicate("stop\n", timeout=5)
        assert bb.returncode == 0
    finally:
        if bb is not None and bb.poll() is None:
            try:
                bb.communicate("stop\n", timeout=5)
            except subprocess.TimeoutExpired:
                bb.kill()
                bb.communicate()
    assert Memo(tmp_path).note("The lock is available again.").id == 0


@REQUIRES_BB
def test_babashka_uses_the_python_http_wire_bytes(tmp_path):
    bodies = []
    memory = [FileStore(tmp_path / "python")]

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            data = self.rfile.read(int(self.headers["Content-Length"]))
            bodies.append(
                (self.headers["Authorization"], self.headers["Content-Type"], data)
            )
            status, response = answer(json.loads(data), lambda _: memory[0])
            body = json.dumps(response).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *_):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        url = f"http://127.0.0.1:{server.server_port}/"
        source = tmp_path / "old.txt"
        source.write_text("2000-01-01 First deployment fact.\n", encoding="utf-8")
        calls = [
            call("init"),
            call("import_memories", str(source)),
            call("note", 'The café uses a "local" database.\u001fUse a backup.'),
            call("recall", pattern="café", about="local database"),
            call("config", changes={"WAKE_LINES": 1}),
            call("nap", block="0-1", summary="The deployment uses a database."),
            call("wake"),
            call("zoom", "0-1"),
            call("forget", "0-1"),
        ]
        token = "fixture-token"
        py = python_calls(Memo(store=RemoteStore(url, token=token)), calls)
        expected = list(bodies)
        bodies.clear()
        memory[0] = FileStore(tmp_path / "babashka")
        env = {
            "MEMORY_STORE": "vis_optmem.remote:RemoteStore",
            "MEMORY_STORE_CONFIG": json.dumps({"url": url}),
            "MEMORY_STORE_TOKEN": token,
        }
        check_parity(calls, py, bb_calls(tmp_path, env, calls))
        assert bodies == expected
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=5)
