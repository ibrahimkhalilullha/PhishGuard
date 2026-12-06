import sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np, pandas as pd
from scipy.sparse import hstack
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.svm import LinearSVC
from sklearn.naive_bayes import MultinomialNB
from sklearn.linear_model import LogisticRegression
from sklearn.model_selection import train_test_split, cross_val_predict, StratifiedKFold
from sklearn.metrics import accuracy_score, f1_score, precision_score, recall_score
from textnorm import normalize

def feats(stop):
    return [TfidfVectorizer(preprocessor=normalize, stop_words=stop, ngram_range=(1, 2), max_features=50000, sublinear_tf=True, min_df=2),
            TfidfVectorizer(preprocessor=normalize, analyzer='char_wb', ngram_range=(3, 5), max_features=50000, sublinear_tf=True, min_df=2)]

def go(tag, texts, y, tr, te, stop):
    vs = feats(stop)
    Xtr = hstack([v.fit_transform(texts[tr]) for v in vs]).tocsr()
    Xte = hstack([v.transform(texts[te]) for v in vs]).tocsr()
    zoof = cross_val_predict(LinearSVC(C=0.5), Xtr, y[tr], cv=StratifiedKFold(5, shuffle=True, random_state=0), method='decision_function')
    pl = LogisticRegression(C=1e6).fit(zoof.reshape(-1, 1), y[tr])
    svm = LinearSVC(C=0.5).fit(Xtr, y[tr])
    ps = pl.predict_proba(svm.decision_function(Xte).reshape(-1, 1))[:, 1]
    for a in (0.1, 0.03):
        nb = MultinomialNB(alpha=a).fit(Xtr, y[tr]); pn = nb.predict_proba(Xte)[:, 1]
        for name, p in [('svm', ps), (f'nb{a}', pn), (f'avg', (ps + pn) / 2), (f'max', np.maximum(ps, pn)),
                        ('w.7svm', .7 * ps + .3 * pn), ('w.6svm', .6 * ps + .4 * pn)]:
            pr = (p >= 0.5).astype(int)
            print(f"{tag:9s} a={a:<5} {name:8s} acc={accuracy_score(y[te],pr):.4f} f1={f1_score(y[te],pr):.4f} prec={precision_score(y[te],pr):.4f} rec={recall_score(y[te],pr):.4f}", flush=True)

df = pd.read_csv(sys.argv[1])
df['text'] = df['subject'].fillna('') + "\n" + df['body'].fillna('')
dt = pd.to_datetime(df['date'], errors='coerce', utc=True)
df = df[dt.notna()].reset_index(drop=True); dt = dt[dt.notna()].reset_index(drop=True)
y = df.label.values; T = df.text.values.astype(object); idx = np.arange(len(df))
tr, te = train_test_split(idx, test_size=.2, random_state=42, stratify=y)
go('random', T, y, tr, te, 'english')
o = np.argsort(dt.values); c = int(len(o) * .8)
go('temporal', T, y, o[:c], o[c:], 'english')
s = pd.read_csv(sys.argv[2], sep='\t', header=None, names=['lab', 'text'], quoting=3)
ys = (s.lab == 'spam').astype(int).values; St = s.text.values.astype(object)
tr, te = train_test_split(np.arange(len(s)), test_size=.2, random_state=42, stratify=ys)
go('sms', St, ys, tr, te, None)
