"""Свежие заголовки из фиксированных RSS; без выдуманных новостей и полного текста статей."""
from dataclasses import dataclass
from datetime import datetime,timedelta,timezone
from email.utils import parsedate_to_datetime
import html
import re
import time
from urllib.parse import urlsplit
import httpx
from defusedxml.ElementTree import fromstring

SOURCES={
    'tass':('ТАСС','https://tass.ru/rss/v2.xml',{'tass.ru'}),
    'rbc':('РБК','https://rssexport.rbc.ru/rbcnews/news/30/full.rss',{'www.rbc.ru','rbc.ru'}),
}
MSK=timezone(timedelta(hours=3))
MONTHS=('января','февраля','марта','апреля','мая','июня','июля','августа','сентября','октября','ноября','декабря')

@dataclass(frozen=True)
class NewsItem:
    title: str
    link: str
    published: datetime
    categories: tuple

@dataclass(frozen=True)
class NewsRequest:
    topic: str=''

def requested_news(text,assistant_name=''):
    phrase=text.casefold().strip()
    if assistant_name:phrase=re.sub(r'^'+re.escape(assistant_name.casefold())+r'\b[\s,!:—-]*','',phrase)
    if not re.search(r'\bновост',phrase):return None
    if not re.match(r'^(?:новости|какие новости|что (?:за |с )?новост|последние новости|свежие новости|(?:расскажи|прочитай|включи|дай)\b)',phrase):return None
    topics={'science':('наук','технолог','техник','космос'),'sport':('спорт',),'economy':('эконом','бизнес')}
    for topic,words in topics.items():
        if any(word in phrase for word in words):return NewsRequest(topic)
    return NewsRequest()

def clean_title(text):
    text=html.unescape(re.sub('<[^>]*>',' ',text or ''))
    return ' '.join(''.join(c for c in text if c.isprintable() or c.isspace()).split())

def parse_feed(content,source_id,now=None):
    if len(content)>512000:raise ValueError('News feed too large')
    label,url,hosts=SOURCES[source_id]
    root=fromstring(content,forbid_dtd=True)
    now=now or datetime.now(timezone.utc);rows=[];seen=set()
    for item in root.findall('./channel/item'):
        title=clean_title(item.findtext('title'));link=(item.findtext('link') or '').strip()
        if not title or len(title)>280 or urlsplit(link).hostname not in hosts:continue
        try:published=parsedate_to_datetime(item.findtext('pubDate') or '')
        except (ValueError,TypeError):continue
        if published.tzinfo is None:continue
        if not -timedelta(minutes=5)<=now-published<=timedelta(hours=24):continue
        if link in seen:continue
        seen.add(link);rows.append(NewsItem(title,link,published,tuple(clean_title(x.text) for x in item.findall('category'))))
    return sorted(rows,key=lambda row:row.published,reverse=True)

class NewsFeed:
    def __init__(self,source_id='tass'):
        if source_id not in SOURCES:raise ValueError('Unknown news source')
        self.source_id=source_id;self.items=[];self.expires=0

    def latest(self,topic=''):
        if time.monotonic()>=self.expires:
            chunks=[];size=0
            with httpx.Client(timeout=12,trust_env=False,follow_redirects=False,headers={'User-Agent':'ECUMOTORS-AI/0.1 RSS'}) as client:
                with client.stream('GET',SOURCES[self.source_id][1]) as response:
                    response.raise_for_status()
                    for chunk in response.iter_bytes(8192):
                        size+=len(chunk)
                        if size>512000:raise ValueError('News feed too large')
                        chunks.append(chunk)
            self.items=parse_feed(b''.join(chunks),self.source_id)
            self.expires=time.monotonic()+120
        now=datetime.now(timezone.utc)
        rows=[row for row in self.items if -timedelta(minutes=5)<=now-row.published<=timedelta(hours=24)]
        filters={'science':('наук','технолог','космос'),'sport':('спорт',),'economy':('эконом','бизнес')}
        if topic:
            if topic not in filters:raise ValueError('Unknown news topic')
            rows=[row for row in rows if any(word in ' '.join(row.categories).casefold() for word in filters[topic])]
        return rows[:3]

    def spoken_summary(self,topic=''):
        rows=self.latest(topic);source=SOURCES[self.source_id][0]
        if not rows:return f'В ленте {source} не нашлось свежих заголовков за последние сутки по этому запросу.'
        result=f'Последние доступные заголовки. Источник {source}. '
        for item in rows:
            date=item.published.astimezone(MSK)
            line=f'{date.day} {MONTHS[date.month-1]}, {date.hour}:{date.minute:02d}. {item.title}. '
            if len(result)+len(line)>500:break
            result+=line
        return result.strip()
