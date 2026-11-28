"""构建离线内容包：词表（ECDICT）+ 例句（Tatoeba）→ content/pack/*.json

  words.json      [[词, 词频排名, 估算CEFR, 音标, 释义, 考试标签, CMU音素, 敏感(0/1)], ...]（按排名）
  sentences.json  [[id, 英文, 中文, 难度排名, 估算CEFR, [词…]], ...]（按难度；中文为空 = 这句还没有人工译文）
  pseudo.json     定级测试用的假词（不在任何词典里，但看着像英文）
  meta.json       版本、来源、授权、统计

来源与授权：
  ECDICT（MIT）https://github.com/skywind3000/ECDICT —— 词频 frq（COCA 系）/bnc、Collins 星级、牛津 3000、考试标签
  Tatoeba（CC BY 2.0 FR）—— 英文句子 + 人工中文译文（按 Tatoeba 的英中链接配对），每句保留原始句号做署名；
    早期版本用的是 manythings.org/anki 打包的中英句对，那批句子原样保留（编号、译文不变，录音和听学进度都挂在编号上）。
    中高阶的词很少有带人工译文的句子：给这些词补 Tatoeba 的英文原句，中文留空（不拿机器翻译顶，宁缺毋滥）
  CMUdict（BSD）—— 发音打分用的标准音素
  Brown 语料库（NLTK 版，带词性标注）—— 只用来统计每个词各词性实际出现的比例，给释义排序（不分发语料本身）
CEFR 是按词频排名的**估算**（A1≤800、A2≤2000、B1≤3500、B2≤6000、C1≤10000），界面上要标“估算”。

用法: .venv/bin/python content/build_content.py   （需要 opencc-python-reimplemented；源数据缓存在 .cache/content，缺了会自动下载）
"""
from __future__ import annotations

import csv
import json
import re
import sys
import urllib.request
import zipfile
from pathlib import Path

import opencc  # 繁体译文转简体（Tatoeba 里中文译文繁简混杂）

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / ".cache" / "content"
OUT = ROOT / "content" / "pack"
SOURCES = {
    "ecdict.csv": "https://github.com/skywind3000/ECDICT/raw/master/ecdict.csv",
    "cmn-eng.zip": "https://www.manythings.org/anki/cmn-eng.zip",
    "brown.zip": "https://raw.githubusercontent.com/nltk/nltk_data/gh-pages/packages/corpora/brown.zip",
    "tatoeba/eng_sentences.tsv.bz2": "https://downloads.tatoeba.org/exports/per_language/eng/eng_sentences.tsv.bz2",
    "tatoeba/cmn_sentences.tsv.bz2": "https://downloads.tatoeba.org/exports/per_language/cmn/cmn_sentences.tsv.bz2",
    "tatoeba/eng-cmn_links.tsv.bz2": "https://downloads.tatoeba.org/exports/per_language/eng/eng-cmn_links.tsv.bz2",
}
MAX_WORDS = 12000
# 词书补词：考试大纲里、但排在常用 1.2 万之外（或没有词频）的词，接在后面（排名 12001 起，估算 C2）。
# 只收有 CMU 音标的（能进词卡打分），常用 1.2 万的排名和例句都不受影响
EXAM_TAGS = {"zk", "gk", "cet4", "cet6", "ky", "ielts", "toefl", "gre"}
CEFR_CUTS = [(800, "A1"), (2000, "A2"), (3500, "B1"), (6000, "B2"), (10000, "C1")]
INFLECT = set("pdi3srt")  # ECDICT exchange 类型：过去式/过去分词/现在分词/三单/复数/比较级/最高级
# Tatoeba 里高频出现的人名：不在词频表里，但不该让句子变“难”
NAMES = {"tom", "mary", "john", "alice", "bob", "jack", "ken", "jim", "mike", "lucy", "emily", "bill", "jane", "paul", "susan", "boston", "london", "paris", "tokyo", "japan", "china", "america", "english", "french", "chinese", "japanese"}


NAME_RE = re.compile(r"(男子名|女子名|男名|女名|人名|姓氏|地名|昵称)")
# 缩写：拆成本体词（won't → will，can't → can，其余 n't 去掉；'m 're 's 'll 've 'd 只看前半）
CONTRACT = {"won't": "will", "can't": "can", "shan't": "shall", "ain't": "be"}


# 敏感话题：含这些词的例句不收；这些词留在词典里能查，但不排进每日新词（words.json 第 8 列 = 1）
SENSITIVE = set("""
suicide suicidal kill killed killing kills killer murder murdered murderer rape raped rapist sex sexual sexy porn pornography
drug drugs cocaine heroin marijuana overdose terrorist terrorism bomb bombing corpse corpses abortion naked nude prostitute
prostitution whore bitch slut fuck fucking shit bastard damn dick pussy genocide massacre torture tortured hang hanged hanging
gun guns shoot shooting shot stab stabbed bleed bleeding blood bloody cancer funeral grave coffin divorce racist nazi hitler
""".split())


def cefr(rank: int) -> str:
    for cut, band in CEFR_CUTS:
        if rank <= cut:
            return band
    return "C2"


def fetch() -> None:
    CACHE.mkdir(parents=True, exist_ok=True)
    for name, url in SOURCES.items():
        p = CACHE / name
        if not p.exists():
            p.parent.mkdir(parents=True, exist_ok=True)
            print("下载", url, flush=True)
            urllib.request.urlretrieve(url, p)
    if not (CACHE / "cmn" / "cmn.txt").exists():
        zipfile.ZipFile(CACHE / "cmn-eng.zip").extractall(CACHE / "cmn")


def load_cmu() -> dict[str, str]:
    p = ROOT / "spikes" / "m0" / "web" / "samples" / "cmudict.min.json"
    return json.loads(p.read_text())


def clean_trans(t: str) -> str:
    """老规则（只留前三行）：现在只用来决定收不收这个词——词表和排名必须和以前一模一样（进度、定级都挂在排名上）"""
    lines = [ln.strip() for ln in t.replace("\\n", "\n").split("\n") if ln.strip() and not ln.strip().startswith("[")]
    return "；".join(lines[:3])[:120]


# ---------------- 释义排序：按这个词实际怎么用 ----------------
# ECDICT 的释义按词性排（名词在前），不按常用程度：will 头一条是“n. 意志”，can 是“vt. 装罐”，well 是“n. 井”。
# 以前还只留前三行，will 的“aux. 将”、still 的“adv. 仍然”整条丢了。
# 现在：全部行都留；vt./vi./v. 合成一行“v.”；用 Brown 语料（100 万词、带词性标注）数这个词各词性出现的比例，
# 按比例从高到低排；语料里够多、但某个词性几乎没出现过的（get 的“n. 幼兽”）去掉。

ECDICT_POS = {"n": "n", "v": "v", "vt": "v", "vi": "v", "a": "a", "adj": "a", "adv": "adv", "aux": "aux", "prep": "prep",
              "conj": "conj", "pron": "pron", "art": "art", "int": "int", "interj": "int", "num": "num", "abbr": "abbr", "pl": "n"}
# 前几百个常用词里词典写坏了的（a 的冠词行是计算机术语），手工给
OVERRIDE = {
    "a": "art. 一, 一个, 每一；n. 字母 A",
    "an": "art. 一, 一个, 每一",
    # 词典把引导从句的 that 译成“以致, 因为”，排到第一会误导
    "that": "a. 那, 那个；pron. 那, 那个；conj. (引导从句, 常不译)；adv. 那么, 那样",
}
# Brown 里助动词 have / be / do 标的是动词，“aux.”这一行数不出来，不能按“没出现过”去掉；数词、缩写同理
NEVER_DROP = {"aux", "num", "abbr"}


def brown_class(tag: str) -> str | None:
    """Brown 词性标记 → 和 ECDICT 对得上的大类"""
    t = tag.lower()
    if t.startswith("fw-"):
        t = t[3:]
    t = t.split("+")[0].split("-")[0].rstrip("*$")
    if t in ("nn", "nns", "np", "nps", "nr", "nrs"):
        return "n"
    if t.startswith("vb") or t.startswith("be") or t in ("do", "dod", "doz", "hv", "hvd", "hvg", "hvn", "hvz"):
        return "v"
    if t == "md":
        return "aux"
    if t.startswith("jj"):
        return "a"
    if t in ("ap", "dt", "dti", "dts", "dtx", "abn", "abx", "ab"):
        return "det"  # 限定词（this / some / many）：词典里写成形容词或代词，两边都算
    if t == "wrb":
        return "wh"  # when / where / how：问句里是副词，从句里是连词，Brown 不分
    if t.startswith("rb") or t in ("rn", "rp", "ql", "qlp", "ex"):
        return "adv"
    if t in ("in", "to"):
        return "prep"
    if t in ("cc", "cs"):
        return "conj"
    if t.startswith("pp") or t in ("pn", "wp", "wps", "wpo", "wdt", "wpt"):
        return "pron"
    if t == "at":
        return "art"
    if t in ("cd", "od"):
        return "num"
    if t == "uh":
        return "int"
    return None


# 变形归到原形时，只认对得上的词性（saw 当名词是“锯”，不算 see 的）
INFL_OK = {"p": ("v", "aux"), "d": ("v", "aux"), "i": ("v",), "3": ("v", "aux"), "s": ("n",), "r": ("a", "adv"), "t": ("a", "adv")}


CLAUSE_TAGS = {"cs", "wdt", "wps", "wpo", "wrb", "to"}
OBJ_TAGS = {"nn", "nns", "np", "nps", "nr", "nrs", "ppo", "ppos", "ppl", "ppls", "pp$", "at", "dt", "dts", "dti", "ap", "abn", "cd", "ppss", "pps"}


def pos_counts() -> dict[str, dict[str, int]]:
    infl: dict[str, list[tuple[str, str]]] = {}
    with open(CACHE / "ecdict.csv", encoding="utf-8") as f:
        for x in csv.DictReader(f):
            w = x["word"]
            for kv in x["exchange"].split("/"):
                if ":" in kv:
                    k, v = kv.split(":", 1)
                    if k in INFL_OK and v and v != w:
                        infl.setdefault(v.lower(), []).append((w, k))
    counts: dict[str, dict[str, int]] = {}
    with zipfile.ZipFile(CACHE / "brown.zip") as z:
        for name in z.namelist():
            if not re.fullmatch(r"brown/c[a-r]\d\d", name):
                continue
            toks = [t.rsplit("/", 1) for t in z.read(name).decode("utf-8").split() if "/" in t]
            for j, (word, tag) in enumerate(toks):
                c = brown_class(tag)
                if not c:
                    continue
                word = word.lower()
                lems = [word] + [lem for lem, k in infl.get(word, ()) if c in INFL_OK[k]]
                # 动词后面紧跟宾语（名词、代词宾格、冠词限定词开头的名词短语）算及物，否则算不及物：
                # 用来排 vt. / vi. 的先后（stay 多半不及物“停留”，set 多半及物“放置”）
                obj = None
                if c == "v" and j + 1 < len(toks):
                    tl = tag.lower()
                    nxt = [t[1].lower().split("-")[0] for t in toks[j + 1:j + 3]]
                    prev = [t[1].lower() for t in toks[max(0, j - 2):j]]
                    if tl.startswith("vbn") and any(t.startswith("be") for t in prev):
                        obj = "_vt"  # 被动（was set）：及物
                    elif nxt[0] in OBJ_TAGS or nxt[0] in CLAUSE_TAGS:
                        obj = "_vt"  # 带宾语、带从句（wonder whether / want to）
                    elif nxt[0] == "rp" and len(nxt) > 1 and nxt[1] in OBJ_TAGS:
                        obj = "_vt"  # 短语动词带宾语（set up the table）
                    else:
                        obj = "_vi"
                for lem in lems:
                    d = counts.setdefault(lem, {})
                    d[c] = d.get(c, 0) + 1
                    if obj:
                        d[obj] = d.get(obj, 0) + 1
    return counts


def order_trans(word: str, t: str, counts: dict[str, dict[str, int]]) -> str:
    """词典释义 → 按常用程度排好、去掉生僻词性的一串“v. 说, 讲；n. 意见”"""
    if word in OVERRIDE:
        return OVERRIDE[word]
    lines = []  # [大类, 词性写法, 意思]
    for ln in t.replace("\\n", "\n").split("\n"):
        ln = ln.strip()
        if not ln or ln.startswith("["):
            continue
        m = re.match(r"^([a-z]+)\.\s*(.*)$", ln)
        cls = ECDICT_POS.get(m.group(1)) if m else None
        body = (m.group(2) if cls else ln).strip()
        if not body or body.startswith("["):
            continue  # “art. [计] 累加器”：整行是专业术语
        if cls == "v":
            prev = next((x for x in lines if x[0] == "v"), None)
            if prev:  # vt. / vi. 先各自记着，后面合成一行
                prev[3].append(body)
                prev[4].append(m.group(1))
                continue
            lines.append(["v", "v", body, [body], [m.group(1)]])
        else:
            lines.append([cls, m.group(1) if cls else "", body])
    for x in lines:
        if x[0] != "v":
            continue
        # vt. / vi. 合成一行“v.”：语料里这个动词多半带宾语，就 vt. 的意思在前，多半不带就 vi. 在前
        # （stay 不及物占多数 → 先“停留, 逗留”；set 及物占多数 → 先“放, 安置”）；拿不准（用得少）照词典原顺序。
        # “使…”这种使动的意思排在后面（turn 先“转弯”，再“使旋转”）
        cw = counts.get(word, {})
        vt_n, vi_n = cw.get("_vt", 0), cw.get("_vi", 0)
        parts = list(enumerate(x[3]))
        if len(parts) > 1 and vt_n + vi_n >= 10 and x[4][0] != x[4][1]:
            want = "vi" if vi_n > 1.5 * vt_n else "vt" if vt_n > 1.5 * vi_n else None
            if want:
                parts.sort(key=lambda p: (x[4][p[0]] != want, p[0]))
        senses: list[str] = []
        for _, part in parts:
            senses += [sv.strip() for sv in part.split(",") if sv.strip() and sv.strip() not in senses]
        x[2] = ", ".join([sv for sv in senses if not sv.startswith("使")] + [sv for sv in senses if sv.startswith("使")])
    lines = [x[:3] for x in lines]
    if any(x[0] for x in lines):
        lines = [x for x in lines if x[0]]  # 有词性的行之外，没写词性的多半是混进来的术语（find 的“寻找指定的字符串…”）
    if not lines:
        return ""
    for x in lines:  # 老写法“象”= 像（like 的“象, 如同”）
        x[2] = re.sub(r"(^|, )象(?=$|,|\.\.\.|…)", r"\1像", x[2])
    c = dict(counts.get(word, {}))
    have = {x[0] for x in lines}
    # 两边分法对不上的，按词典有的那几行重新归：
    #   限定词 → 形容词和代词都算；when 这类 → 副词和连词都算；
    #   like / as / since 当介词用常被标成连词（反过来也有）；no 被标成冠词（词典写的是形容词）
    total = sum(c.values())
    for a, bs in (("det", ("a", "pron")), ("wh", ("adv", "conj")), ("conj", ("prep",)), ("prep", ("conj",)), ("art", ("a",)), ("num", ("a", "n"))):
        if a in c and a not in have:
            n = c.pop(a)
            for b in bs:
                if b in have:
                    c[b] = c.get(b, 0) + n
    if total >= 8:
        share = {k: v / total for k, v in c.items()}
        keyed = sorted(enumerate(lines), key=lambda p: (-share.get(p[1][0], 0), p[0]))
        lines = [x for _, x in keyed]
        # 语料里出现得够多、这个词性却几乎没有：生僻用法（get 当名词“幼兽”），不放了
        if total >= 40:
            kept = [x for x in lines if share.get(x[0], 0) >= 0.01 or x[0] in NEVER_DROP]
            lines = kept or lines[:1]
    out = ""
    for _, label, body in lines:
        part = (f"{label}. " if label else "") + body
        if out and len(out) + len(part) + 1 > 200:
            break  # 太长截在整行上（第一行总要留）
        out = f"{out}；{part}" if out else part
    return out


def build_words(cmu: dict[str, str]) -> tuple[list[list], dict[str, str]]:
    counts = pos_counts()
    rows = []
    lemma: dict[str, str] = {}
    with open(CACHE / "ecdict.csv", encoding="utf-8") as f:
        for x in csv.DictReader(f):
            w = x["word"]
            if not re.fullmatch(r"[a-z][a-z'-]*[a-z]|[a-z]", w):
                continue  # 只要小写普通词：专名、缩写、词组另做
            frq, bnc = int(x["frq"] or 0), int(x["bnc"] or 0)
            rank = frq or bnc
            exam = bool(EXAM_TAGS & set(x["tag"].split()))
            if not rank and not exam:
                continue
            rank = rank or 10**7  # 没词频的考试词排最后
            ex = dict(kv.split(":", 1) for kv in x["exchange"].split("/") if ":" in kv)
            if "0" in ex and re.fullmatch(r"[a-z]+", ex["0"]):
                lemma.setdefault(w, ex["0"])
            core = (x["collins"] or "0") >= "3" or x["oxford"] == "1"
            if "0" in ex and set(ex.get("1", "")) <= INFLECT and not core:
                continue  # 纯变形（perceived）并到原形；running、thanks 这种常用独立词保留
            trans = clean_trans(x["translation"])
            if not trans or ((NAME_RE.search(trans) or trans.startswith("abbr.")) and not core):
                continue
            rows.append([w, rank, x["phonetic"], order_trans(w, x["translation"], counts) or trans, x["tag"], cmu.get(w, "")])
    rows.sort(key=lambda r: r[1])
    seen, out = set(), []
    for w, rank, ph, tr, tag, cmu_ph in rows:
        if w in seen:
            continue
        if len(out) >= MAX_WORDS and not (EXAM_TAGS & set(tag.split()) and cmu_ph):
            continue  # 1.2 万之后只补考试词
        if len(out) < MAX_WORDS and rank >= 10**7:
            continue  # 没词频的不挤进常用表
        seen.add(w)
        out.append([w, len(out) + 1, cefr(len(out) + 1), ph, tr, tag, cmu_ph, 1 if w in SENSITIVE else 0])  # 排名按去重后的顺序重排
    return out, lemma


def tokens(en: str) -> list[str]:
    return [t.lower() for t in re.findall(r"[A-Za-z]+(?:'[A-Za-z]+)?", en)]


def base_word(t: str, rank: dict[str, int], lemma: dict[str, str]) -> str:
    """句子里的词 → 词表里的词条：缩写拆开、变形还原成原形。"""
    if t in CONTRACT:
        t = CONTRACT[t]
    elif t.endswith("n't"):
        t = t[:-3]
    elif "'" in t:
        t = t.split("'")[0]
    if t == "i":
        return "i"
    if t in rank:
        return t
    return lemma.get(t, t)


def analyze(en: str, rank: dict[str, int], lemma: dict[str, str], cmu: dict[str, str], max_toks: int = 14) -> tuple[int, list[str]] | None:
    """一句英文能不能当例句：词数合适、每个词都能打分、不碰敏感话题、没有词表外的词。能就返回（难度排名, 句里的词条）"""
    toks = tokens(en)
    if not (3 <= len(toks) <= max_toks):
        return None
    if any(t not in cmu for t in toks):
        return None  # 每个词都要能打分
    bases = [base_word(t, rank, lemma) for t in toks]
    if any(t in SENSITIVE or b in SENSITIVE or lemma.get(b, "") in SENSITIVE for t, b in zip(toks, bases)):
        return None
    # 难度取“这个形式”和“原形”里更常见的那个（coming 自身排 4115，但 come 是 A1）
    rs = [0 if t in NAMES else min(rank.get(b, 99999), rank.get(lemma.get(b, b), 99999)) for t, b in zip(toks, bases)]
    hard = max(rs)
    if hard > len(rank):
        return None
    # 最后一列是词表里的词条（原形），用来按“学到的词”挑例句
    ws = sorted(set(b for t, b in zip(toks, bases) if t not in NAMES) | set(lemma[b] for t, b in zip(toks, bases) if t not in NAMES and b in lemma))
    return hard, ws


# 每个词至少几条带人工译文的例句；一条都没有的，补几条英文原句
WANT_ZH = 2
WANT_EN = 1
EN_OK = re.compile(r"[A-Z][A-Za-z ,'-]*[.?!]")  # 只收干净的普通句子：没有数字、引号、冒号、括号


def build_sentences(words: list[list], cmu: dict[str, str], lemma: dict[str, str]) -> list[list]:
    """老例句原样保留；再按词补：先补带人工中文译文的（Tatoeba 英中链接），还不够的补英文原句"""
    import bz2
    rank = {w[0]: w[1] for w in words}
    rank["i"] = 1  # 代词 I 在 ECDICT 里只有大写词条
    t2s = opencc.OpenCC("t2s")
    old_path = OUT / "sentences.json"
    out: list[list] = json.loads(old_path.read_text()) if old_path.exists() else []
    ids = {s[0] for s in out}
    seen = {s[1].lower() for s in out}
    n_zh: dict[str, int] = {}
    n_any: dict[str, int] = {}
    for s in out:
        for w in s[5]:
            n_any[w] = n_any.get(w, 0) + 1
            if s[2]:
                n_zh[w] = n_zh.get(w, 0) + 1

    T = CACHE / "tatoeba"
    cmn: dict[int, str] = {}
    with bz2.open(T / "cmn_sentences.tsv.bz2", "rt", encoding="utf-8") as f:
        for line in f:
            i, _, txt = line.rstrip("\n").split("\t", 2)
            cmn[int(i)] = txt
    zh_of: dict[int, str] = {}
    with bz2.open(T / "eng-cmn_links.tsv.bz2", "rt") as f:
        for line in f:
            e, c = map(int, line.split())
            if c in cmn and e not in zh_of:
                zh_of[e] = cmn[c]
    cand_zh: list[tuple[int, str, str, int, list[str]]] = []
    cand_en: list[tuple[int, str, str, int, list[str]]] = []
    with bz2.open(T / "eng_sentences.tsv.bz2", "rt", encoding="utf-8") as f:
        for line in f:
            i, _, en = line.rstrip("\n").split("\t", 2)
            i, en = int(i), en.strip()
            if i in ids or en.lower() in seen or not (12 <= len(en) <= 90):
                continue
            zh = zh_of.get(i)
            if not zh and not EN_OK.fullmatch(en):
                continue
            r = analyze(en, rank, lemma, cmu)
            if not r:
                continue
            (cand_zh if zh else cand_en).append((i, en, t2s.convert(zh) if zh else "", r[0], r[1]))
            seen.add(en.lower())

    def fill(cands: list, need, count: dict[str, int]) -> list[list]:
        """按词频从常用到生僻，一个词一个词补：挑“这个词就是句子里最难的”、长度适中的"""
        by: dict[str, list] = {}
        for c in cands:
            for w in c[4]:
                by.setdefault(w, []).append(c)
        took: list[list] = []
        used: set[int] = set()
        for w in words:
            k = need(w[0])
            if k <= 0 or w[0] not in by:
                continue
            best = sorted((c for c in by[w[0]] if c[0] not in used), key=lambda c: (max(0, c[3] - w[1]), abs(len(c[1]) - 40)))[:k]
            for c in best:
                used.add(c[0])
                took.append([c[0], c[1], c[2], c[3], cefr(max(c[3], 1)), c[4]])
                for x in c[4]:
                    count[x] = count.get(x, 0) + 1
                    n_any[x] = n_any.get(x, 0) + 1
        return took

    add_zh = fill(cand_zh, lambda w: WANT_ZH - n_zh.get(w, 0), n_zh)
    add_en = fill(cand_en, lambda w: WANT_EN - n_any.get(w, 0), {})
    print(f"例句：原有 {len(out)}，补人工译文 {len(add_zh)}，补英文原句 {len(add_en)}", flush=True)
    out += add_zh + add_en
    out.sort(key=lambda s: (s[3], len(s[1])))
    return out


def build_pseudowords(words: list[list], cmu: dict[str, str], n: int = 120) -> list[str]:
    """定级用的假词（LexTALE 思路：混在真词里，勾了假词说明在“乱认”）。
    做法：常见词拆成“开头辅音+元音”和“剩余部分”，交叉拼接；只保留每个字母三连都在真词里常见、
    且不在 ECDICT 全部词条 / CMUdict 里的，看上去像真词但不是。"""
    import random
    allw = set()
    with open(CACHE / "ecdict.csv", encoding="utf-8") as f:
        for x in csv.DictReader(f):
            allw.add(x["word"].lower())
    allw |= set(cmu)
    src = [w[0] for w in words[800:6000] if re.fullmatch(r"[a-z]{5,9}", w[0])]
    tri: dict[str, int] = {}
    for w in src:
        for i in range(len(w) - 2):
            tri[w[i:i + 3]] = tri.get(w[i:i + 3], 0) + 1
    split = re.compile(r"^([^aeiouy]*[aeiouy]+)(.+)$")
    heads, tails = [], []
    for w in src:
        m = split.match(w)
        if m:
            heads.append(m.group(1))
            tails.append(m.group(2))
    common = {w[0] for w in words[:MAX_WORDS]}

    def near_common(c: str) -> bool:
        """和常用词只差一个字母（替换/增/删）：像拼写错误，认识原词的人会误点“认识”"""
        letters = "abcdefghijklmnopqrstuvwxyz"
        for i in range(len(c) + 1):
            if i < len(c) and c[:i] + c[i + 1:] in common:
                return True
            for ch in letters:
                if i < len(c) and c[:i] + ch + c[i + 1:] in common:
                    return True
                if c[:i] + ch + c[i:] in common:
                    return True
        return False

    rnd = random.Random(20261011)
    out: list[str] = []
    for _ in range(200000):
        c = rnd.choice(heads) + rnd.choice(tails)
        if not (5 <= len(c) <= 9) or c in allw or c in out:
            continue
        if any(tri.get(c[i:i + 3], 0) < 3 for i in range(len(c) - 2)):
            continue
        # 去掉“真词 + 常见后缀”（看着像认识的词，测不出东西）
        if any(c.endswith(suf) and c[: -len(suf)] in allw for suf in ("s", "es", "ed", "ing", "er", "ly", "y", "ness", "ment", "ion")):
            continue
        if near_common(c):
            continue
        out.append(c)
        if len(out) >= n:
            break
    return out


def main() -> None:
    fetch()
    cmu = load_cmu()
    words, lemma = build_words(cmu)
    sents = build_sentences(words, cmu, lemma)
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "words.json").write_text(json.dumps(words, ensure_ascii=False, separators=(",", ":")))
    (OUT / "sentences.json").write_text(json.dumps(sents, ensure_ascii=False, separators=(",", ":")))
    pseudo = build_pseudowords(words, cmu)
    (OUT / "pseudo.json").write_text(json.dumps(pseudo))
    by_band = {}
    for s in sents:
        by_band[s[4]] = by_band.get(s[4], 0) + 1
    meta = {
        "version": 2,
        "words": len(words),
        "common_words": MAX_WORDS,
        "sentences": len(sents),
        "sentences_by_cefr": by_band,
        "pseudowords": len(pseudo),
        "cefr_note": "CEFR 为按词频排名的估算",
        "sources": [
            {"name": "ECDICT", "url": "https://github.com/skywind3000/ECDICT", "license": "MIT"},
            {"name": "Tatoeba（英文句子和人工中文译文）", "url": "https://tatoeba.org", "license": "CC BY 2.0 FR", "attribution": "每条例句的 id 即 Tatoeba 英文原句编号：https://tatoeba.org/sentences/show/<id>"},
            {"name": "Brown 语料库（NLTK 版，只用来统计词性比例给释义排序）", "url": "https://www.nltk.org/nltk_data/"},
            {"name": "CMUdict", "url": "https://github.com/cmusphinx/cmudict", "license": "BSD-2-Clause"},
        ],
    }
    (OUT / "meta.json").write_text(json.dumps(meta, ensure_ascii=False, indent=1))
    print(json.dumps({k: meta[k] for k in ("words", "sentences", "sentences_by_cefr")}, ensure_ascii=False))
    for f in ("words.json", "sentences.json"):
        print(f, round((OUT / f).stat().st_size / 1048576, 2), "MB")


if __name__ == "__main__":
    sys.exit(main())
