import sys
import unittest
from pathlib import Path
from unittest.mock import Mock, patch
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "app"))
from cloud import build_payload, parse_response
from clock_tools import get_time_answer
from gigaedge_tools import parse_command, parse_result
from assistant import Assistant, needs_search


class CoreTests(unittest.TestCase):
    def test_edge_command(self):
        self.assertEqual(parse_command("Включи чайник."), ("kettle", 0, "Чайник", True))
        self.assertEqual(parse_command("Выключи люстру"), ("light", 1, "Люстра", False))
        self.assertIsNone(parse_command("Почему небо голубое?"))

    def test_edge_result(self):
        out = "<start_function_call><f_set_device_parameter><d_kettle>0<arg_sep><p_rw_on_off><arg_sep>true"
        self.assertEqual(parse_result(out), ("kettle", 0, True))
        with self.assertRaises(ValueError):
            parse_result(out + "\n" + out)
        with self.assertRaises(ValueError):
            parse_result("unknown")

    def test_clock(self):
        self.assertIn("В Варшаве сейчас", get_time_answer("Сколько времени в Варшаве"))
        self.assertIn("В Томске сейчас", get_time_answer("Сколько времени в Томске"))
        self.assertIn("Пока не знаю", get_time_answer("Сколько времени в неизвестном городе"))
        self.assertIsNone(get_time_answer("Какая погода в Москве"))

    def test_payload(self):
        p = build_payload("Какая погода завтра?", search=True)
        self.assertEqual(p["model_options"]["max_tokens"], 128)
        self.assertEqual(p["tool_config"]["mode"], "forced")
        self.assertNotIn("tools", build_payload("Почему небо голубое"))
        self.assertEqual(build_payload("Объясни подробно")["model_options"]["max_tokens"], 512)
        self.assertTrue(needs_search("Найди новости АвтоВАЗа"))
        self.assertFalse(needs_search("Почему небо голубое"))

    def test_parse_response(self):
        data = {"messages": [{"role": "assistant", "content": [
            {"text": "**Снег.** [sources=[1]]", "inline_data": {
                "sources": {"1": {"url": "https://example.com", "title": "Источник"}}}}]}],
            "usage": {"input_tokens": 100, "output_tokens": 10, "total_tokens": 110}}
        text, sources, usage = parse_response(data)
        self.assertEqual(text, "Снег.")
        self.assertEqual(sources, {"https://example.com": "Источник"})
        self.assertEqual(usage["total_tokens"], 110)

    def test_sources_no_cloud(self):
        client = Mock()
        client.ask.return_value = ("Снег.", {"https://example.com": "Источник"}, {}, "stop")
        factory = Mock(return_value=client)
        a = Assistant(mute=True, cloud_factory=factory)
        a.answer("Какая погода в Москве")
        a.answer("Покажи источники")
        self.assertEqual(client.ask.call_count, 1)

    def test_local_no_cloud(self):
        factory = Mock()
        a = Assistant(mute=True, cloud_factory=factory)
        with patch("assistant.get_edge_answer", return_value="Виртуальный чайник включен"):
            a.answer("Включи чайник")
        factory.assert_not_called()


if __name__ == "__main__":
    unittest.main()
