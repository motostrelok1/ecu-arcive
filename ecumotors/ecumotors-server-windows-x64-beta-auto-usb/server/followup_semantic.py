"""Локальная смысловая близость реплики; не распознаёт личность/направление голоса."""
import math
import httpx
from server.followup_examples import ASSISTANT,HUMAN

MODEL='embeddinggemma:300m-qat-q8_0'

class LocalRecipient:
    def __init__(self,timeout=4):
        self.timeout=timeout
        self.examples=None

    def _embed(self,texts,timeout=None):
        with httpx.Client(timeout=timeout or self.timeout,trust_env=False) as client:
            r=client.post('http://127.0.0.1:11434/api/embed',json={
                'model':MODEL,'input':texts,'keep_alive':-1,
                'options':{'num_thread':2}})
            r.raise_for_status();vectors=r.json()['embeddings']
        if len(vectors)!=len(texts):raise ValueError('Invalid embedding count')
        size=len(vectors[0]) if vectors else 0
        if not 128<=size<=4096 or any(len(v)!=size or any(type(x) not in (int,float) or not math.isfinite(x) for x in v) for v in vectors):
            raise ValueError('Invalid local embeddings')
        return vectors

    def prepare(self):
        self.examples=self._embed(ASSISTANT+HUMAN,timeout=60)

    def classify(self,text,history=(),name='',game_active=False):
        if self.examples is None:raise RuntimeError('Recipient model not prepared')
        vector=self._embed([text[:2000]])[0]
        if len(vector)!=len(self.examples[0]):raise ValueError('Embedding dimension changed')
        scores=[sum(x*y for x,y in zip(vector,example)) for example in self.examples]
        positive=max(scores[:len(ASSISTANT)]);negative=max(scores[len(ASSISTANT):])
        # Консервативный отказ: недостаточно одной близости к человеческому тексту.
        # Неясную реплику принимаем, чтобы не блокировать свободный второй вопрос.
        return 'human' if negative>=0.60 and negative-positive>=0.08 else 'assistant'
