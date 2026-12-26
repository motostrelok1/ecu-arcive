"""Короткий буфер PCM для обращения, сказанного слитно с именем."""

import asyncio


class WakePhrase:
    # Два подтверждения имени и очередь декодера могут занять больше 1,5 с.
    MAX_BYTES = 3 * 16000 * 2

    def __init__(self):
        self.expiry = None
        self.clear()

    def clear(self):
        if self.expiry is not None:
            self.expiry.cancel()
        self.expiry = None
        self.session = None
        self.sequence = None
        self.audio = bytearray()
        self.detected = False

    def add(self, session, sequence, pcm):
        if self.detected:
            return
        if self.session != session or self.sequence + 1 != sequence:
            self.clear()
            self.session = session
        self.sequence = sequence
        self.audio.extend(pcm)
        if len(self.audio) > self.MAX_BYTES:
            del self.audio[:-self.MAX_BYTES]
        self._expire_after(2)

    def confirm(self, session):
        if self.session == session:
            self.detected = True
            self._expire_after(9)

    def take(self, session):
        if not session or not self.detected or session != self.session:
            return b''
        audio = bytes(self.audio)
        self.clear()
        return audio

    def _expire_after(self, seconds):
        if self.expiry is not None:
            self.expiry.cancel()
        self.expiry = asyncio.get_running_loop().call_later(seconds, self.clear)
