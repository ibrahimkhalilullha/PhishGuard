"""Text normalisation shared by training and the Android app.

The Kotlin port in the app (TextNormalizer.kt) must stay identical to this file.
"""
import re

URL_RE = re.compile(r"(?:https?://|www\.)[^\s<>\"']+", re.IGNORECASE)
IP_URL_RE = re.compile(r"(?:https?://)?\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}")
EMAIL_RE = re.compile(r"[\w.+-]+@[\w-]+\.[\w.-]+")
MONEY_RE = re.compile(r"[$£€₹৳]")
LONGNUM_RE = re.compile(r"\d{5,}")
NUM_RE = re.compile(r"\d+")


def normalize(text: str) -> str:
    text = text or ""
    text = IP_URL_RE.sub(" ipurltok ", text)
    text = URL_RE.sub(" urltok ", text)
    text = EMAIL_RE.sub(" emailtok ", text)
    text = MONEY_RE.sub(" moneytok ", text)
    text = LONGNUM_RE.sub(" longnumtok ", text)
    text = NUM_RE.sub(" numtok ", text)
    return text.lower()


def count_urls(text: str) -> int:
    return len(URL_RE.findall(text or ""))
