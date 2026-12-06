"""Compare feature/model variants on random and temporal splits.

usage: python experiments.py <CEAS_08.csv> <SMSSpamCollection>
"""
import sys, os, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np, pandas as pd
from scipy.sparse import hstack
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression, SGDClassifier
from sklearn.naive_bayes import MultinomialNB, ComplementNB
from sklearn.svm import LinearSVC
from sklearn.model_selection import train_test_split
from sklearn.metrics import accuracy_score, f1_score, precision_score, recall_score
from textnorm import normalize

ceas_path, sms_path = sys.argv[1], sys.argv[2]

def load_email():
    df = pd.read_csv(ceas_path)
    df['text'] = df['subject'].fillna('') + " " + df['body'].fillna('')
    df['dt'] = pd.to_datetime(df['date'], errors='coerce', utc=True)
    return df

def load_sms():
    df = pd.read_csv(sms_path, sep='\t', header=None, names=['lab', 'text'], quoting=3)
    df['label'] = (df['lab'] == 'spam').astype(int)
    return df

def make_feats(cfg):
    pre = normalize if cfg.get('norm') else (lambda s: s.lower())
    vecs = [TfidfVectorizer(preprocessor=pre, stop_words='english' if cfg.get('stop', True) else None,
                            ngram_range=cfg.get('ngram', (1, 1)), max_features=cfg.get('maxf', 3000),
                            sublinear_tf=cfg.get('sublin', False), min_df=cfg.get('min_df', 1),
                            dtype=np.float32)]
    if cfg.get('char'):
        vecs.append(TfidfVectorizer(preprocessor=pre, analyzer='char_wb', ngram_range=(3, 5),
                                    max_features=cfg['char'], sublinear_tf=True, min_df=2, dtype=np.float32))
    return vecs

def fit_transform(vecs, tr, te):
    Xtr = hstack([v.fit_transform(tr) for v in vecs]).tocsr()
    Xte = hstack([v.transform(te) for v in vecs]).tocsr()
    return Xtr, Xte

def clf_of(name):
    return {
        'LR': LogisticRegression(max_iter=2000, C=1.0),
        'LR_C10': LogisticRegression(max_iter=3000, C=10.0),
        'MNB': MultinomialNB(alpha=0.1),
        'CNB': ComplementNB(alpha=0.3),
        'SVM': LinearSVC(C=0.5),
        'SGD_mh': SGDClassifier(loss='modified_huber', alpha=2e-5, max_iter=50, random_state=0),
    }[name]

def report(tag, y, p):
    print(f"{tag:58s} acc={accuracy_score(y,p):.4f} f1={f1_score(y,p):.4f} "
          f"prec={precision_score(y,p):.4f} rec={recall_score(y,p):.4f}", flush=True)

def evaluate(texts, y, splits, configs, models, prefix):
    for sname, (tr, te) in splits.items():
        for cname, cfg in configs.items():
            vecs = make_feats(cfg)
            Xtr, Xte = fit_transform(vecs, texts[tr], texts[te])
            probs = {}
            for m in models:
                c = clf_of(m).fit(Xtr, y[tr])
                p = c.predict(Xte)
                report(f"{prefix}|{sname}|{cname}|{m}", y[te], p)
                if hasattr(c, 'predict_proba'):
                    probs[m] = c.predict_proba(Xte)[:, 1]
            if 'LR_C10' in probs and 'MNB' in probs:
                report(f"{prefix}|{sname}|{cname}|avg(LR_C10,MNB)", y[te], ((probs['LR_C10'] + probs['MNB']) / 2 > 0.5).astype(int))

email = load_email()
ok = email['dt'].notna()
email = email[ok].reset_index(drop=True)
ye = email['label'].values; te_txt = email['text'].values
idx = np.arange(len(email))
r_tr, r_te = train_test_split(idx, test_size=0.2, random_state=42, stratify=ye)
order = np.argsort(email['dt'].values); cut = int(len(order) * 0.8)
t_tr, t_te = order[:cut], order[cut:]
email_splits = {'random': (r_tr, r_te), 'temporal': (t_tr, t_te)}

configs = {
    'A_baseline3000': dict(),
    'B_norm3000': dict(norm=True),
    'C_norm_bi50k_sub': dict(norm=True, ngram=(1, 2), maxf=50000, sublin=True, min_df=2),
    'D_C+char50k': dict(norm=True, ngram=(1, 2), maxf=50000, sublin=True, min_df=2, char=50000),
}
models = ['LR', 'LR_C10', 'MNB', 'CNB', 'SVM', 'SGD_mh']
evaluate(te_txt, ye, email_splits, configs, models, 'EMAIL')

sms = load_sms(); ys = sms['label'].values; st = sms['text'].values
si = np.arange(len(sms))
s_tr, s_te = train_test_split(si, test_size=0.2, random_state=42, stratify=ys)
evaluate(st, ys, {'random': (s_tr, s_te)},
         {'B_norm3000': dict(norm=True, stop=False),
          'C_norm_bi50k_sub': dict(norm=True, ngram=(1, 2), maxf=50000, sublin=True, stop=False),
          'D_C+char50k': dict(norm=True, ngram=(1, 2), maxf=50000, sublin=True, stop=False, char=50000)},
         ['LR', 'LR_C10', 'MNB', 'SVM'], 'SMS')

# cross-domain: does an email model work on SMS?
print("\n--- cross-domain ---")
cfg = configs['D_C+char50k']
vecs = make_feats(cfg)
Xe, Xs = fit_transform(vecs, te_txt, st)
c = clf_of('LR_C10').fit(Xe, ye)
report("email-model -> all SMS", ys, c.predict(Xs))
