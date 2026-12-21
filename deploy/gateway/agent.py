"""One local Compose project per agent, Python 3.9+."""
import json
import os
from pathlib import Path
import re
import signal
import subprocess
import tempfile
import time
import urllib.request

cfg = os.environ


def replace_value(text, key, value):
    pattern = re.compile(r"^([ \t]*(?:-[ \t]+)?" + re.escape(key) +
                         r"""(?:[ \t]*:[ \t]+|=))(["']?)[\w./:%?&=+@~,#!-]+\2([ \t]*(?:#.*)?\r?)$""", re.M)
    def replace(m):
        quote = '"' if ':' in m[1] else ''
        return m[1] + quote + value + quote + m[3]
    updated, count = pattern.subn(replace, text)
    if count != 1:
        raise ValueError("Expected one literal setting")
    return updated


def atomic(path, content):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as out:
        temp = Path(out.name)
        out.write(content)
        out.flush()
        os.fsync(out.fileno())
    try:
        info = path.stat()
        os.chown(temp, info.st_uid, info.st_gid)
        os.chmod(temp, info.st_mode & 0o777)
        os.replace(temp, path)
    finally:
        temp.unlink(missing_ok=True)


def compose(timeout=20):
    raw = subprocess.check_output(["docker", "compose", "-f", cfg["COMPOSE_PATH"],
                                   "config", "--format", "json"], timeout=timeout, stderr=subprocess.DEVNULL)
    return json.loads(raw)


def deploy():
    with subprocess.Popen(["bash", "deploy.sh"], start_new_session=True,
                          stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) as proc:
        try:
            return "ok" if proc.wait(timeout=180) == 0 else "deploy"
        except subprocess.TimeoutExpired:
            os.killpg(proc.pid, signal.SIGKILL)
            return "timeout"


def execute(task):
    key, value = task["param"], task["value"]
    if (key != cfg["ALLOWED_PARAM"] or not re.fullmatch("[A-Za-z_][A-Za-z0-9_]*", key)
            or not re.fullmatch("[a-zA-Z0-9_./:%?&=+@~,#!-]{1,512}", value)):
        return "config"
    path = Path(cfg["CONFIG_PATH"])
    if path.is_symlink() or not path.is_file() or not Path("deploy.sh").is_file():
        return "config"
    old = path.read_bytes()
    try:
        updated = replace_value(old.decode(), key, value).encode()
        expected = compose()
        env = expected["services"][cfg["SERVICE_NAME"]]["environment"]
        if key not in env:
            return "config"
        env[key] = value
    except (ValueError, KeyError, subprocess.SubprocessError):
        return "config"
    if old != path.read_bytes():
        return "config"
    backups = Path(cfg["STATE_DIRECTORY"]) / "backups"
    backups.mkdir(exist_ok=True, mode=0o700)
    with (backups / str(time.time_ns())).open("xb") as file:
        file.write(old)
    for expired in sorted(backups.iterdir())[:-20]:
        if expired.name.isdecimal():
            expired.unlink()
    atomic(path, updated)
    result = "error"
    try:
        result = deploy() if compose() == expected else "config"
        return result
    finally:
        if result != "ok" and path.read_bytes() == updated:
            atomic(path, old)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def snapshot():
    # Only report the approved gateway, never the full Docker environment.
    if cfg["ALLOWED_PARAM"] != "CHATPROXY":
        return None
    service = cfg["SERVICE_NAME"]
    data = {"param":"CHATPROXY", "configured":None, "running":None}
    def safe(value):
        if isinstance(value, str) and re.fullmatch(r"https?://[a-zA-Z0-9._:/%~-]{1,504}", value):
            return value
        return None
    try:
        data["configured"] = safe(compose(5)["services"][service]["environment"]["CHATPROXY"])
    except (OSError, subprocess.SubprocessError, KeyError, ValueError, TypeError):
        pass
    def output(*args):
        return subprocess.check_output(["docker", *args], timeout=4, stderr=subprocess.DEVNULL, text=True)
    try:
        ids = output("compose", "-f", cfg["COMPOSE_PATH"], "ps", "-q", service).split()
        if len(ids)==1 and re.fullmatch("[a-f0-9]{12,64}", ids[0]):
            fmt = ('{{if .State.Running}}{{range .Config.Env}}'
                   '{{if and (ge (len .) 10) (eq (slice . 0 10) "CHATPROXY=")}}'
                   '{{println .}}{{end}}{{end}}{{end}}')
            lines = output("inspect", "--format", fmt, ids[0]).splitlines()
            values = [line.partition("=")[2] for line in lines if line.startswith("CHATPROXY=")]
            if len(values)==1:
                data["running"] = safe(values[0])
    except (OSError, subprocess.SubprocessError, ValueError):
        pass
    return data


def main():
    import fcntl
    os.umask(0o077)
    lock = (Path(cfg["STATE_DIRECTORY"]) / "lock").open("a")
    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    endpoint = cfg["CONTROL_URL"].rstrip("/") + "/api/console/gateway/agent"
    if not endpoint.startswith("https://"):
        raise ValueError("HTTPS required")
    headers = {"Content-Type": "application/json", "X-Agent-Key": cfg.pop("AGENT_KEY")}
    node = int(cfg["NODE_ID"])
    client = urllib.request.build_opener(NoRedirect())
    report = None
    last_read = -float("inf")
    while True:
        try:
            if report or time.monotonic()-last_read >= 15:
                sample = snapshot()
                last_read = time.monotonic()
            request = urllib.request.Request(endpoint, json.dumps({"id":node, "snapshot":sample, **(report or {})}).encode(), headers)
            with client.open(request, timeout=12) as response:
                body = json.load(response)
            if not body.get("ok"):
                raise ValueError()
            report = None
            task = body.get("data")
            if task:
                try:
                    result = execute(task)
                except Exception:
                    result = "error"
                report = {"job": task["job"], "result": result}
                continue
        except Exception as exc:
            print("Gateway poll failed:", type(exc).__name__, flush=True)
        time.sleep(5)


if __name__ == "__main__":
    main()
