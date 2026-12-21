import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import agent


class GatewayTest(unittest.TestCase):
    def test_live_report(self):
        with patch.dict(agent.cfg, ALLOWED_PARAM="CHATPROXY", COMPOSE_PATH="compose.yml", SERVICE_NAME="app"), patch.object(agent,"compose") as model, patch.object(agent.subprocess,"check_output") as out:
            model.return_value={"services":{"app":{"environment":{"CHATPROXY":"https://file.example"}}}}
            out.side_effect=["a"*64, "CHATPROXY=https://running.example","a"*64,
                             "CHATPROXY=https://user:pass@example.com", ""]
            self.assertEqual(agent.snapshot(),dict(param="CHATPROXY",configured="https://file.example",running="https://running.example"))
            self.assertIsNone(agent.snapshot()["running"])
            self.assertIsNone(agent.snapshot()["running"])

    def test_script_name(self):
        with patch.object(agent.subprocess, "Popen") as popen:
            popen.return_value.__enter__.return_value.wait.return_value = 0
            self.assertEqual(agent.deploy(), "ok")
            self.assertEqual(popen.call_args.args[0], ["bash", "deploy.sh"])

    def test_chatproxy(self):
        old = "https://chat-xyhelper111-hsidph10.hyjl.tech"
        new = "https://backup.example.com"
        source = f"""version: '3.8'
services:
  chatgpt-share-server:
    ports:
      - 8300:8001
    environment:
      TZ: Asia/Shanghai
      CHATPROXY: "{old}"
"""
        self.assertEqual(agent.replace_value(source, "CHATPROXY", new), source.replace(old, new))

    def test_unique(self):
        for text in ["URL=a\nURL=b", "URL=${OTHER}", "OTHER=x"]:
            with self.assertRaises(ValueError):
                agent.replace_value(text, "URL", "new")
        self.assertEqual(agent.replace_value("  - URL=https://a\n", "URL", "https://b"), "  - URL=https://b\n")

    def test_execution(self):
        with TemporaryDirectory() as root:
            previous = os.getcwd()
            try:
                os.chdir(root)
                Path("deploy.sh").touch()
                path = Path("compose.yml")
                old = '  URL: "https://old" # keep\n'
                path.write_text(old)
                task = dict(param="URL", value="https://new")
                def compose():
                    val = path.read_text().split('"')[1]
                    return {"services":{"app":{"environment":{"URL":val}}}}
                with patch.dict(agent.cfg, ALLOWED_PARAM="URL", CONFIG_PATH=str(path),
                                SERVICE_NAME="app", STATE_DIRECTORY=root), patch.object(agent,"compose",compose), \
                        patch.object(agent.os,"chown",create=True), patch.object(agent,"deploy") as deploy:
                    self.assertEqual(agent.execute(dict(task,param="OTHER")), "config")
                    deploy.assert_not_called()
                    deploy.return_value = "deploy"
                    self.assertEqual(agent.execute(task), "deploy")
                    self.assertEqual(path.read_text(), old)
                    deploy.return_value = "ok"
                    self.assertEqual(agent.execute(task), "ok")
                    self.assertEqual(path.read_text(), old.replace("old","new"))
                    self.assertEqual(len(list(Path("backups").iterdir())), 2)
            finally:
                os.chdir(previous)


if __name__ == "__main__":
    unittest.main()
