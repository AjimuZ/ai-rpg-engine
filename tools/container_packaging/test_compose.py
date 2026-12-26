"""Check rendered infrastructure boundaries without reading private configuration.

Inputs are the tracked Compose and example environment files. Outputs are test
assertions; missing Compose, invalid configuration, or unsafe mounts fail tests.
A host with no `docker` executable at all skips them unless Docker is required
(`docker_requirement.py`; hosted CI requires it, so the absence fails there).
No services are started and no existing account or secret contents are read.
"""

import json
import os
from pathlib import Path
import re
import subprocess
import unittest

from docker_requirement import requires_docker_cli


ROOT = Path(__file__).resolve().parents[2]
TEXT_SLOTS = ("LIGHT", "STANDARD", "DELIBERATE")
SLOT_SETTINGS = {f"ENGINE_INFERENCE_SLOTS_{slot}_{part}"
                 for slot in TEXT_SLOTS for part in ("MODEL", "EFFORT", "ALTERNATIVES")}
# Everything compose.yaml passes to the engine for narration (ADR 0059). The owner's .env may set each name but the
# runtime's, which comes from NARRATION_RUNTIME.
NARRATION_SETTINGS = {"ENGINE_INFERENCE_CODEX_TRANSPORT", "ENGINE_INFERENCE_RUNTIME"} | SLOT_SETTINGS
# What compose.claude.yaml gives the engine when .env does not name a sign-in mode (ADR 0020). The slots are emptied
# because the lines of .env name models of the other runtime.
CLAUDE_SETTINGS = {
    "ENGINE_INFERENCE_RUNTIME": "claude",
    "ENGINE_INFERENCE_CODEX_TRANSPORT": "disabled",
    "ENGINE_INFERENCE_CLAUDE_AUTH_MODE": "subscription",
    **dict.fromkeys(SLOT_SETTINGS, ""),
}
# The launcher's hardware profile on one line, for the model advice (docs/34 section 5).
PROFILE_SETTING = "ENGINE_INFERENCE_HARDWARE_PROFILE"
# Optional help from the runtime during play, with the value of a plain start (docs/22 section 5).
PLAY_SETTINGS = {
    "ENGINE_ENCOUNTERS_ENABLED": "false",
    "ENGINE_GUIDE_MODE": "help",
    "ENGINE_COMBAT_AI_TACTICS_ENABLED": "false",
    "ENGINE_COMBAT_AI_REPLIES_ENABLED": "false",
    "ENGINE_INTENT_ENABLED": "true",
}
# What compose.images.yaml gives the engine when the GPU budget is IMAGE_BUDGET and .env sets nothing (ADR 0060).
IMAGE_BUDGET = "10969"
IMAGE_SETTINGS = {
    "ENGINE_INFERENCE_IMAGE_WORKER_URL": "http://image-worker:8080",
    "ENGINE_INFERENCE_MODEL_DOWNLOADS_URL": "http://models-download:8080",
    "ENGINE_INFERENCE_ADMISSION_ENABLED": "true",
    "ENGINE_INFERENCE_ADMISSION_GPU_BUDGET_MIB": IMAGE_BUDGET,
    "ENGINE_INFERENCE_ADMISSION_RAM_BUDGET_MIB": "7000",
    "ENGINE_INFERENCE_ADMISSION_HEADROOM_MIB": "256",
    "ENGINE_INFERENCE_ADMISSION_UNMEASURED_EXTRA_HEADROOM_MIB": "512",
    "ENGINE_INFERENCE_ADMISSION_IMAGE_GPU_DEMAND_MIB": "9344",
    "ENGINE_INFERENCE_ADMISSION_TEXT_GPU_DEMAND_MIB": "",
    "ENGINE_PRESENTATION_IMAGES_ENABLED": "true",
    "ENGINE_PRESENTATION_IMAGES_MAX_WAIT_SECONDS": "300",
    "ENGINE_PRESENTATION_IMAGES_RUNNING_TIMEOUT_SECONDS": "1200",
}
# What compose.models.yaml gives the engine. The overlay of the images names the same download service (ADR 0063).
MODEL_SETTINGS = {
    "ENGINE_INFERENCE_LOCAL_URL": "http://models:8080",
    "ENGINE_INFERENCE_MODEL_DOWNLOADS_URL": "http://models-download:8080",
}
# What compose.gateway.yaml gives the engine when .env sets nothing (docs/34 section 12, P21.3-E.6).
GATEWAY_SETTINGS = {
    "ENGINE_INFERENCE_GATEWAY_URL": "http://gateway:8080",
    "ENGINE_INFERENCE_HOSTED_OPENAI_DIALECT": "openai",
    "ENGINE_INFERENCE_HOSTED_IMAGE_QUALITY": "medium",
    "ENGINE_PRESENTATION_IMAGES_ENABLED": "true",
}


def example_settings() -> dict[str, str]:
    """Return the assignments of the tracked .env.example, comments left out."""
    lines = (ROOT / ".env.example").read_text(encoding="utf-8").splitlines()
    return dict(line.split("=", 1) for line in lines if line and not line.startswith("#"))


@requires_docker_cli
class ComposeTest(unittest.TestCase):
    """Validate Compose's resolved configuration; unsafe service boundaries fail."""

    def configure(self, *profiles: str, overlay: bool = False, images: bool = False, hosted: bool = False,
                  claude: bool = False, settings: dict[str, str] | None = None) -> subprocess.CompletedProcess:
        """Run `compose config` for exactly these profiles and return the finished process.

        With `overlay`, `compose.models.yaml` is merged after `compose.yaml`, as
        `./start.sh --with-models` does; `images` then adds `compose.images.yaml`, as with
        `--with-images`, and `hosted` adds `compose.gateway.yaml` last, as with `--with-api`.
        `claude` merges `compose.claude.yaml` before all of them, for the second narration runtime.
        Host selections are cleared so that only tracked inputs decide the
        result, and `settings` then exports the named variables, which Compose prefers to the
        environment file.
        """
        selection = [argument for profile in profiles for argument in ("--profile", profile)]
        files = ["--file", str(ROOT / "compose.yaml")]
        if claude:
            files += ["--file", str(ROOT / "compose.claude.yaml")]
        if overlay:
            files += ["--file", str(ROOT / "compose.models.yaml")]
        if images:
            files += ["--file", str(ROOT / "compose.images.yaml")]
        if hosted:
            files += ["--file", str(ROOT / "compose.gateway.yaml")]
        environment = {name: value for name, value in os.environ.items()
                       if name not in {"COMPOSE_PROFILES", "MODELS_DIR", "MODELS_USER", "GATEWAY_KEYS_DIR",
                                       "GATEWAY_DESTINATIONS_FILE", "IMAGE_CONTENT_POLICY", "IMAGE_CHECKPOINT", "APP_PORT",
                                       "ENGINE_HTTP_OWNER_ID", "ENGINE_HTTP_ORIGIN", PROFILE_SETTING,
                                       "OPENAI_COMPATIBLE_DIALECT", "OPENAI_IMAGE_QUALITY",
                                       "NARRATION_RUNTIME", "CLAUDE_AUTH_MODE", "CLAUDE_KEYS_DIR", *CLAUDE_SETTINGS,
                                       *PLAY_SETTINGS, *NARRATION_SETTINGS, *IMAGE_SETTINGS, *MODEL_SETTINGS, *GATEWAY_SETTINGS}}
        environment.update(settings or {})
        return subprocess.run(
            ["docker", "compose", "--env-file", str(ROOT / ".env.example"),
             *files, *selection, "config", "--format", "json"],
            capture_output=True, text=True, timeout=30, check=False, env=environment,
        )

    def render(self, *profiles: str, overlay: bool = False, images: bool = False, hosted: bool = False,
               claude: bool = False, settings: dict[str, str] | None = None) -> dict:
        """Return the resolved configuration of `configure`; fail if Compose refuses it.

        With `images`, the GPU budget that the launcher computes is IMAGE_BUDGET unless `settings` names one.
        """
        if images:
            settings = {"ENGINE_INFERENCE_ADMISSION_GPU_BUDGET_MIB": IMAGE_BUDGET, **(settings or {})}
        result = self.configure(*profiles, overlay=overlay, images=images, hosted=hosted, claude=claude,
                                settings=settings)
        self.assertEqual(0, result.returncode, result.stderr)
        return json.loads(result.stdout)

    def setUp(self) -> None:
        """Render tracked inputs only and store JSON; fail on missing/invalid files."""
        self.config = self.render()

    def test_network_and_secret_boundaries(self) -> None:
        """Require isolated networks, loopback HTTP and a database/engine-only secret."""
        services = self.config["services"]
        self.assertEqual({"engine", "postgres", "codex"}, set(services))
        self.assertEqual({"data"}, set(services["postgres"]["networks"]))
        self.assertEqual({"inference"}, set(services["codex"]["networks"]))
        self.assertTrue(self.config["networks"]["data"]["internal"])
        self.assertFalse(self.config["networks"]["inference"].get("internal", False))
        # The engine alone may reach the optional model server, image worker, downloads and gateway, over internal networks.
        self.assertEqual({"web", "data", "models", "gateway", "images", "downloads"}, set(services["engine"]["networks"]))
        self.assertTrue(self.config["networks"]["models"]["internal"])
        self.assertTrue(self.config["networks"]["gateway"]["internal"])
        self.assertTrue(self.config["networks"]["images"]["internal"])
        self.assertTrue(self.config["networks"]["downloads"]["internal"])
        for name, service in services.items():
            if name != "engine":
                self.assertFalse(service.get("ports"))
            self.assertNotIn("network_mode", service)
        engine = services["engine"]
        self.assertEqual(1, len(engine["ports"]))
        self.assertEqual("127.0.0.1", engine["ports"][0]["host_ip"])
        self.assertEqual(8080, engine["ports"][0]["target"])
        self.assertEqual("packaged", engine["environment"]["SPRING_PROFILES_ACTIVE"])
        self.assertNotIn("SPRING_DATASOURCE_PASSWORD", engine["environment"])
        self.assertEqual("10001:10001", engine["user"])
        self.assertTrue(engine["read_only"])
        self.assertEqual(["ALL"], engine["cap_drop"])
        self.assertIn("no-new-privileges:true", engine["security_opt"])
        self.assertEqual({"postgres", "codex"}, set(engine["depends_on"]))
        self.assertTrue(all(value["condition"] == "service_healthy"
                            for value in engine["depends_on"].values()))
        database = services["postgres"]
        self.assertEqual("/run/secrets/postgres_password",
                         database["environment"]["POSTGRES_PASSWORD_FILE"])
        self.assertNotIn("POSTGRES_PASSWORD", database["environment"])
        self.assertEqual([{"source": "postgres_password", "target": "/run/secrets/postgres_password"}],
                         database["secrets"])
        self.assertEqual(database["secrets"], engine["secrets"])
        runtime = services["codex"]
        self.assertFalse(runtime.get("secrets"))
        self.assertFalse(runtime.get("environment"))
        self.assertEqual("10001:10001", runtime["user"])
        # Without an init, SIGTERM to the PID 1 runtime is ignored (P01.4).
        self.assertIs(True, runtime["init"])
        self.assertTrue(runtime["read_only"])
        self.assertEqual(["ALL"], runtime["cap_drop"])
        self.assertIn("no-new-privileges:true", runtime["security_opt"])

    def test_storage_and_image_boundaries(self) -> None:
        """Reject host binds and shared account/data mounts; require pinned inputs."""
        expected = {
            "engine": {"content": "/var/lib/engine/content",
                       "assets": "/var/lib/engine/assets",
                       "runtime_ipc": "/tmp/codex-daemon-10001"},
            "postgres": {"database": "/var/lib/postgresql"},
            "codex": {"runtime_account": "/var/lib/runtime/home",
                      "runtime_workspace": "/var/lib/runtime/workspace",
                      "runtime_ipc": "/tmp/codex-daemon-10001"},
        }
        for name, mounts in expected.items():
            service = self.config["services"][name]
            self.assertEqual(mounts, {mount["source"]: mount["target"]
                                      for mount in service["volumes"]})
            self.assertTrue(all(mount["type"] == "volume" for mount in service["volumes"]))
            self.assertEqual("30s", service["stop_grace_period"])
        image = self.config["services"]["postgres"]["image"]
        engine = self.config["services"]["engine"]
        self.assertEqual("docker/engine/Dockerfile", engine["build"]["dockerfile"])
        ipc_mount = next(mount for mount in engine["volumes"] if mount["source"] == "runtime_ipc")
        self.assertTrue(ipc_mount["read_only"])
        self.assertEqual("postgres:18.6-trixie@sha256:"
                         "edb0c08dc33befd0262ab3b5cf1c4f3f8cfd8b09e88c05b45adee29d6761ddb6", image)
        build = self.config["services"]["codex"]["build"]
        self.assertEqual((ROOT / "docker/codex-runtime").as_posix(),
                         Path(build["context"]).as_posix())
        ipc = self.config["volumes"]["runtime_ipc"]["driver_opts"]
        self.assertEqual({"type": "tmpfs", "device": "tmpfs",
                          "o": "uid=10001,gid=10001,mode=0700"}, ipc)

    def test_second_runtime_runs_only_under_its_profile(self) -> None:
        """Selecting the profile adds one service and three volumes, and changes no other service."""
        selected = self.render("claude")
        self.assertNotIn("claude", self.config["services"])
        self.assertEqual(set(self.config["services"]) | {"claude"}, set(selected["services"]))
        self.assertEqual(["claude"], selected["services"]["claude"]["profiles"])
        self.assertEqual(self.config["services"], {name: service for name, service in selected["services"].items()
                                                   if name != "claude"})
        self.assertEqual({"claude_account", "claude_workspace", "claude_ipc"},
                         set(selected["volumes"]) - set(self.config["volumes"]))
        self.assertEqual(self.config["networks"], selected["networks"])

    def test_second_runtime_boundaries(self) -> None:
        """Require the container profile of the first runtime, private volumes and a key that is a read-only file."""
        selected = self.render("claude", "models", "images", "gateway", "model-fetch")
        runtime = selected["services"]["claude"]
        self.assertEqual((ROOT / "docker/claude-runtime").as_posix(), Path(runtime["build"]["context"]).as_posix())
        self.assertFalse(runtime["build"].get("args"), "neither a key nor another client may come in through the build")
        dockerfile = (ROOT / "docker/claude-runtime/Dockerfile").read_text(encoding="utf-8")
        version = re.search(r"^ARG CLIENT_VERSION=(\S+)$", dockerfile, re.M).group(1)
        self.assertEqual(f"rpg-engine/claude-runtime:{version}", runtime["image"])
        self.assertEqual("linux/amd64", runtime["platform"])
        self.assertFalse(runtime.get("ports"))
        self.assertNotIn("network_mode", runtime)
        self.assertEqual({"inference"}, set(runtime["networks"]))
        self.assertNotIn("inference", selected["services"]["engine"]["networks"])
        for absent in ("secrets", "env_file", "command", "entrypoint", "depends_on"):
            self.assertFalse(runtime.get(absent), absent)
        # Two names, neither of which its own start guard refuses; the key itself is never a variable.
        self.assertEqual({"SUPERVISOR_AUTH_MODE": "subscription",
                          "SUPERVISOR_API_KEY_FILE": "/run/secrets/claude/api-key"}, runtime["environment"])
        self.assertEqual("10001:10001", runtime["user"])
        self.assertIs(True, runtime["init"])
        self.assertTrue(runtime["read_only"])
        self.assertEqual(["ALL"], runtime["cap_drop"])
        self.assertIn("no-new-privileges:true", runtime["security_opt"])
        self.assertEqual("30s", runtime["stop_grace_period"])
        mounts = {mount["target"]: mount for mount in runtime["volumes"]}
        key = mounts.pop("/run/secrets/claude")
        self.assertEqual({"/var/lib/runtime/home": "claude_account", "/var/lib/runtime/workspace": "claude_workspace",
                          "/run/claude-ipc": "claude_ipc"}, {target: mount["source"] for target, mount in mounts.items()})
        self.assertTrue(all(mount["type"] == "volume" for mount in mounts.values()))
        self.assertEqual(("bind", True), (key["type"], key["read_only"]))
        # Without a setting it is the empty directory: a stored key must not reach a subscription runtime.
        self.assertTrue(Path(key["source"]).as_posix().endswith("/.local/claude-no-key"), key["source"])
        self.assertIs(False, self.model_bind_creates_host_path(key, "claude"))
        self.assertEqual({"/run/claude-schemas:uid=10001,gid=10001,mode=0700", "/tmp:exec,mode=1777"},
                         set(runtime["tmpfs"]))
        self.assertEqual(self.config["volumes"]["runtime_ipc"]["driver_opts"],
                         selected["volumes"]["claude_ipc"]["driver_opts"])
        # The paths are the ones the server uses, and no other service sees the account or the key.
        server = (ROOT / "docker/claude-runtime/runtime_server.py").read_text(encoding="utf-8")
        for path in ("/run/claude-ipc/runtime.sock", "/run/claude-schemas", "/var/lib/runtime/home",
                     "/var/lib/runtime/workspace"):
            self.assertIn(f'Path("{path}")', server)
        for name, service in selected["services"].items():
            if name != "claude":
                sources = {Path(str(mount.get("source"))).as_posix() for mount in service.get("volumes") or []}
                self.assertFalse({"claude_account", "claude_workspace", "claude_ipc"} & sources, name)
                self.assertFalse(any("claude" in source.rsplit("/", 1)[-1] for source in sources), name)

    def test_the_claude_overlay_replaces_the_runtime_and_nothing_else(self) -> None:
        """The engine waits for and talks to one runtime; the other does not start, and no slot keeps its models."""
        baseline = self.render("claude")
        selected = self.render("claude", claude=True)
        self.assertEqual({"engine", "postgres", "claude"}, set(selected["services"]))
        before, engine = baseline["services"]["engine"], selected["services"]["engine"]
        # Compose versions render an empty value as "" or null; the engine reads both as unassigned.
        self.assertEqual({**{name: value or "" for name, value in before["environment"].items()}, **CLAUDE_SETTINGS},
                         {name: value or "" for name, value in engine["environment"].items()})
        self.assertEqual({"postgres", "claude"}, set(engine["depends_on"]))
        self.assertTrue(all(value["condition"] == "service_healthy" for value in engine["depends_on"].values()))
        added = [mount for mount in engine["volumes"] if mount not in before["volumes"]]
        self.assertEqual(len(before["volumes"]) + 1, len(engine["volumes"]))
        self.assertEqual([("volume", "claude_ipc", "/run/claude-ipc", True)],
                         [(mount["type"], mount["source"], mount["target"], mount.get("read_only")) for mount in added])
        changed = {"environment", "depends_on", "volumes"}
        self.assertEqual({key: value for key, value in before.items() if key not in changed},
                         {key: value for key, value in engine.items() if key not in changed})
        for name in ("postgres", "claude"):
            self.assertEqual(baseline["services"][name], selected["services"][name])
        packaged = (ROOT / "backend/src/main/resources/application-packaged.properties").read_text(encoding="utf-8")
        self.assertIn("\nengine.inference.claude.socket-path=/run/claude-ipc/runtime.sock", packaged)

    def test_the_claude_overlay_cannot_be_half_undone_by_the_environment_file(self) -> None:
        """Only the sign-in mode is the owner's to set, and it reaches the engine and the runtime alike."""
        settings = {"NARRATION_RUNTIME": "codex", "CLAUDE_AUTH_MODE": "api-key",
                    **dict.fromkeys(CLAUDE_SETTINGS, "other")}
        services = self.render("claude", claude=True, settings=settings)["services"]
        environment = services["engine"]["environment"]
        self.assertEqual({**CLAUDE_SETTINGS, "ENGINE_INFERENCE_CLAUDE_AUTH_MODE": "api-key"},
                         {name: environment[name] or "" for name in CLAUDE_SETTINGS})
        self.assertEqual("api-key", services["claude"]["environment"]["SUPERVISOR_AUTH_MODE"])

    def test_the_setting_without_the_overlay_leaves_a_contradiction_that_the_engine_refuses(self) -> None:
        """`docker compose up` by hand with claude in .env must not run the engine beside the other runtime."""
        environment = self.render(settings={"NARRATION_RUNTIME": "claude"})["services"]["engine"]["environment"]
        self.assertEqual(("claude", "unix"), (environment["ENGINE_INFERENCE_RUNTIME"],
                                              environment["ENGINE_INFERENCE_CODEX_TRANSPORT"]))
        selection = (ROOT / "backend/src/main/java/org/rpgengine/inference/SelectedRuntime.java").read_text(encoding="utf-8")
        self.assertIn('" is claude, so " + TRANSPORT + " must be disabled"', selection)

    def test_the_claude_overlay_combines_with_every_optional_service(self) -> None:
        """All overlays together give the engine the settings of each, and still start one narration runtime."""
        selected = self.render("claude", "models", "images", "gateway", claude=True, overlay=True, images=True, hosted=True)
        self.assertEqual({"engine", "postgres", "claude", "models", "image-worker", "models-download", "gateway"},
                         set(selected["services"]))
        environment = selected["services"]["engine"]["environment"]
        for name, value in {**CLAUDE_SETTINGS, **GATEWAY_SETTINGS, **IMAGE_SETTINGS, **MODEL_SETTINGS}.items():
            self.assertEqual(value, environment[name] or "", name)

    def test_model_server_runs_only_under_its_profile(self) -> None:
        """Selecting the profile adds the server and the downloads, and changes no other service."""
        selected = self.render("models")
        self.assertNotIn("models", self.config["services"])
        self.assertEqual(set(self.config["services"]) | {"models", "models-download"}, set(selected["services"]))
        self.assertEqual(["models"], selected["services"]["models"]["profiles"])
        self.assertEqual(self.config["services"], {name: service for name, service in selected["services"].items()
                                                   if name not in {"models", "models-download"}})
        # A default start must not wait for, or implicitly start, the optional server.
        self.assertNotIn("models", self.config["services"]["engine"]["depends_on"])

    def test_the_default_engine_has_no_local_backend_address(self) -> None:
        """A plain start configures the database, owner and narration runtime: no local server, and images off."""
        environment = self.config["services"]["engine"]["environment"]
        self.assertEqual({"SPRING_PROFILES_ACTIVE", "SPRING_DATASOURCE_URL", "SPRING_DATASOURCE_USERNAME",
                          "ENGINE_HTTP_OWNER_ID", "ENGINE_HTTP_ORIGIN", "ENGINE_PROVISIONING_ENABLED",
                          "ENGINE_PRESENTATION_IMAGES_ENABLED", PROFILE_SETTING, *PLAY_SETTINGS, *NARRATION_SETTINGS},
                         set(environment))
        self.assertEqual("unix", environment["ENGINE_INFERENCE_CODEX_TRANSPORT"])
        self.assertEqual("codex", environment["ENGINE_INFERENCE_RUNTIME"])
        self.assertEqual("false", environment["ENGINE_PRESENTATION_IMAGES_ENABLED"])
        text = (ROOT / "compose.yaml").read_text(encoding="utf-8")
        for name in ("ENGINE_INFERENCE_LOCAL_URL", "ENGINE_INFERENCE_IMAGE_WORKER_URL", "ENGINE_INFERENCE_ADMISSION_",
                     "ENGINE_INFERENCE_MODEL_DOWNLOADS_URL"):
            self.assertNotIn(name, text)
        # A profile alone selects its service and does not give the engine the address.
        for profile in ("models", "images"):
            with self.subTest(profile=profile):
                self.assertEqual(environment, self.render(profile)["services"]["engine"]["environment"])

    def test_an_empty_transport_setting_keeps_the_runtime_enabled(self) -> None:
        """The engine refuses a blank transport, so an empty setting means `unix`; `disabled` passes through."""
        for value, expected in (("", "unix"), ("disabled", "disabled")):
            with self.subTest(value=value):
                engine = self.render(settings={"ENGINE_INFERENCE_CODEX_TRANSPORT": value})["services"]["engine"]
                self.assertEqual(expected, engine["environment"]["ENGINE_INFERENCE_CODEX_TRANSPORT"])

    def test_the_engine_receives_the_slot_lines_of_the_environment_file(self) -> None:
        """Every slot line reaches the engine unchanged; emptied lines arrive empty, which means unassigned."""
        example = example_settings()
        environment = self.config["services"]["engine"]["environment"]
        # Compose versions render an empty interpolation as "" or null; the engine reads both as unset.
        self.assertEqual({name: example[name] for name in SLOT_SETTINGS},
                         {name: environment[name] or "" for name in SLOT_SETTINGS})
        emptied = self.render(settings=dict.fromkeys(SLOT_SETTINGS, ""))["services"]["engine"]["environment"]
        self.assertFalse([name for name in SLOT_SETTINGS if emptied[name]])

    def test_optional_help_during_play_has_the_documented_defaults(self) -> None:
        """A plain start and an emptied line give the default, which calls no runtime by itself; the owner's value passes through."""
        environment = self.config["services"]["engine"]["environment"]
        self.assertEqual(PLAY_SETTINGS, {name: environment[name] for name in PLAY_SETTINGS})
        self.assertFalse(set(PLAY_SETTINGS) & set(example_settings()), "the example must leave every switch commented")
        chosen = {name: "ai" if name == "ENGINE_GUIDE_MODE" else "false" if value == "true" else "true"
                  for name, value in PLAY_SETTINGS.items()}
        for settings, expected in ((dict.fromkeys(PLAY_SETTINGS, ""), PLAY_SETTINGS), (chosen, chosen)):
            with self.subTest(settings=settings):
                changed = self.render(settings=settings)["services"]["engine"]["environment"]
                self.assertEqual({**environment, **expected}, changed)

    def test_the_engine_receives_the_hardware_profile_unchanged(self) -> None:
        """The launcher's one-line JSON reaches the engine as the same text; without one the value is empty."""
        # Compose versions render an empty interpolation as "" or null; the engine reads both as no profile.
        self.assertFalse(self.config["services"]["engine"]["environment"][PROFILE_SETTING])
        fixture = ROOT / "backend/src/test/resources/inference/hardware-profiles/reference-host.json"
        document = "".join(fixture.read_text(encoding="utf-8").splitlines())
        engine = self.render(settings={PROFILE_SETTING: document})["services"]["engine"]
        self.assertEqual(document, engine["environment"][PROFILE_SETTING])

    def test_the_engine_receives_the_owner_and_origin_that_the_launcher_exports(self) -> None:
        """Without the launcher the owner is empty and the origin is the default port's (ADR 0046)."""
        environment = self.config["services"]["engine"]["environment"]
        # Compose versions render an empty interpolation as "" or null; both leave admission unconfigured.
        self.assertFalse(environment["ENGINE_HTTP_OWNER_ID"])
        self.assertEqual("http://127.0.0.1:8080", environment["ENGINE_HTTP_ORIGIN"])
        self.assertEqual("true", environment["ENGINE_PROVISIONING_ENABLED"])
        owner = "0f1e2d3c-4b5a-4978-8a6b-5c4d3e2f1a0b"
        rendered = subprocess.run(
            ["docker", "compose", "--env-file", str(ROOT / ".env.example"), "--file", str(ROOT / "compose.yaml"),
             "config", "--format", "json"],
            capture_output=True, text=True, timeout=30, check=False,
            env={**{name: value for name, value in os.environ.items() if name != "COMPOSE_PROFILES"},
                 "ENGINE_HTTP_OWNER_ID": owner, "ENGINE_HTTP_ORIGIN": "http://127.0.0.1:9191"})
        self.assertEqual(0, rendered.returncode, rendered.stderr)
        exported = json.loads(rendered.stdout)["services"]["engine"]["environment"]
        self.assertEqual(owner, exported["ENGINE_HTTP_OWNER_ID"])
        self.assertEqual("http://127.0.0.1:9191", exported["ENGINE_HTTP_ORIGIN"])

    def test_the_model_overlay_gives_the_engine_the_service_address_and_changes_nothing_else(self) -> None:
        """The engine gets the addresses of `models` and `models-download`; nothing else differs."""
        baseline = self.render("models")
        selected = self.render("models", overlay=True)
        engine = selected["services"]["engine"]
        url = engine["environment"]["ENGINE_INFERENCE_LOCAL_URL"]
        # Scheme, host and port only: the adapter refuses a path, and the host is the service name.
        self.assertEqual("http://models:8080", url)
        server = selected["services"]["models"]
        command = server["command"]
        self.assertEqual("8080", command[command.index("--port") + 1])
        self.assertIn("models", engine["networks"])
        self.assertIn("models", server["networks"])
        self.assertTrue(selected["networks"]["models"]["internal"])
        self.assertEqual({**baseline["services"]["engine"]["environment"], **MODEL_SETTINGS}, engine["environment"])
        self.assertEqual({key: value for key, value in baseline["services"]["engine"].items() if key != "environment"},
                         {key: value for key, value in engine.items() if key != "environment"})
        self.assertEqual({name: service for name, service in baseline["services"].items() if name != "engine"},
                         {name: service for name, service in selected["services"].items() if name != "engine"})
        self.assertEqual(baseline["networks"], selected["networks"])
        self.assertEqual(baseline["volumes"], selected["volumes"])
        # The overlay alone, with no profile, still adds no service.
        self.assertEqual(set(self.config["services"]), set(self.render(overlay=True)["services"]))

    def assert_only_the_engine_environment_differs(self, baseline: dict, selected: dict) -> None:
        """Require two renderings equal in everything but the environment of the engine."""
        def without_engine_environment(config: dict) -> dict:
            engine = {key: value for key, value in config["services"]["engine"].items() if key != "environment"}
            return {**config, "services": {**config["services"], "engine": engine}}
        self.assertEqual(without_engine_environment(baseline), without_engine_environment(selected))

    def test_the_images_overlay_configures_the_engine_and_changes_nothing_else(self) -> None:
        """The engine gets both addresses, the admission settings and the switch for images (ADR 0060, ADR 0063)."""
        baseline = self.render("images")
        selected = self.render("images", images=True)
        self.assertEqual(set(self.config["services"]) | {"image-worker", "models-download"}, set(selected["services"]))
        environment = selected["services"]["engine"]["environment"]
        # Compose versions render an empty interpolation as "" or null; the engine reads both as unset.
        self.assertEqual({**baseline["services"]["engine"]["environment"], **IMAGE_SETTINGS},
                         {name: "" if name in IMAGE_SETTINGS and value is None else value
                          for name, value in environment.items()})
        self.assert_only_the_engine_environment_differs(baseline, selected)
        # The address is the service's own name and port, on a network that both join.
        self.assertIn("images", selected["services"]["engine"]["networks"])
        self.assertIn("images", selected["services"]["image-worker"]["networks"])
        # The overlay alone, with no profile, still adds no service.
        self.assertEqual(set(self.config["services"]), set(self.render(images=True)["services"]))

    def test_the_images_overlay_needs_the_budget_that_the_launcher_computes(self) -> None:
        """Without a GPU budget Compose refuses the overlay and names the command that computes one."""
        for settings in ({}, {"ENGINE_INFERENCE_ADMISSION_GPU_BUDGET_MIB": ""}):
            with self.subTest(settings=settings):
                refused = self.configure("images", images=True, settings=settings)
                self.assertNotEqual(0, refused.returncode)
                self.assertIn("--with-images", refused.stderr)

    def test_the_owner_sizes_replace_the_defaults_of_the_images_overlay(self) -> None:
        """Every size and wait of the overlay is the owner's to set; the address and the switches are not."""
        owned = {name: "11" for name in IMAGE_SETTINGS
                 if name.endswith(("_MIB", "_SECONDS"))}
        self.assertEqual(8, len(owned))
        fixed = {name: value for name, value in IMAGE_SETTINGS.items() if name not in owned}
        environment = self.render("images", images=True,
                                  settings={**owned, **dict.fromkeys(fixed, "other")})["services"]["engine"]["environment"]
        self.assertEqual({**fixed, **owned}, {name: environment[name] for name in IMAGE_SETTINGS})

    def test_both_overlays_combine(self) -> None:
        """`--with-models --with-images` gives the engine the settings of both overlays, and both services."""
        baseline = self.render("models", "images")
        selected = self.render("models", "images", overlay=True, images=True)
        self.assertEqual(set(self.config["services"]) | {"models", "image-worker", "models-download"},
                         set(selected["services"]))
        environment = selected["services"]["engine"]["environment"]
        self.assertEqual(set(self.config["services"]["engine"]["environment"]) | set(IMAGE_SETTINGS) | set(MODEL_SETTINGS),
                         set(environment))
        # Both overlays name the same download service.
        self.assertEqual("http://models-download:8080", environment["ENGINE_INFERENCE_MODEL_DOWNLOADS_URL"])
        self.assertEqual("http://models:8080", environment["ENGINE_INFERENCE_LOCAL_URL"])
        self.assertEqual("http://image-worker:8080", environment["ENGINE_INFERENCE_IMAGE_WORKER_URL"])
        self.assert_only_the_engine_environment_differs(baseline, selected)

    def test_the_gateway_overlay_gives_the_engine_the_address_and_changes_nothing_else(self) -> None:
        """Three new names and the switch for images: no key, no provider address, and no other service differs."""
        baseline = self.render("gateway")
        selected = self.render("gateway", hosted=True)
        self.assertEqual(set(self.config["services"]) | {"gateway"}, set(selected["services"]))
        before = baseline["services"]["engine"]["environment"]
        environment = selected["services"]["engine"]["environment"]
        self.assertEqual({**before, **GATEWAY_SETTINGS}, environment)
        self.assertEqual(set(GATEWAY_SETTINGS) - {"ENGINE_PRESENTATION_IMAGES_ENABLED"}, set(environment) - set(before))
        self.assert_only_the_engine_environment_differs(baseline, selected)
        # The address is the service's own name and listening port, on a network that both join.
        self.assertIn("gateway", selected["services"]["engine"]["networks"])
        self.assertIn("gateway", selected["services"]["gateway"]["networks"])
        self.assertIn("LISTEN_PORT = 8080\n", (ROOT / "docker/gateway/gateway.py").read_text(encoding="utf-8"))
        # The overlay alone, with no profile, still adds no service.
        self.assertEqual(set(self.config["services"]), set(self.render(hosted=True)["services"]))

    def test_the_owner_sets_only_the_dialect_and_the_quality_of_the_gateway_overlay(self) -> None:
        """The two names of .env.example reach the engine; the address and the switch are fixed."""
        settings = {"OPENAI_COMPATIBLE_DIALECT": "generic", "OPENAI_IMAGE_QUALITY": "low",
                    **dict.fromkeys(GATEWAY_SETTINGS, "other")}
        environment = self.render("gateway", hosted=True, settings=settings)["services"]["engine"]["environment"]
        self.assertEqual({**GATEWAY_SETTINGS, "ENGINE_INFERENCE_HOSTED_OPENAI_DIALECT": "generic",
                          "ENGINE_INFERENCE_HOSTED_IMAGE_QUALITY": "low"},
                         {name: environment[name] for name in GATEWAY_SETTINGS})
        example = (ROOT / ".env.example").read_text(encoding="utf-8")
        for name in ("OPENAI_COMPATIBLE_DIALECT", "OPENAI_IMAGE_QUALITY"):
            self.assertIn(f"\n#{name}=", example)

    def test_the_images_and_gateway_overlays_agree_on_the_setting_they_share(self) -> None:
        """All three overlays together give the engine the settings of each, with no conflict between them."""
        environment = self.render("models", "images", "gateway", overlay=True, images=True,
                                  hosted=True)["services"]["engine"]["environment"]
        self.assertEqual({"ENGINE_PRESENTATION_IMAGES_ENABLED"}, set(IMAGE_SETTINGS) & set(GATEWAY_SETTINGS))
        for name, value in {**GATEWAY_SETTINGS, **IMAGE_SETTINGS, **MODEL_SETTINGS}.items():
            self.assertEqual(value, environment[name] or "", name)

    def model_bind_creates_host_path(self, weights: dict, service: str = "models") -> bool:
        """Return whether a bind of `service` may create its host path; fail if it cannot be told.

        Compose 5.x prints `bind.create_host_path` even when false, while 2.x omits it.
        A rendered value is used as printed. When it is omitted, `compose.yaml` itself
        must set `create_host_path: false` explicitly on the volume with that target in
        that service, so a missing key never passes for a safe setting. A volume that the
        service reuses through a YAML anchor is read where the anchor defines it.
        """
        rendered = weights.get("bind", {}).get("create_host_path")
        if rendered is not None:
            return rendered
        text = (ROOT / "compose.yaml").read_text(encoding="utf-8")
        block = re.search(rf"^  {re.escape(service)}:\n((?:    .*\n|\n)*)", text, re.M)
        self.assertIsNotNone(block, f"compose.yaml has no {service} service")
        entries = block.group(1)
        # A merged entry with its own `bind` would replace the shared one, which is the one read below.
        self.assertNotRegex(entries, r"(?m)^      - <<: \*.*\n(?:        .*\n)*?        bind:")
        for name in re.findall(r"^      - (?:<<: )?\*([\w-]+)$", entries, re.M):
            shared = re.search(rf"^      - &{re.escape(name)}\n((?:        .*\n)+)", text, re.M)
            self.assertIsNotNone(shared, f"compose.yaml defines no volume {name}")
            entries += shared.group(1)
        setting = re.findall(rf"^\s+target: {re.escape(weights['target'])}\n(?:\s+read_only: \w+\n)?\s+bind:\s*\{{\s*create_host_path:\s*(\w+)\s*\}}\s*$",
                             entries, re.M)
        self.assertEqual(["false"], setting,
                         "the rendered bind omits create_host_path and compose.yaml does not set it false")
        return False

    def test_model_server_boundaries(self) -> None:
        """Require the launcher's pin, a read-only model bind and no way off its network."""
        selected = self.render("models")
        server = selected["services"]["models"]
        launcher = (ROOT / "start.sh").read_text(encoding="utf-8")
        pin = re.search(r'^readonly MODEL_SERVER_IMAGE="([^"]+)"$', launcher, re.M)
        self.assertIsNotNone(pin)
        self.assertEqual(pin.group(1), server["image"])
        self.assertRegex(server["image"], r":server-cuda-b\d+@sha256:[0-9a-f]{64}$")
        self.assertNotIn("build", server)
        # No published port, host network, or second network reaching PostgreSQL or the runtime.
        self.assertFalse(server.get("ports"))
        self.assertNotIn("network_mode", server)
        self.assertEqual({"models"}, set(server["networks"]))
        self.assertTrue(selected["networks"]["models"]["internal"])
        for name in ("postgres", "codex"):
            self.assertNotIn("models", selected["services"][name]["networks"])
        # The bind is the only mount: no account, database, socket or Docker control path.
        self.assertEqual(1, len(server["volumes"]))
        weights = server["volumes"][0]
        self.assertEqual(("bind", "/models", True),
                         (weights["type"], weights["target"], weights["read_only"]))
        self.assertTrue(Path(weights["source"]).as_posix().endswith("/.local/models"), weights["source"])
        self.assertIs(False, self.model_bind_creates_host_path(weights))
        self.assertFalse(server.get("secrets"))
        self.assertEqual({"LLAMA_CACHE": "/tmp/llama-cache"}, server["environment"])
        self.assertEqual("65534:65534", server["user"])
        self.assertIs(True, server["init"])
        self.assertTrue(server["read_only"])
        self.assertEqual(["ALL"], server["cap_drop"])
        self.assertIn("no-new-privileges:true", server["security_opt"])
        self.assertTrue(server["gpus"])
        self.assertEqual("30s", server["stop_grace_period"])
        command = server["command"]
        self.assertEqual("/models", command[command.index("--models-dir") + 1])
        self.assertEqual("1", command[command.index("--models-max") + 1])
        # A chat request must not load a model beside a running batch; test_model_server.py runs this flag.
        self.assertIn("--no-models-autoload", command)
        self.assertNotIn("--models-autoload", command)
        # An explicit model argument would disable router mode, and a fetch path would need egress.
        for forbidden in ("--model", "-m", "--hf-repo", "-hf", "--model-url", "-mu"):
            self.assertNotIn(forbidden, command)

    def test_image_worker_runs_only_under_its_profile(self) -> None:
        """Selecting the profile adds the worker and the downloads, and changes no other service."""
        selected = self.render("images")
        self.assertNotIn("image-worker", self.config["services"])
        self.assertEqual(set(self.config["services"]) | {"image-worker", "models-download"}, set(selected["services"]))
        self.assertEqual(["images"], selected["services"]["image-worker"]["profiles"])
        self.assertEqual(self.config["services"], {name: service for name, service in selected["services"].items()
                                                   if name not in {"image-worker", "models-download"}})
        # A default start must not wait for, build or implicitly start the optional worker.
        self.assertNotIn("image-worker", self.config["services"]["engine"]["depends_on"])

    def test_image_worker_boundaries(self) -> None:
        """Require a local build, a read-only model bind, the safe policy and no way off its network."""
        selected = self.render("images", "models", "gateway", "model-fetch")
        worker = selected["services"]["image-worker"]
        self.assertEqual((ROOT / "docker/image-worker").as_posix(), Path(worker["build"]["context"]).as_posix())
        self.assertFalse(worker["build"].get("args"))
        self.assertEqual("rpg-engine/image-worker:0.1.0", worker["image"])
        self.assertFalse(worker.get("ports"))
        self.assertNotIn("network_mode", worker)
        self.assertEqual({"images"}, set(worker["networks"]))
        self.assertTrue(selected["networks"]["images"]["internal"])
        # The engine is the only peer: no other service joins, whatever is selected.
        for name, service in selected["services"].items():
            if name not in {"image-worker", "engine"}:
                self.assertNotIn("images", set(service.get("networks") or {}), name)
        self.assertEqual(1, len(worker["volumes"]))
        weights = worker["volumes"][0]
        self.assertEqual(("bind", "/models", True), (weights["type"], weights["target"], weights["read_only"]))
        self.assertEqual(selected["services"]["models"]["volumes"][0]["source"], weights["source"])
        self.assertIs(False, self.model_bind_creates_host_path(weights, "image-worker"))
        self.assertFalse(worker.get("secrets"))
        self.assertFalse(worker.get("env_file"))
        # An empty checkpoint means the recommended default.
        self.assertEqual({"IMAGE_CONTENT_POLICY": "safe", "IMAGE_CHECKPOINT": ""}, worker["environment"])
        self.assertEqual("10003:10003", worker["user"])
        self.assertIs(True, worker["init"])
        self.assertTrue(worker["read_only"])
        self.assertEqual(["ALL"], worker["cap_drop"])
        self.assertIn("no-new-privileges:true", worker["security_opt"])
        self.assertTrue(worker["gpus"])
        self.assertEqual("30s", worker["stop_grace_period"])

    def test_model_fetch_runs_only_under_its_profile(self) -> None:
        """Selecting the profile adds its five services and changes no other service."""
        selected = self.render("model-fetch")
        helpers = {"models-license", "models-fetch", "models-check", "models-remove", "models-advise"}
        self.assertFalse(helpers & set(self.config["services"]))
        self.assertEqual(set(self.config["services"]) | helpers, set(selected["services"]))
        self.assertEqual(self.config["services"], {name: service for name, service
                                                   in selected["services"].items() if name not in helpers})
        directory = self.render("models")["services"]["models"]["volumes"][0]["source"]
        for name in ("models-fetch", "models-check", "models-remove"):
            self.assertEqual(directory, self.helper_mounts(selected, name)["/models"]["source"], name)

    def helper_mounts(self, rendered: dict, name: str) -> dict:
        """Return the mounts of one model helper service by target."""
        return {mount["target"]: mount for mount in rendered["services"][name]["volumes"]}

    def test_model_fetch_boundaries(self) -> None:
        """Only the fetch service has egress; it and the remove service alone write, to the model directory."""
        selected = self.render("model-fetch")
        image = selected["services"]["models-fetch"]["image"]
        self.assertRegex(image, r"^python:3\.15\.1-slim-trixie@sha256:[0-9a-f]{64}$")
        adr = (ROOT / "docs" / "adr" / "0009-toolchain-baseline.md").read_text(encoding="utf-8")
        self.assertIn(image, adr)
        inputs = {"/opt/model-fetch", "/catalog/model-catalog.json"}
        # Service, network mode, and whether it may write the model directory (None: not mounted).
        for name, network, writes in (("models-license", "none", None), ("models-fetch", "bridge", True),
                                      ("models-check", "none", False), ("models-remove", "none", True)):
            with self.subTest(name):
                service = selected["services"][name]
                self.assertEqual(network, service["network_mode"])
                self.assertEqual(image, service["image"])
                self.assertNotIn("build", service)
                self.assertNotIn("networks", service)
                self.assertFalse(service.get("ports"))
                self.assertFalse(service.get("secrets"))
                self.assertFalse(service.get("environment"))
                self.assertFalse(service.get("depends_on"))
                self.assertEqual("65534:65534", service["user"])
                self.assertTrue(service["read_only"])
                self.assertEqual(["ALL"], service["cap_drop"])
                self.assertIn("no-new-privileges:true", service["security_opt"])
                self.assertEqual(["python", "-I", "-B", "/opt/model-fetch/model_fetch.py"], service["entrypoint"])
                mounts = self.helper_mounts(selected, name)
                self.assertEqual(inputs if writes is None else inputs | {"/models"}, set(mounts))
                for target in inputs:
                    self.assertEqual("bind", mounts[target]["type"])
                    self.assertIs(True, mounts[target]["read_only"])
                # The real catalog is the only input: no variable can replace its path.
                self.assertTrue(Path(mounts["/catalog/model-catalog.json"]["source"]).as_posix().endswith(
                    "/backend/src/main/resources/inference/model-catalog.json"))
                self.assertTrue(Path(mounts["/opt/model-fetch"]["source"]).as_posix().endswith("/docker/model-fetch"))
                if writes is not None:
                    self.assertEqual(writes, not mounts["/models"].get("read_only", False))
                    self.assertIs(False, self.model_bind_creates_host_path(mounts["/models"], name))

    def test_model_download_boundaries(self) -> None:
        """The service has the only route out, writes only the model directory and is reachable only by the engine."""
        self.assertNotIn("models-download", self.config["services"])
        self.assertNotIn("downloads_egress", self.config["networks"])
        self.assertNotIn("models-download", self.config["services"]["engine"]["depends_on"])
        selected = self.render("models", "images", "gateway", "model-fetch", settings={"MODELS_USER": "1234:5678"})
        services = selected["services"]
        service, fetch = services["models-download"], services["models-fetch"]
        self.assertEqual({"models", "images"}, set(service["profiles"]))
        # The program, the catalog and the directory are those of the command; only the entry differs.
        self.assertEqual(fetch["image"], service["image"])
        self.assertNotIn("build", service)
        self.assertEqual(self.helper_mounts(selected, "models-fetch"), self.helper_mounts(selected, "models-download"))
        self.assertIs(False, self.model_bind_creates_host_path(self.helper_mounts(selected, "models-download")["/models"],
                                                               "models-download"))
        self.assertEqual(["python", "-I", "-B", "/opt/model-fetch/model_downloads.py"], service["entrypoint"])
        self.assertEqual(["--catalog", "/catalog/model-catalog.json", "--models-dir", "/models"], service["command"])
        self.assertEqual({"downloads", "downloads_egress"}, set(service["networks"]))
        self.assertNotIn("network_mode", service)
        self.assertTrue(selected["networks"]["downloads"]["internal"])
        self.assertFalse(selected["networks"]["downloads_egress"].get("internal", False))
        for name, other in services.items():
            joined = set(other.get("networks") or {})
            if name != "models-download":
                self.assertNotIn("downloads_egress", joined, name)
            if name not in {"models-download", "engine"}:
                self.assertNotIn("downloads", joined, name)
        for absent in ("ports", "secrets", "environment", "env_file", "depends_on"):
            self.assertFalse(service.get(absent), absent)
        # start.sh exports the host account; without it the service runs as nobody.
        self.assertEqual("1234:5678", service["user"])
        self.assertEqual("65534:65534", self.render("images")["services"]["models-download"]["user"])
        self.assertTrue(service["read_only"])
        self.assertEqual(["ALL"], service["cap_drop"])
        self.assertIn("no-new-privileges:true", service["security_opt"])

    def test_the_advice_service_is_the_engine_image_with_nothing_attached(self) -> None:
        """It gets the hardware profile and no network, volume, secret or other setting (P21.3-F.7)."""
        selected = self.render("model-fetch")
        advice, engine = selected["services"]["models-advise"], selected["services"]["engine"]
        self.assertEqual(engine["image"], advice["image"])
        self.assertEqual(engine["build"], advice["build"])
        self.assertEqual(["models-advise"], advice["command"])
        self.assertFalse(advice.get("entrypoint"))
        self.assertEqual("none", advice["network_mode"])
        self.assertEqual({"ENGINE_INFERENCE_HARDWARE_PROFILE": ""}, advice["environment"])
        for absent in ("volumes", "secrets", "ports", "networks", "depends_on"):
            self.assertFalse(advice.get(absent), absent)
        self.assertEqual(engine["user"], advice["user"])
        self.assertTrue(advice["read_only"])
        self.assertEqual(["ALL"], advice["cap_drop"])
        self.assertIn("no-new-privileges:true", advice["security_opt"])
        self.assertIs(True, advice["healthcheck"]["disable"])

    def test_gateway_runs_only_under_its_profile(self) -> None:
        """Selecting the profile adds one service and changes no other service."""
        selected = self.render("gateway")
        self.assertNotIn("gateway", self.config["services"])
        self.assertEqual(set(self.config["services"]) | {"gateway"}, set(selected["services"]))
        self.assertEqual(["gateway"], selected["services"]["gateway"]["profiles"])
        self.assertEqual(self.config["services"], {name: service for name, service
                                                   in selected["services"].items() if name != "gateway"})
        # A default start must not wait for, or implicitly start, the optional gateway.
        self.assertNotIn("gateway", self.config["services"]["engine"]["depends_on"])
        # Nothing but the profile creates the route out or the budget volume.
        self.assertNotIn("gateway_egress", self.config["networks"])
        self.assertNotIn("gateway_state", self.config["volumes"])

    def test_gateway_networks_are_shared_only_as_declared(self) -> None:
        """Only the gateway has the egress network, and only the engine shares its private one."""
        selected = self.render("gateway", "models", "model-fetch")
        services = selected["services"]
        gateway = services["gateway"]
        self.assertEqual({"gateway", "gateway_egress"}, set(gateway["networks"]))
        self.assertNotIn("network_mode", gateway)
        self.assertFalse(gateway.get("ports"))
        self.assertTrue(selected["networks"]["gateway"]["internal"])
        self.assertFalse(selected["networks"]["gateway_egress"].get("internal", False))
        for name, service in services.items():
            joined = set(service.get("networks") or {})
            if name != "gateway":
                self.assertNotIn("gateway_egress", joined, name)
            if name not in {"gateway", "engine"}:
                self.assertNotIn("gateway", joined, name)
        # The route to the keys never crosses the database, runtime, browser or model networks.
        self.assertFalse({"data", "inference", "web", "models"} & set(gateway["networks"]))

    def test_gateway_keys_are_runtime_only(self) -> None:
        """Keys and the allowlist are read-only host paths; no other route can bring in a secret."""
        gateway = self.render("gateway")["services"]["gateway"]
        mounts = {mount["target"]: mount for mount in gateway["volumes"]}
        self.assertEqual({"/etc/gateway/destinations.json", "/run/secrets/gateway", "/var/lib/gateway"}, set(mounts))
        # The one writable path is a named volume of counts, so no key file can be replaced from here.
        state = mounts.pop("/var/lib/gateway")
        self.assertEqual(("volume", "gateway_state"), (state["type"], state["source"]))
        self.assertFalse(state.get("read_only", False))
        for mount in mounts.values():
            self.assertEqual("bind", mount["type"])
            self.assertIs(True, mount["read_only"])
            self.assertIs(False, self.model_bind_creates_host_path(mount, "gateway"))
        self.assertTrue(Path(mounts["/run/secrets/gateway"]["source"]).as_posix().endswith("/.local/secrets/gateway"))
        self.assertTrue(Path(mounts["/etc/gateway/destinations.json"]["source"]).as_posix().endswith(
            "/.local/gateway/destinations.json"))
        self.assertFalse(gateway.get("environment"), "a key must never travel in a variable")
        self.assertFalse(gateway.get("env_file"))
        self.assertFalse(gateway.get("secrets"), "the database password is not this service's")
        self.assertFalse(gateway["build"].get("args"), "a key must never travel in a build argument")
        self.assertFalse(gateway["build"].get("secrets"))
        self.assertFalse(gateway.get("command"), "a key must never travel in an argument")
        # The engine and every other service stay away from these paths.
        for name, service in self.render("gateway")["services"].items():
            if name != "gateway":
                sources = {Path(str(mount.get("source"))).as_posix() for mount in service.get("volumes", [])}
                self.assertFalse(any("/.local/secrets/gateway" in source or "/.local/gateway" in source for source in sources), name)
                self.assertNotIn("gateway_state", sources, name)

    def test_gateway_is_confined_and_pinned(self) -> None:
        """Require the container profile and a build on the digest that ADR 0009 records."""
        gateway = self.render("gateway")["services"]["gateway"]
        self.assertEqual("10002:10002", gateway["user"])
        self.assertTrue(gateway["read_only"])
        self.assertEqual(["ALL"], gateway["cap_drop"])
        self.assertIn("no-new-privileges:true", gateway["security_opt"])
        self.assertEqual("15s", gateway["stop_grace_period"])
        self.assertEqual((ROOT / "docker/gateway").as_posix(), Path(gateway["build"]["context"]).as_posix())
        dockerfile = (ROOT / "docker/gateway/Dockerfile").read_text(encoding="utf-8")
        base = re.findall(r"^FROM (\S+)$", dockerfile, re.M)
        self.assertEqual(1, len(base))
        self.assertRegex(base[0], r"^python:3\.15\.1-slim-trixie@sha256:[0-9a-f]{64}$")
        self.assertEqual(self.render("model-fetch")["services"]["models-fetch"]["image"], base[0])
        adr = (ROOT / "docs" / "adr" / "0009-toolchain-baseline.md").read_text(encoding="utf-8")
        self.assertIn(base[0], adr)
        self.assertIn("USER 10002:10002", dockerfile)
        self.assertNotRegex(dockerfile, r"(?m)^(ARG|ENV)\b", "a key must have no way into the build")


class ExampleSlotsTest(unittest.TestCase):
    """Check the slot lines that a new installation copies into its .env; no Docker is needed."""

    def test_the_example_assigns_every_text_slot_completely_from_the_pinned_catalog(self) -> None:
        """Every pair, alternatives included, exists in the pinned runtime's catalog and appears once.

        A runtime upgrade that drops a model or an effort fails here, before an owner's tasks are refused.
        """
        catalog = json.loads((ROOT / "docker/codex-runtime/engine-model-catalog.json").read_text(encoding="utf-8"))
        offered = {(model["slug"], level["effort"])
                   for model in catalog["models"] for level in model["supported_reasoning_levels"]}
        example = example_settings()
        for slot in TEXT_SLOTS:
            with self.subTest(slot=slot):
                prefix = f"ENGINE_INFERENCE_SLOTS_{slot}_"
                pairs = [(example[prefix + "MODEL"], example[prefix + "EFFORT"])]
                alternatives = example[prefix + "ALTERNATIVES"]
                pairs += [tuple(entry.split("@")) for entry in alternatives.split(",")] if alternatives else []
                self.assertLessEqual(set(pairs), offered)
                self.assertEqual(len(pairs), len(set(pairs)), "the engine refuses a repeated pair")


if __name__ == "__main__":
    unittest.main()
