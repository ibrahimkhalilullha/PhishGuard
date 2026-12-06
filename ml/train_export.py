"""Train the final email and SMS models, evaluate them, and export them for the Android app.

usage: python train_export.py <CEAS_08.csv> <SMSSpamCollection> <bangla_train.parquet> <bangla_test.parquet>
                               <assets_dir> <parity_dir> <metrics_dir> [email|sms]

Writes <out_dir>/email.pgm, <out_dir>/sms.pgm (model files read by PhishModel.kt),
parity_*.tsv (texts + expected probabilities for the Kotlin unit test) and metrics.json.
The optional last argument retrains only one of the two models.

SMS training data = UCI SMS Spam Collection (spam=1) + Bangladeshi SMS set (smish=1, normal/promo=0).
"""
import sys, os, json
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np, pandas as pd
from scipy.sparse import hstack
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.svm import LinearSVC
from sklearn.linear_model import LogisticRegression
from sklearn.naive_bayes import MultinomialNB
from sklearn.model_selection import train_test_split, StratifiedKFold, cross_val_predict
from sklearn.metrics import accuracy_score, f1_score, precision_score, recall_score, roc_auc_score, confusion_matrix
from textnorm import normalize

ceas_path, sms_path, bn_train_path, bn_test_path, out_dir, parity_dir, metrics_dir = sys.argv[1:8]
ONLY = sys.argv[8] if len(sys.argv) > 8 else None
for d in (out_dir, parity_dir, metrics_dir):
    os.makedirs(d, exist_ok=True)

# Token patterns (the .pgm stores which one a vectorizer uses; PhishModel.kt mirrors both).
TOKENS = {
    'default': r"(?u)\b\w\w+\b",  # sklearn default
    # Python's \w excludes Bengali vowel signs and virama (Unicode category M), which would cut
    # Bengali words into pieces; include the whole Bengali block plus ZWNJ/ZWJ.
    'bn': r"[\wঀ-৿‌‍]{2,}",
}

CONFIG = {
    # combine: 'max' = max(p_svm, p_nb) (best on the temporal split: catches unseen campaigns)
    #          'w:0.7' = 0.7*p_svm + 0.3*p_nb (best on SMS)
    'email': dict(stop='english', word_maxf=50000, char_maxf=50000, C=0.5, combine='max', token='default'),
    # SMS settings chosen on the Bangla validation split by tune_sms.py (NB added nothing there)
    'sms': dict(stop=None, word_maxf=50000, char_maxf=50000, C=1.0, combine='svm', token='bn'),
}


class LinearPhishModel:
    """word TF-IDF | char_wb TF-IDF -> (Platt-calibrated LinearSVC, MultinomialNB), combined.

    Both classifiers are linear in the TF-IDF features, so the phone only needs two weight vectors.
    """

    def __init__(self, stop, word_maxf, char_maxf, C, combine, token):
        self.combine = combine
        self.token = token
        self.word = TfidfVectorizer(preprocessor=normalize, stop_words=stop, ngram_range=(1, 2),
                                    token_pattern=TOKENS[token],
                                    max_features=word_maxf, sublinear_tf=True, min_df=2, dtype=np.float64)
        self.char = TfidfVectorizer(preprocessor=normalize, analyzer='char_wb', ngram_range=(3, 5),
                                    max_features=char_maxf, sublinear_tf=True, min_df=2, dtype=np.float64)
        self.C = C

    def _X(self, texts, fit=False):
        if fit:
            return hstack([self.word.fit_transform(texts), self.char.fit_transform(texts)]).tocsr()
        return hstack([self.word.transform(texts), self.char.transform(texts)]).tocsr()

    def fit(self, texts, y):
        X = self._X(texts, fit=True)
        svm = LinearSVC(C=self.C)
        # Platt scaling on out-of-fold decision values -> p = sigmoid(a*z + b)
        z_oof = cross_val_predict(LinearSVC(C=self.C), X, y, cv=StratifiedKFold(5, shuffle=True, random_state=0),
                                  method='decision_function')
        platt = LogisticRegression(C=1e6).fit(z_oof.reshape(-1, 1), y)
        a, b = platt.coef_[0, 0], platt.intercept_[0]
        svm.fit(X, y)
        self.coef = svm.coef_[0] * a
        self.intercept = svm.intercept_[0] * a + b
        nb = MultinomialNB(alpha=0.1).fit(X, y)
        # log P(1|x) - log P(0|x) = (prior1 - prior0) + x . (logtheta1 - logtheta0)
        self.nb_coef = nb.feature_log_prob_[1] - nb.feature_log_prob_[0]
        self.nb_intercept = nb.class_log_prior_[1] - nb.class_log_prior_[0]
        return self

    def proba(self, texts):
        X = self._X(texts)
        ps = 1 / (1 + np.exp(-(X @ self.coef + self.intercept)))
        pn = 1 / (1 + np.exp(-(X @ self.nb_coef + self.nb_intercept)))
        if self.combine == 'max':
            return np.maximum(ps, pn)
        if self.combine.startswith('w:'):
            w = float(self.combine[2:])
            return w * ps + (1 - w) * pn
        return ps


def metrics(y, p, thr):
    pred = (p >= thr).astype(int)
    tn, fp, fn, tp = confusion_matrix(y, pred).ravel()
    return dict(accuracy=round(accuracy_score(y, pred), 4), f1=round(f1_score(y, pred), 4),
                precision=round(precision_score(y, pred), 4), recall=round(recall_score(y, pred), 4),
                roc_auc=round(roc_auc_score(y, p), 4), tn=int(tn), fp=int(fp), fn=int(fn), tp=int(tp))


def esc(s):
    return s.replace('\\', '\\\\').replace('\t', '\\t').replace('\n', '\\n').replace('\r', '\\r')


def export(model, name, thr, path):
    with open(path, 'w', encoding='utf-8', newline='\n') as f:
        f.write("PHISHMODEL\t2\n")
        f.write(f"name\t{name}\n")
        f.write(f"threshold\t{thr}\n")
        f.write(f"intercept\t{float(model.intercept)!r}\n")
        f.write(f"nb_intercept\t{float(model.nb_intercept)!r}\n")
        f.write(f"combine\t{model.combine}\n")
        f.write("vectorizers\t2\n")
        offset = 0
        for analyzer, vec in (('word', model.word), ('char_wb', model.char)):
            vocab = vec.vocabulary_
            stops = sorted(vec.get_stop_words() or []) if analyzer == 'word' else []
            lo, hi = vec.ngram_range
            token = model.token if analyzer == 'word' else 'default'
            f.write(f"vectorizer\t{analyzer}\t{lo}\t{hi}\t1\t{len(stops)}\t{len(vocab)}\t{token}\n")
            f.write("\t".join(stops) + "\n")
            for term, j in vocab.items():
                assert '\t' not in term and '\n' not in term
                f.write(f"{term}\t{vec.idf_[j]:.9g}\t{model.coef[offset + j]:.9g}\t{model.nb_coef[offset + j]:.9g}\n")
            offset += len(vocab)


def run(name, texts, y, temporal_order=None, extra_train=None, extra_test=None, extra_final=None, extra_val=None):
    """extra_train: (texts, y) added to the training data of the evaluated model;
    extra_test: (texts, y, groups) an official held-out set scored by that model;
    extra_final: (texts, y) added to the training data of the exported model."""
    cfg = CONFIG[name]
    report = {}
    idx = np.arange(len(texts))
    tr, te = train_test_split(idx, test_size=0.2, random_state=42, stratify=y)
    ttr, ytr = texts[tr], y[tr]
    if extra_train is not None:
        ttr, ytr = np.concatenate([ttr, extra_train[0]]), np.concatenate([ytr, extra_train[1]])
    m = LinearPhishModel(**cfg).fit(ttr, ytr)
    p = m.proba(texts[te])
    report['random_split'] = metrics(y[te], p, 0.5)
    print(name, 'random split', report['random_split'], flush=True)
    if extra_val is not None:
        report['bangla_validation'] = metrics(extra_val[1], m.proba(extra_val[0]), 0.5)
        print(name, 'bangla validation', report['bangla_validation'], flush=True)
    if extra_test is not None:
        et, ey, groups = extra_test
        pe = m.proba(et)
        report['bangla_test'] = metrics(ey, pe, 0.5)
        report['bangla_test_at_0.6'] = metrics(ey, pe, 0.6)
        report['bangla_test_by_source'] = {g: metrics(ey[groups == g], pe[groups == g], 0.5)
                                           for g in sorted(set(groups))}
        print(name, 'bangla test', report['bangla_test'], flush=True)
    if temporal_order is not None:
        cut = int(len(temporal_order) * 0.8)
        ttr, tte = temporal_order[:cut], temporal_order[cut:]
        mt = LinearPhishModel(**cfg).fit(texts[ttr], y[ttr])
        report['temporal_split'] = metrics(y[tte], mt.proba(texts[tte]), 0.5)
        print(name, 'temporal split', report['temporal_split'], flush=True)
    ft, fy = texts, y
    if extra_final is not None:
        ft, fy = np.concatenate([ft, extra_final[0]]), np.concatenate([fy, extra_final[1]])
    final = LinearPhishModel(**cfg).fit(ft, fy)
    export(final, name, 0.5, os.path.join(out_dir, f"{name}.pgm"))
    # parity samples: held-out texts scored by the final model
    rng = np.random.default_rng(0)
    sample = rng.choice(te, size=min(300, len(te)), replace=False)
    ptexts = list(texts[sample])
    if extra_test is not None:
        ptexts += list(rng.choice(extra_test[0], size=min(300, len(extra_test[0])), replace=False))
    extra = ["Urgent: Update your banking password Your account will be suspended. Click here to verify: http://fakebank.com",
             "Hi team, the project meeting is moved to 3pm tomorrow in room 402. Thanks.",
             # Bangla texts are \u-escaped so this file stays ASCII (an earlier copy got mangled)
             "\u0986\u09aa\u09a8\u09be\u09b0 \u09ac\u09bf\u0995\u09be\u09b6 \u0985\u09cd\u09af\u09be\u0995\u09be\u0989\u09a8\u09cd\u099f \u09ac\u09a8\u09cd\u09a7 \u09b9\u09af\u09bc\u09c7 \u09af\u09be\u09ac\u09c7\u0964 \u098f\u0996\u09a8\u0987 \u09ad\u09c7\u09b0\u09bf\u09ab\u09be\u0987 \u0995\u09b0\u09c1\u09a8 http://bit.ly/x1 \u09f3\u09eb\u09e6\u09e6\u09e6",
             "URGENT: Your bKash account will be blocked. Verify your PIN now at http://bit.ly/bk-verify",
             "Ami 10 minute e ashchi, tumi ready thako",
             "\u0986\u09ae\u09bf \u09ac\u09be\u09b8\u09be\u09df \u0986\u099b\u09bf\u0964 OTP \u0995\u09be\u0989\u0995\u09c7 share \u0995\u09b0\u09ac\u09c7 \u09a8\u09be\u0964\u200c",
             "", "WINNER!! claim your \u00a31000 prize now call 09061701461 or visit www.claim-now.co.uk"]
    ptexts += extra
    with open(os.path.join(parity_dir, f"parity_{name}.tsv"), 'w', encoding='utf-8', newline='\n') as f:
        for t, pp in zip(ptexts, final.proba(np.array(ptexts, dtype=object))):
            f.write(f"{pp:.9f}\t{esc(t)}\n")
    return report


metrics_path = os.path.join(metrics_dir, 'metrics.json')
results = {}
if ONLY and os.path.exists(metrics_path):
    with open(metrics_path) as f:
        results = json.load(f)

if ONLY in (None, 'email'):
    email = pd.read_csv(ceas_path)
    email['text'] = email['subject'].fillna('') + "\n" + email['body'].fillna('')
    dt = pd.to_datetime(email['date'], errors='coerce', utc=True)
    email = email[dt.notna()].reset_index(drop=True); dt = dt[dt.notna()].reset_index(drop=True)
    results['email'] = run('email', email['text'].values.astype(object), email['label'].values,
                           np.argsort(dt.values))

if ONLY in (None, 'sms'):
    sms = pd.read_csv(sms_path, sep='\t', header=None, names=['lab', 'text'], quoting=3)
    bn_tr, bn_te = pd.read_parquet(bn_train_path), pd.read_parquet(bn_test_path)
    bn_val_path = bn_train_path.replace('train-', 'validation-')
    bn_va = pd.read_parquet(bn_val_path) if os.path.exists(bn_val_path) else bn_tr.iloc[:0]
    xy = lambda d: (d['text'].values.astype(object), (d['label'] == 'smish').astype(int).values)
    (bt, by), (tt, ty), (vt, vy) = xy(bn_tr), xy(bn_te), xy(bn_va)
    results['sms'] = run('sms', sms['text'].values.astype(object), (sms['lab'] == 'spam').astype(int).values,
                         extra_train=(bt, by), extra_test=(tt, ty, bn_te['source'].values),
                         extra_val=(vt, vy) if len(vt) else None,
                         extra_final=(np.concatenate([bt, vt, tt]), np.concatenate([by, vy, ty])))
    results['sms']['training_data'] = (f"UCI SMS Spam Collection ({len(sms)}) + Bangladeshi SMS train ({len(bn_tr)}) / "
                                       f"validation ({len(bn_va)}, used to pick settings) / test ({len(bn_te)}); "
                                       f"smish=1, normal+promo=0. Exported model is trained on all of them.")

with open(metrics_path, 'w') as f:
    json.dump(results, f, indent=2)
print(json.dumps(results, indent=2))

