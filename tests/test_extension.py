"""The extension registers nine typed memo methods, each with an explicit activity."""

import importlib.util
import json
import tomllib
from pathlib import Path

import pytest
from blockether import vis
from blockether.vis import _extension_bindings
from blockether.vis._declare import _resolve_env, discover
from conftest import fill

from vis_optmem import UnsafeMemory
from vis_optmem.memo import TEAM, Memo, Recall, Saved, Wake

ROOT = Path(__file__).resolve().parents[1]
TAGS = {
    "init": "mutation",
    "wake": "observation",
    "note": "mutation",
    "nap": "mutation",
    "recall": "observation",
    "zoom": "observation",
    "forget": "mutation",
    "config": "mutation",
    "import_memories": "mutation",
}
ENV = (
    "MEMORY_DIR",
    "MEMORY_STORE",
    "MEMORY_STORE_CONFIG",
    "MEMORY_TEAM_DIR",
    "MEMORY_TEAM_STORE",
    "MEMORY_TEAM_STORE_CONFIG",
    "MEMORY_STORE_TOKEN",
    # The tools set the output language of a memory that holds no stored language.
    "MEMORY_LANGUAGE",
    "MEMORY_TEAM_LANGUAGE",
)


def load_extension():
    spec = importlib.util.spec_from_file_location(
        "memo_extension", ROOT / "extension.py"
    )
    module = importlib.util.module_from_spec(spec)
    declaration = json.loads((ROOT / "vis-extension.json").read_text())
    binding = _extension_bindings.PackageBindings(declaration)
    token = _extension_bindings.current.set(binding)
    try:
        spec.loader.exec_module(module)
    finally:
        _extension_bindings.current.reset(token)
    return module


@pytest.fixture
def registered():
    return discover(load_extension())


def methods(spec):
    return {item["id"]: item for item in spec["groups"][0]["methods"]}


def bound_tools(registered):
    _, callbacks = registered._declaration()
    prefix = "tool:memo."
    return {
        key.removeprefix(prefix): fn
        for key, fn in callbacks.items()
        if key.startswith(prefix)
    }


def renderer(method):
    module = load_extension()
    return module.ext._methods[id(getattr(Memo, method))][3].render


def shown(method, result):
    """The summary and the content texts of a successful call."""
    presentation = renderer(method)(phase="success", result=result)
    return presentation.summary, [part.text for part in presentation.content]


def test_registration_exports_nine_typed_methods(registered):
    pyproject = (ROOT / "pyproject.toml").read_text(encoding="utf-8")
    version = tomllib.loads(pyproject)["project"]["version"]
    assert (registered.name, registered.alias) == ("vis-optmem", "memo")
    assert registered.version == version
    assert tuple(registered.env) == ENV
    assert "Victor Taelin" in registered.description
    members = methods(registered.to_declaration())
    assert {name: member["tag"] for name, member in members.items()} == TAGS
    assert bound_tools(registered).keys() == TAGS.keys()
    vis.testing.assert_catalog(
        vis.types.Catalog(registered),
        names=[f"memo.{name}" for name in TAGS],
        mutations=[f"memo.{name}" for name, tag in TAGS.items() if tag == "mutation"],
    )


class Host:
    """A host that resolves MEMORY_DIR from its own configuration, as the engine does."""

    def __init__(self, folder):
        self.folder = folder

    def declare_env(self, names_json):
        assert json.loads(names_json) == list(ENV)
        return json.dumps({"MEMORY_DIR": str(self.folder)})


def test_the_host_registration_resolves_memory_dir_and_runs_the_tools(
    monkeypatch, folder, tmp_path
):
    monkeypatch.setenv("MEMORY_DIR", str(tmp_path / "process"))
    _resolve_env(ENV, Host(folder).declare_env)
    registered = discover(load_extension())
    spec = registered.to_declaration()
    assert (spec["name"], spec["alias"], spec["permissions"]["env"]) == (
        "vis-optmem",
        "memo",
        list(ENV),
    )
    tools = bound_tools(registered)
    assert sorted(tools) == sorted(TAGS)
    with vis.testing.LocalBackend() as backend, backend.bind(call=object()):
        assert tools["init"]().is_new
        assert tools["note"]("a fact").id == 0
        assert tools["wake"]().lines[0].endswith(" a fact")
        assert [item["summary"] for item in backend.activities] == [
            f"Created {folder}",
            "Saved as #0",
            "1 line for 1 memory",
        ]
    assert (folder / "LOG.txt").exists() and not (tmp_path / "process").exists()


@pytest.mark.parametrize("method", TAGS)
def test_every_activity_shows_the_end_and_keeps_the_error(registered, method):
    declared = methods(registered.to_declaration())[method]["activity"]
    label = declared["label"]
    render = renderer(method)
    assert label[0].isupper() and "_" not in label
    assert declared["show_start"] is False
    assert render(phase="start").summary == "Running"
    failure = render(phase="failure", error=ValueError("No summary at #0-1."))
    assert (failure.headline, failure.summary) == (label, "Failed")
    assert [part.text for part in failure.content] == ["No summary at #0-1."]
    blank = render(phase="failure", error=ValueError())
    assert [part.text for part in blank.content] == ["No detail"]
    assert render(phase="success", result=None) is None


def test_init_says_whether_it_created_the_folder(folder):
    tool = Memo(folder)
    created = tool.init()
    assert shown("init", created) == (f"Created {created.path}", [])
    tool.note("a fact")
    assert shown("init", tool.init()) == (f"Found 1 memory in {created.path}", [])


def test_wake_shows_an_empty_memory_a_blocked_read_and_parts(memo):
    assert shown("wake", memo.wake()) == ("No memories yet", [])
    memo.note("first")
    first = memo.wake()
    assert shown("wake", first) == ("1 line for 1 memory", [first.lines[0]])
    memo.note("second")
    assert shown("wake", memo.wake())[0] == "2 lines for 2 memories · summary #0-1 due"
    memo.config({"WAKE_LINES": 2})
    memo.note("third")
    memo.note("fourth")
    blocked = memo.wake()
    assert shown("wake", blocked) == (
        "Needs summary #0-1 first",
        [blocked.request.text],
    )
    part = Wake(
        text="", lines=("a", "b"), part=1, parts=2, at=9, is_awake=False, request=None
    )
    assert shown("wake", part) == ("Part 1 of 2: 2 lines for 9 memories", ["a\nb"])


def test_note_and_nap_show_the_saved_text_and_the_next_request(memo):
    assert shown("note", memo.note("first")) == ("Saved as #0", ["first"])
    second = memo.note("second")
    assert shown("note", second) == ("Saved as #1 · summary #0-1 due", ["second"])
    due = memo.nap()
    assert shown("nap", due) == ("Summary #0-1 due", [due.request.text])
    assert shown("nap", memo.nap("0-1", "both")) == ("Saved #0-1", ["both"])
    assert shown("nap", memo.nap()) == ("Nothing left to summarize", [])


def test_recall_shows_no_match_every_match_and_a_partial_list(memo):
    memo.note("alpha one")
    memo.note("beta two")
    assert shown("recall", memo.recall("gamma")) == ("No match for gamma", [])
    found = memo.recall("alpha")
    assert shown("recall", found) == ("1 match for alpha", [found.matches[0]])
    partial = Recall(text="", pattern="a", matches=("#1 b",), total=2)
    assert shown("recall", partial) == ("2 matches for a, newest 1 shown", ["#1 b"])
    both = Recall("", "a", ("#1 b",), 1, about="b c", related=("#1 b", "#2 c"))
    assert shown("recall", both) == (
        "1 match for a · 2 memories related to b c",
        ["#1 b\n#2 c"],
    )


def test_zoom_and_forget_name_the_block(memo):
    fill(memo, 2)
    opened = memo.zoom("0-1")
    assert shown("zoom", opened) == ("#0-1: 2 halves", [opened.text])
    assert shown("forget", memo.forget("0-1")) == (
        "Dropped 1 summary from #0-1",
        ["#0-1"],
    )


def test_config_lists_the_sizes_and_names_the_changes(memo):
    sizes = memo.config()
    assert shown("config", sizes) == ("4 sizes", [sizes.text])
    changed = memo.config({"WAKE_LINES": 50})
    assert shown("config", changed) == ("Changed WAKE_LINES", [changed.text])


def test_import_counts_the_memories_and_the_summaries_due(memo, tmp_path):
    source = tmp_path / "old.txt"
    source.write_text("2024-01-01 a\n2024-01-02 b\n2024-01-03 c\n", encoding="utf-8")
    imported = memo.import_memories(str(source))
    assert shown("import_memories", imported) == (
        "Imported 3 memories, #0 to #2 · 1 summary due",
        [],
    )


def test_long_content_is_clipped_only_in_the_activity():
    result = Recall(text="", pattern="x", matches=("x" * 5000,), total=1)
    assert shown("recall", result)[1] == ["x" * 4000 + "\n(clipped)"]
    assert len(result.matches[0]) == 5000


def test_prompt_and_context_follow_the_memory_folder(registered, folder, monkeypatch):
    monkeypatch.setenv("MEMORY_DIR", str(folder))
    assert registered.ctx({})["memo"]["personal"]["store"] == "missing"
    assert registered.ctx({})["memo"]["team"] == {"store": "unset"}
    assert "one line of at most 340 bytes" in registered.prompt({})
    Memo().init()
    Memo().config({"ENTRY_CHARS": 200})
    assert "one line of at most 200 bytes" in registered.prompt({})
    assert registered.ctx({}) == {
        "memo": {
            "personal": {"memories": 0, "summaries_due": 0, "max_bytes": 200},
            "team": {"store": "unset"},
        }
    }


def test_a_relative_memory_dir_is_in_the_session_workspace(monkeypatch, tmp_path):
    # Blockether/vis-optmem#1: a relative MEMORY_DIR started at the gateway directory.
    monkeypatch.chdir(tmp_path)
    monkeypatch.setenv("MEMORY_DIR", "memory")
    registered = discover(load_extension())
    tools = bound_tools(registered)
    with vis.testing.LocalBackend() as backend, backend.bind(session_id="memo"):
        project = vis.context.workspace_root()
        assert tools["init"]().path == str(project / "memory")
        tools["note"]("a fact")
        assert registered.ctx({"cwd": str(project)})["memo"]["personal"] == {
            "memories": 1,
            "summaries_due": 0,
            "max_bytes": 340,
        }
        assert "one line of at most 340 bytes" in registered.prompt(
            {"cwd": str(project)}
        )
        assert registered.ctx({})["memo"]["personal"]["store"] == "missing"
        assert not (tmp_path / "memory").exists()


def test_the_context_and_the_activity_show_the_memory_for_team(
    registered, folder, tmp_path, monkeypatch
):
    monkeypatch.setenv("MEMORY_DIR", str(folder))
    monkeypatch.setenv("MEMORY_TEAM_DIR", "team")
    project = tmp_path / "project"
    tool = Memo(base=lambda: project)
    tool.init(scope=TEAM)
    saved = tool.note("team fact", scope=TEAM)
    assert shown("note", saved) == ("Saved as #0 · team", ["team fact"])
    personal = Saved("Saved as #0.", 0, "2024-01-01", "my fact", None)
    assert shown("note", personal) == ("Saved as #0", ["my fact"])
    context = registered.ctx({"cwd": str(project)})["memo"]
    assert context["team"] == {"memories": 1, "summaries_due": 0, "max_bytes": 340}
    assert context["personal"]["store"] == "missing"
    assert 'scope="team"' in registered.prompt({"cwd": str(project)})
    prompt = registered.prompt({"cwd": str(project)})
    assert "general knowledge that stays useful in other projects" in prompt
    assert (
        'memo.recall(r"postgres|migration", about="change a database schema safely", '
        'scope="all")'
    ) in prompt


def test_the_prompt_lets_the_agent_save_to_a_set_team_memory(
    registered, folder, tmp_path, monkeypatch
):
    # Blockether/vis#491: the prompt called a writable team memory "for search only",
    # so agents refused memo.note(scope="team").
    monkeypatch.setenv("MEMORY_DIR", str(folder))
    unset = registered.prompt({})
    assert '"team": no team memory is set' in unset
    assert 'scope="team")' not in unset
    monkeypatch.setenv("MEMORY_TEAM_DIR", str(tmp_path / "team"))
    team = registered.prompt({})
    assert 'memo.note(memory, scope="team")' in team
    # A disabled method is absent from the session sandbox, even if the team
    # store is configured. The prompt says what to do then.
    assert "when this session has no memo.note, do not save new facts" in team
    assert "If the store refuses a write" in team
    # Without a team memory, the search example does not ask for it.
    assert 'scope="all")' in team
    assert 'scope="all")' not in unset


def test_a_printed_result_shows_its_text_and_a_failed_write_is_searched_first(
    registered, memo
):
    # The prompt said print(result.text); a printed result showed only its repr.
    saved = memo.note("printed fact")
    assert str(saved) == saved.text
    assert str(memo.wake()) == memo.wake().text
    prompt = registered.prompt({})
    assert "print(await memo.wake())" in prompt
    assert ".text" not in prompt
    assert "Search for it with memo.recall first" in prompt
    assert "A subagent skips memo." in prompt


def test_the_prompt_asks_for_safe_english_memories_with_context(registered, memo):
    # Blockether/vis#346: the prompt asked for no context and did not say what memo refuses.
    prompt = registered.prompt({})
    assert "refuse a line that looks like a secret or has profanity" in prompt
    assert "in English and in professional language" in prompt
    assert "translate memory, summary, pattern and about" in prompt
    assert (
        "the task key, the environment, the repository and the short commit SHA"
        in prompt
    )
    with pytest.raises(UnsafeMemory) as refused:
        memo.note("the deploy is bullshit")
    failure = renderer("note")(phase="failure", error=refused.value)
    assert (failure.summary, failure.content[0].text) == ("Failed", str(refused.value))
    assert "bullshit" not in failure.content[0].text


def test_every_parameter_is_described_and_scope_lists_its_values(registered):
    for name, member in methods(registered.to_declaration()).items():
        for parameter in member["parameters"]:
            assert parameter["doc"].endswith("."), (name, parameter["name"])
            if parameter["name"] == "scope":
                values = ["personal", "team"]
                if name == "recall":
                    values.append("all")
                assert all(f'"{value}"' in parameter["doc"] for value in values), name
                assert parameter["default"] == "personal"
