"""Pick SMS model settings on the Bangla *validation* split (test split untouched).

usage: python tune_sms.py <SMSSpamCollection> <bangla_dir>
Train = UCI (90% of its 80% train part) + Bangla train. Selection score = F1 on Bangla validation,
with UCI validation (the other 10%) reported so English SMS do not get worse.
"""
import sys, os, itertools
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.stdout.reconfigure(encoding='utf-8')
import numpy as np, pandas as pd
from scipy.sparse import hstack
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.svm import LinearSVC
from sklearn.linear_model import LogisticRegression
from sklearn.naive_bayes import MultinomialNB
from sklearn.model_selection import train_test_split, StratifiedKFold, cross_val_predict
from sklearn.metrics import f1_score, accuracy_score
from textnorm import normalize

sms_path, bdir = sys.argv[1:3]
BN_TOKEN = r"[\wঀ-৿‌‍]{2,}"

uci = pd.read_csv(sms_path, sep='\t', header=None, names=['lab', 'text'], quoting=3)
ut, uy = uci.text.values.astype(object), (uci.lab == 'spam').astype(int).values
itr, _ = train_test_split(np.arange(len(ut)), test_size=0.2, random_state=42, stratify=uy)  # same split as train_export
itr, iva = train_test_split(itr, test_size=0.1, random_state=1, stratify=uy[itr])
rd = lambda n: pd.read_parquet(os.path.join(bdir, f"{n}-00000-of-00001.parquet"))
btr, bva = rd('train'), rd('validation')
T = np.concatenate([ut[itr], btr.text.values.astype(object)])
Y = np.concatenate([uy[itr], (btr.label == 'smish').astype(int).values])
vt, vy = bva.text.values.astype(object), (bva.label == 'smish').astype(int).values

word = TfidfVectorizer(preprocessor=normalize, token_pattern=BN_TOKEN, ngram_range=(1, 2), max_features=50000, sublinear_tf=True, min_df=2)
char = TfidfVectorizer(preprocessor=normalize, analyzer='char_wb', ngram_range=(3, 5), max_features=50000, sublinear_tf=True, min_df=2)
X = hstack([word.fit_transform(T), char.fit_transform(T)]).tocsr()
tf = lambda t: hstack([word.transform(t), char.transform(t)]).tocsr()
XV, XU = tf(vt), tf(ut[iva])

svm_p = {}
for C in (0.25, 0.5, 1.0, 2.0):
    z = cross_val_predict(LinearSVC(C=C), X, Y, cv=StratifiedKFold(5, shuffle=True, random_state=0), method='decision_function')
    pl = LogisticRegression(C=1e6).fit(z.reshape(-1, 1), Y)
    s = LinearSVC(C=C).fit(X, Y)
    svm_p[C] = [pl.predict_proba(s.decision_function(M).reshape(-1, 1))[:, 1] for M in (XV, XU)]
nb_p = {}
for a in (0.03, 0.1, 0.3):
    nb = MultinomialNB(alpha=a).fit(X, Y)
    nb_p[a] = [nb.predict_proba(M)[:, 1] for M in (XV, XU)]

rows = []
for C, a, w in itertools.product(svm_p, nb_p, (0.5, 0.6, 0.7, 0.8, 0.9, 1.0)):
    pv = w * svm_p[C][0] + (1 - w) * nb_p[a][0]
    pu = w * svm_p[C][1] + (1 - w) * nb_p[a][1]
    rows.append(dict(C=C, alpha=a, w=w, bn_val_f1=f1_score(vy, pv >= .5), bn_val_acc=accuracy_score(vy, pv >= .5),
                     bn_val_f1_at_0_6=f1_score(vy, pv >= .6), uci_val_f1=f1_score(uy[iva], pu >= .5)))
df = pd.DataFrame(rows).round(4)
df['score'] = df.bn_val_f1 + df.uci_val_f1  # both languages matter
print(df.sort_values('score', ascending=False).head(12).to_string(index=False))
print('\ncurrent (C=0.5, alpha=0.1, w=0.7):')
print(df[(df.C == 0.5) & (df.alpha == 0.1) & (df.w == 0.7)].to_string(index=False))
