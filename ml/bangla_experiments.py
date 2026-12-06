"""Compare SMS models on the Bangladeshi SMS set (smish vs normal+promo) and the UCI set.

usage: python bangla_experiments.py <SMSSpamCollection> <bangla_train.parquet> <bangla_test.parquet>
"""
import sys, os, re
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.stdout.reconfigure(encoding='utf-8')
import numpy as np, pandas as pd
from scipy.sparse import hstack
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.svm import LinearSVC
from sklearn.linear_model import LogisticRegression
from sklearn.naive_bayes import MultinomialNB
from sklearn.model_selection import train_test_split, StratifiedKFold, cross_val_predict
from sklearn.metrics import accuracy_score, f1_score, precision_score, recall_score
import textnorm

sms_path, btr_path, bte_path = sys.argv[1:4]

# ---- candidate v2 normalisation: lowercase first, bare domains -> urltok
TLDS = "com|org|net|info|biz|xyz|top|bd|io|co|me|ly|ru|ua|cn|in|uk|us|site|online|club|link|live|app|shop|store|tk|ml|ga|cf|gq|pw|cc|tv|gl|ws|to|gd|sh|vip|win|icu|cyou|buzz|click|page|cloud|today|pro|asia"
DOMAIN_RE = re.compile(r"(?<![\w.@/-])(?:[a-z0-9-]+\.)+(?:" + TLDS + r")(?![\w-])(?:/[^\s<>\"']*)?")
URL_RE2 = re.compile(r"(?:https?://|www\.)[^\s<>\"']+")


def normalize2(text):
    t = (text or "").lower()
    t = textnorm.IP_URL_RE.sub(" ipurltok ", t)
    t = URL_RE2.sub(" urltok ", t)
    t = textnorm.EMAIL_RE.sub(" emailtok ", t)
    t = DOMAIN_RE.sub(" urltok ", t)
    t = textnorm.MONEY_RE.sub(" moneytok ", t)
    t = textnorm.LONGNUM_RE.sub(" longnumtok ", t)
    t = textnorm.NUM_RE.sub(" numtok ", t)
    return t


DEFAULT_TOKEN = r"(?u)\b\w\w+\b"
# \w does not include Bengali vowel signs / virama (category M), so default tokens break Bengali words apart
BN_TOKEN = r"[\wঀ-৿‌‍]{2,}"


class M:
    def __init__(self, norm, token, C=0.5, w=0.7):
        self.w = w; self.C = C
        self.word = TfidfVectorizer(preprocessor=norm, token_pattern=token, ngram_range=(1, 2), max_features=50000,
                                    sublinear_tf=True, min_df=2)
        self.char = TfidfVectorizer(preprocessor=norm, analyzer='char_wb', ngram_range=(3, 5), max_features=50000,
                                    sublinear_tf=True, min_df=2)

    def X(self, t, fit=False):
        if fit:
            return hstack([self.word.fit_transform(t), self.char.fit_transform(t)]).tocsr()
        return hstack([self.word.transform(t), self.char.transform(t)]).tocsr()

    def fit(self, t, y):
        X = self.X(t, True)
        z = cross_val_predict(LinearSVC(C=self.C), X, y, cv=StratifiedKFold(5, shuffle=True, random_state=0),
                              method='decision_function')
        pl = LogisticRegression(C=1e6).fit(z.reshape(-1, 1), y)
        self.svm = LinearSVC(C=self.C).fit(X, y); self.pl = pl
        self.nb = MultinomialNB(alpha=0.1).fit(X, y)
        return self

    def proba(self, t):
        X = self.X(t)
        ps = self.pl.predict_proba(self.svm.decision_function(X).reshape(-1, 1))[:, 1]
        pn = self.nb.predict_proba(X)[:, 1]
        return self.w * ps + (1 - self.w) * pn


def rep(tag, y, p, thr=0.5):
    pr = (p >= thr).astype(int)
    return f"{tag:34s} acc {accuracy_score(y, pr):.4f}  f1 {f1_score(y, pr):.4f}  prec {precision_score(y, pr, zero_division=0):.4f}  rec {recall_score(y, pr):.4f}"


uci = pd.read_csv(sms_path, sep='\t', header=None, names=['lab', 'text'], quoting=3)
ut, uy = uci.text.values.astype(object), (uci.lab == 'spam').astype(int).values
itr, ite = train_test_split(np.arange(len(ut)), test_size=0.2, random_state=42, stratify=uy)
btr, bte = pd.read_parquet(btr_path), pd.read_parquet(bte_path)
bt, by = btr.text.values.astype(object), (btr.label == 'smish').astype(int).values
tt, ty = bte.text.values.astype(object), (bte.label == 'smish').astype(int).values

setups = {
    'UCI only, v1 (current app)': (textnorm.normalize, DEFAULT_TOKEN, False),
    'UCI+Bangla, v1': (textnorm.normalize, DEFAULT_TOKEN, True),
    'UCI+Bangla, v1 + BN tokens': (textnorm.normalize, BN_TOKEN, True),
    'UCI+Bangla, v2 domains + BN tokens': (normalize2, BN_TOKEN, True),
}
for name, (norm, tok, use_bn) in setups.items():
    t = np.concatenate([ut[itr], bt]) if use_bn else ut[itr]
    y = np.concatenate([uy[itr], by]) if use_bn else uy[itr]
    m = M(norm, tok).fit(t, y)
    p = m.proba(tt)
    print(f"\n=== {name}")
    print(rep('Bangla test (smish vs rest)', ty, p))
    for src in ['Bengali', 'Banglish', 'CodeMix', 'English']:
        k = (bte.source == src).values
        print(rep(f'  {src}', ty[k], p[k]))
    promo = (bte.label == 'promo').values
    print(f"  promo flagged as threat: {(p[promo] >= 0.5).mean():.3f}   normal flagged: {(p[(bte.label == 'normal').values] >= 0.5).mean():.3f}")
    print(rep('UCI held-out', uy[ite], m.proba(ut[ite])))
    for thr in (0.4, 0.6, 0.8):
        print(rep(f'  Bangla @ thr {thr}', ty, p, thr))
