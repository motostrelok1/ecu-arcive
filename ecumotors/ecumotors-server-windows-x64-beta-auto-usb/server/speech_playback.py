"""Позиция уже синтезированной речи, только в памяти сервера."""

import asyncio
from dataclasses import dataclass
import re
import secrets
import time


PCM_BYTES_PER_SECOND = 32000


@dataclass(frozen=True)
class SpeechBookmark:
    pcm: bytes
    offset: int = 0


@dataclass
class SpokenReply:
    bookmark: SpeechBookmark
    dialogue: str
    identity: str
    started: float = 0


class SpeechPlayback:
    def __init__(self):
        self.expiry = None
        self.clear()

    def clear(self):
        if self.expiry is not None:
            self.expiry.cancel()
        self.expiry = None
        self.reply = None
        self.pending = None
        self.saved = None

    def start(self, bookmark, dialogue):
        self.reply = SpokenReply(bookmark, dialogue, secrets.token_hex(16))
        self._retain()
        return self.reply

    def interrupt(self, identity=None, played=None):
        reply = self.reply
        if reply is None or not reply.started:
            return
        if identity:
            if identity != reply.identity or not re.fullmatch(r'[0-9]{1,8}', played or ''):
                return
            played_bytes = int(played)
        else:
            # Совместимость с платами без отчёта о фактически проигранных байтах.
            if self.pending is not None:
                return
            played_bytes = int(max(0, time.monotonic() - reply.started - 1) * PCM_BYTES_PER_SECOND)
        if self.pending and self.pending[0] != reply.identity:
            return
        start = reply.bookmark.offset + (played_bytes & ~1)
        if start >= len(reply.bookmark.pcm):
            return
        self.pending = (reply.identity, reply.dialogue, SpeechBookmark(reply.bookmark.pcm, start))
        self._retain()

    def pending_for(self, dialogue):
        return bool(self.pending and self.pending[1] == dialogue)

    def pause(self, dialogue):
        if self.pending_for(dialogue):
            self.saved = self.pending[2]
            self.pending = None
            self.reply = None
            self._retain()
            return True
        return False

    def take(self, dialogue, *, automatic=False):
        if self.pending_for(dialogue):
            bookmark = self.pending[2]
            self.pending = None
        elif not automatic:
            bookmark = self.saved
        else:
            return None
        if bookmark is not None:
            self.saved = None
        return bookmark

    def _retain(self):
        if self.expiry is not None:
            self.expiry.cancel()
        self.expiry = asyncio.get_running_loop().call_later(300, self.clear)
