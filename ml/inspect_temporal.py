import sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np, pandas as pd
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.svm import LinearSVC
from textnorm import normalize

df = pd.read_csv(sys.argv[1])
df['text'] = df['subject'].fillna('') + "\n" + df['body'].fillna('')
df['dt'] = pd.to_datetime(df['date'], errors='coerce', utc=True)
df = df[df.dt.notna()].reset_index(drop=True)
order = np.argsort(df.dt.values); cut = int(len(order) * .8)
tr, te = order[:cut], order[cut:]
v = TfidfVectorizer(preprocessor=normalize, stop_words='english', ngram_range=(1, 2), max_features=50000, sublinear_tf=True, min_df=2)
Xtr = v.fit_transform(df.text.values[tr]); Xte = v.transform(df.text.values[te])
y = df.label.values
m = LinearSVC(C=0.5).fit(Xtr, y[tr]); p = m.predict(Xte)
miss = te[(p == 0) & (y[te] == 1)]
print("missed", len(miss), "of", (y[te] == 1).sum())
print("nnz of missed rows: mean", Xte[(p == 0) & (y[te] == 1)].getnnz(axis=1).mean(), "zero-feature rows", (Xte[(p == 0) & (y[te] == 1)].getnnz(axis=1) == 0).sum())
print("train date range", df.dt.values[tr].min(), df.dt.values[tr].max())
print("test date range", df.dt.values[te].min(), df.dt.values[te].max())
s = df.iloc[miss]
print(s['dt'].dt.date.value_counts().head(10))
print(s['receiver'].fillna('').str.extract(r'@([\w\.-]+)')[0].value_counts().head(5))
for t in s.text.sample(6, random_state=1):
    print("-----", repr(t[:300]))
# how often do these exact subjects appear in train?
subj_tr = set(df.subject.fillna('').values[tr])
print("missed with subject seen in train:", s.subject.fillna('').isin(subj_tr).mean())
